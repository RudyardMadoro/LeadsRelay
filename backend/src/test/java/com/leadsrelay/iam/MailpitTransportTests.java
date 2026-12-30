package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class MailpitTransportTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @Container static final GenericContainer<?> MAIL=new GenericContainer<>("axllent/mailpit:v1.27").withExposedPorts(1025,8025);

    @DynamicPropertySource static void configure(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("spring.mail.host",MAIL::getHost);
        r.add("spring.mail.port",()->MAIL.getMappedPort(1025));
        r.add("spring.mail.username",()->"");
        r.add("spring.mail.password",()->"");
        r.add("spring.mail.properties.mail.smtp.auth",()->"false");
        r.add("spring.mail.properties.mail.smtp.starttls.required",()->"false");
        r.add("spring.mail.properties.mail.smtp.starttls.enable",()->"false");
        r.add("app.allowed-origin",()->"http://localhost:4200");
        r.add("app.mail-from",()->"sender@example.test");
        r.add("REGISTRATION_CODE_KEY",()->Base64.getEncoder().encodeToString(new byte[32]));
    }

    @Autowired TestRestTemplate web;
    @Autowired JdbcTemplate db;
    @Autowired NotificationWorker worker;
    @Autowired TransactionTemplate tx;

    @Test void sendsMultipartMailAndRequiresExplicitRedemption() {
        String path="/api/registration",password=UUID.randomUUID().toString();
        UUID id=UUID.randomUUID();
        var draft=Map.of("requestId",id,"profile",Map.of("name","Blue <Retail>","country","Zimbabwe",
            "industry","Retail","email","office@example.test","phone","+263770000000"));
        assertThat(web.postForEntity(path,draft,String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        var admin=Map.ofEntries(Map.entry("requestId",id),Map.entry("firstName","Lee"),Map.entry("lastName","Brown"),
            Map.entry("email","lee@example.test"),Map.entry("mobile","+263770000000"),Map.entry("password",password),
            Map.entry("confirmation",password),Map.entry("termsAccepted",true),Map.entry("privacyAccepted",true),
            Map.entry("termsVersion","test"),Map.entry("privacyVersion","test"));
        assertThat(web.postForEntity(path+"/admin",admin,String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        tx.executeWithoutResult(s->worker.deliver());
        String inbox="http://"+MAIL.getHost()+":"+MAIL.getMappedPort(8025)+"/api/v1/";
        JsonNode messages=web.getForObject(inbox+"messages",JsonNode.class).path("messages");
        assertThat(messages.size()).isOne();
        String mailId=messages.get(0).path("ID").asText();
        var message=web.getForObject(inbox+"message/"+mailId,JsonNode.class);
        assertThat(message.path("HTML").asText()).contains("Blue &lt;Retail&gt;","Verify email").doesNotContain(password);
        var match=Pattern.compile("/verify#([a-zA-Z0-9_-]{43})").matcher(message.path("Text").asText());
        assertThat(match.find()).isTrue();
        assertThat(db.queryForObject("select count(*) from app_user",Integer.class)).isZero();
        var code=Pattern.compile("Verification code: ([0-9]{8})").matcher(message.path("Text").asText());
        assertThat(code.find()).isTrue();
        assertThat(message.path("HTML").asText()).contains(code.group(1));
        var body=Map.of("email","LEE@example.test","code",code.group(1),"password",password);
        var response=web.postForEntity(path+"/verify-code",body,String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE)).contains("HttpOnly","SameSite=Lax");
        assertThat(db.queryForObject("select lifecycle from workspace",String.class)).isEqualTo("ONBOARDING");
        assertThat(web.postForEntity(path+"/verify-code",body,String.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(web.postForEntity(path+"/verify",Map.of("token",match.group(1),"password",password),String.class)
            .getStatusCode()).isEqualTo(HttpStatus.GONE);
    }
}
