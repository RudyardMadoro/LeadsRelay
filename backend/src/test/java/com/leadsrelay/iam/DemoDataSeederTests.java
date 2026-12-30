package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = {
    "app.demo-seed-enabled=true",
    "app.demo-seed-password=DemoPassword!2026",
    "app.outbound-dispatch-enabled=false",
    "app.reminder-delay-ms=3600000"
})
class DemoDataSeederTests {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17.7-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired DemoDataSeeder seeder;
    @Autowired JdbcTemplate db;
    @Autowired IamService iam;

    @Test
    void seedIsLoginReadyRepresentativeAndIdempotent() throws Exception {
        seeder.run(null);

        var token = iam.login(DemoDataSeeder.ADMIN_EMAIL, "DemoPassword!2026");
        var me = iam.me(token.value());
        assertThat(me.toString()).contains(DemoDataSeeder.WORKSPACE_SLUG);

        assertThat(count("workspace", "slug='leadsrelay-demo'")).isOne();
        assertThat(count("workspace_membership", "workspace_id=(select id from workspace where slug='leadsrelay-demo')")).isEqualTo(4);
        assertThat(count("lead", "workspace_id=(select id from workspace where slug='leadsrelay-demo')")).isEqualTo(9);
        assertThat(count("follow_up_task", "workspace_id=(select id from workspace where slug='leadsrelay-demo')")).isEqualTo(3);
        assertThat(count("conversation", "workspace_id=(select id from workspace where slug='leadsrelay-demo')")).isEqualTo(3);
        assertThat(count("commission_entry", "workspace_id=(select id from workspace where slug='leadsrelay-demo')")).isEqualTo(3);
        assertThat(count("outbound_send", "workspace_id=(select id from workspace where slug='leadsrelay-demo') and state='DELIVERED'")).isEqualTo(2);
        assertThat(count("integration_connection", "workspace_id=(select id from workspace where slug='leadsrelay-demo') and display_name like '%simulated%'")).isOne();
    }

    private int count(String table, String where) {
        return db.queryForObject("select count(*) from " + table + " where " + where, Integer.class);
    }
}
