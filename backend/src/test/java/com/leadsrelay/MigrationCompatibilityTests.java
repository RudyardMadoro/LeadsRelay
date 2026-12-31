package com.leadsrelay;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MigrationCompatibilityTests {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.7-alpine");

    @Test
    void latestMigrationsUpgradeRepresentativeInboxDataWithoutChangingIdsOrLinks() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String url = POSTGRES.getJdbcUrl() + "&currentSchema=" + schema;
        var phaseEight = Flyway.configure()
            .dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword())
            .schemas(schema)
            .target("8")
            .load();
        phaseEight.migrate();

        var db = new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
        UUID user = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID membership = UUID.randomUUID();
        UUID service = UUID.randomUUID();
        UUID contact = UUID.randomUUID();
        UUID lead = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        UUID reminder = UUID.randomUUID();
        UUID connection = UUID.randomUUID();
        UUID receipt = UUID.randomUUID();
        UUID item = UUID.randomUUID();
        UUID conversation = UUID.randomUUID();
        UUID message = UUID.randomUUID();
        db.update("insert into app_user(id,email,display_name,password_hash,email_verified_at) values(?,?,'Upgrade user','hash',current_timestamp)", user, "upgrade-" + user + "@test.local");
        db.update("insert into workspace(id,name,slug) values(?,'Upgrade workspace',?)", workspace, "upgrade-" + workspace);
        db.update("insert into workspace_membership(id,workspace_id,user_id,role) values(?,?,?,'SALES_REPRESENTATIVE')", membership, workspace, user);
        db.update("insert into workspace_service(id,workspace_id,name) values(?,?,'Legacy service')", service, workspace);
        db.update("insert into contact(id,workspace_id,display_name,email,normalized_email,created_by) values(?,?,'Legacy contact','legacy@test.local','legacy@test.local',?)", contact, workspace, user);
        db.update("insert into lead(id,workspace_id,contact_id,service_id,title,intake_source,created_by) values(?,?,?,?,'Legacy lead','MANUAL',?)", lead, workspace, contact, service, user);
        db.update("insert into follow_up_task(id,workspace_id,lead_id,title,task_type,due_at,assignee_membership_id,created_by) values(?,?,?,'Legacy task','CALL',current_timestamp + interval '1 day',?,?)", task, workspace, lead, membership, user);
        db.update("insert into in_app_reminder(id,workspace_id,task_id,recipient_membership_id,trigger,assignment_version,schedule_version) values(?,?,?,?,'ASSIGNED',1,1)", reminder, workspace, task, membership);
        db.update("insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,display_name,secret_ciphertext) values(?,?,'FIXTURE','local','FIXTURE','asset-legacy','Legacy fixture','server')", connection, workspace);
        db.update("insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256) values(?,'FIXTURE','local','{}','aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa')", receipt);
        db.update("insert into webhook_item(id,receipt_id,connection_id,workspace_id,provider,external_asset_id,deduplication_key,item_payload) values(?,?,?,?,'FIXTURE','asset-legacy','legacy-event','{}')", item, receipt, connection, workspace);
        db.update("insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,contact_id,lead_id,link_state,latest_customer_at) values(?,?,?,'WHATSAPP','legacy-thread','27820000000',?,?,'LINKED',current_timestamp)", conversation, workspace, connection, contact, lead);
        db.update("insert into conversation_message(id,workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,content_type,body,provider_occurred_at,received_at,rep_membership_id) values(?,?,?,?,'FIXTURE','legacy-message','INBOUND','TEXT','Existing enquiry',current_timestamp,current_timestamp,?)", message, workspace, conversation, connection, membership);

        Flyway.configure()
            .dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword())
            .schemas(schema)
            .load()
            .migrate();

        assertThat(db.queryForObject("select lifecycle from workspace where id=?",String.class,workspace)).isEqualTo("ACTIVE");
        assertThat(db.queryForObject("select owner_id from workspace where id=?",UUID.class,workspace)).isNull();
        assertThat(db.queryForObject("select count(*) from registration",Integer.class)).isZero();
        assertThat(db.queryForObject("select v.code from subscription s join plan_version v on v.id=s.plan_id where workspace_id=?",String.class,workspace)).isEqualTo("LEGACY");
        assertThat(db.queryForObject("select billing_terms(?,now())->>'LEADS'",String.class,workspace)).isEqualTo("-1");
        assertThat(db.queryForObject("select id from follow_up_task where id=?", UUID.class, task)).isEqualTo(task);
        assertThat(db.queryForObject("select task_id from in_app_reminder where id=?", UUID.class, reminder)).isEqualTo(task);
        assertThat(db.queryForObject("select deduplication_key from webhook_item where id=?", String.class, item)).isEqualTo("local:asset-legacy:legacy-event");
        assertThat(db.queryForObject("select lead_id from conversation where id=?", UUID.class, conversation)).isEqualTo(lead);
        assertThat(db.queryForObject("select conversation_id from conversation_message where id=?", UUID.class, message)).isEqualTo(conversation);
        assertThat(db.queryForObject("select outbound_send_id is null from conversation_message where id=?", Boolean.class, message)).isTrue();
        assertThat(db.queryForObject("select count(*) from flyway_schema_history where version='9' and success", Integer.class)).isOne();
        assertThat(db.queryForObject("select count(*) from flyway_schema_history where version='10' and success", Integer.class)).isOne();
    }
}
