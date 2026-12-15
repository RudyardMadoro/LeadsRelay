package com.leadsrelay.iam;

import com.leadsrelay.LeadsRelayApplication;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
class FacebookRestartIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17.7-alpine");
    private static final String SECRET = "restart-test-signing-secret";
    private static final byte[] NOTICE = """
        {"object":"page","entry":[{"id":"page-1","changes":[{"field":"leadgen","value":{
        "page_id":"page-1","form_id":"form-1","leadgen_id":"submission-1","created_time":1797033600}}]}]}
        """.getBytes(StandardCharsets.UTF_8);
    private static final String FORM = """
        {"id":"form-1","name":"Restart enquiry","status":"ACTIVE","questions":[
          {"key":"email","label":"Email","type":"EMAIL","is_required":true}]}
        """;
    private static final String SUBMISSION = """
        {"id":"submission-1","form_id":"form-1","created_time":"2026-12-12T00:00:00+0000",
         "field_data":[{"name":"email","values":["RESTART@example.test"]}],"campaign_id":"campaign-1"}
        """;

    @Test void restartsAtReceiptThenAfterDomainRollbackRecoverExactlyOneLeadFromOneRetrieval() throws Exception {
        AtomicInteger retrievals = new AtomicInteger();
        HttpServer graph = fakeGraph(retrievals);
        try {
            UUID workspace;
            try (var intake = start(graph,false)) {
                workspace = configure(intake);
                deliver(intake);
                assertThat(status(intake)).isEqualTo("RECEIVED");
                assertThat(count(intake,"lead",workspace)).isZero();
                assertThat(retrievals.get()).isZero();
            }
            try (var interrupted = start(graph,false)) {
                JdbcTemplate db = interrupted.getBean(JdbcTemplate.class);
                assertThat(status(interrupted)).isEqualTo("RECEIVED");
                // Fail at the last timeline write, after contact, opportunity and mapped fields were inserted.
                db.execute("""
                    create function reject_form_activity() returns trigger language plpgsql as $$
                    begin
                      if new.event_type='FACEBOOK_FORM_SUBMITTED' then raise exception 'test timeline failure'; end if;
                      return new;
                    end $$
                    """);
                db.execute("create trigger reject_form_activity before insert on lead_activity for each row execute function reject_form_activity()");
                interrupted.getBean(IntegrationService.class).processDue();
                assertThat(status(interrupted)).isEqualTo("RETRY_SCHEDULED");
                assertThat(count(interrupted,"contact",workspace)).isZero();
                assertThat(count(interrupted,"lead",workspace)).isZero();
                assertThat(count(interrupted,"lead_activity",workspace)).isZero();
                assertThat(db.queryForObject("select answers->'email'->>0 from facebook_lead_submission",String.class))
                    .isEqualTo("RESTART@example.test");
                assertThat(retrievals.get()).isOne();
                db.execute("drop trigger reject_form_activity on lead_activity");
            }
            // A new scheduled shared worker picks up the same committed retry without a manual replay.
            try (var resumed = start(graph,true)) {
                await().atMost(Duration.ofSeconds(30)).untilAsserted(()->assertThat(status(resumed)).isEqualTo("COMPLETED"));
                deliver(resumed);
                assertThat(count(resumed,"facebook_lead_submission",workspace)).isOne();
                assertThat(count(resumed,"contact",workspace)).isOne();
                assertThat(count(resumed,"lead",workspace)).isOne();
                assertThat(count(resumed,"conversation",workspace)).isZero();
                assertThat(retrievals.get()).isOne();
                JdbcTemplate db = resumed.getBean(JdbcTemplate.class);
                assertThat(db.queryForObject("""
                    select count(*) from facebook_lead_submission s join lead l on l.workspace_id=s.workspace_id and l.id=s.lead_id
                    join contact c on c.workspace_id=s.workspace_id and c.id=s.contact_id and l.contact_id=c.id
                    where s.external_lead_id='submission-1' and c.normalized_email='restart@example.test'
                      and s.mapping_version_id is not null and s.attribution->>'campaignId'='campaign-1'
                    """,Integer.class)).isOne();
                assertThat(db.queryForObject("select count(*) from lead_activity where event_type='FACEBOOK_FORM_SUBMITTED'",Integer.class)).isOne();
            }
        } finally { graph.stop(0); }
    }
    private static UUID configure(ServletWebServerApplicationContext app) {
        IamService iam = app.getBean(IamService.class);
        var bootstrap = iam.bootstrap("restart-bootstrap","Restart tests","restart-tests","restart-admin@example.test",
            "Admin","synthetic restart password");
        UUID wid = (UUID)bootstrap.get("workspaceId");
        String token = iam.login("restart-admin@example.test","synthetic restart password").value();
        var pages = app.getBean(FacebookPageService.class);
        var page = pages.connect(token,wid,"page-1","fixture-token","SANDBOX");
        pages.sync(token,wid,page.id());
        JdbcTemplate db = app.getBean(JdbcTemplate.class);
        UUID form = db.queryForObject("select id from facebook_instant_form where workspace_id=?",UUID.class,wid);
        UUID service = db.queryForObject("insert into workspace_service(workspace_id,name) values(?,'Consultation') returning id",UUID.class,wid);
        var mappings = app.getBean(FacebookMappingService.class);
        var suggested = mappings.editor(token,wid,form).suggestions();
        mappings.save(token,wid,form,new FormFieldMapping.Configuration(suggested.rules(),service,null,null,0),true);
        pages.enable(token,wid,form,true);
        return wid;
    }

    private static ServletWebServerApplicationContext start(HttpServer graph, boolean worker) {
        return (ServletWebServerApplicationContext)new SpringApplicationBuilder(LeadsRelayApplication.class).run(
            "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--logging.level.root=WARN",
            "--spring.datasource.url="+DB.getJdbcUrl(),"--spring.datasource.username="+DB.getUsername(),
            "--spring.datasource.password="+DB.getPassword(),"--app.meta-app-id=test-app","--app.meta-app-secret="+SECRET,
            "--app.meta-api-version=v27.0","--app.meta-base-url=http://127.0.0.1:"+graph.getAddress().getPort(),
            "--app.meta-app-environment=restart-test","--app.credential-encryption-key=restart-fixture-key",
            "--app.bootstrap-secret=restart-bootstrap","--app.demo-seed-enabled=false","--app.webhook-poll-ms=100",
            "--app.webhook-worker-enabled="+worker,"--app.outbound-dispatch-enabled=false");
    }
    private static String status(ServletWebServerApplicationContext app) {
        return app.getBean(JdbcTemplate.class).queryForObject("select status from facebook_lead_submission where external_lead_id='submission-1'",String.class);
    }
    private static int count(ServletWebServerApplicationContext app,String table,UUID workspace) {
        return app.getBean(JdbcTemplate.class).queryForObject("select count(*) from "+table+" where workspace_id=?",Integer.class,workspace);
    }
    private static void deliver(ServletWebServerApplicationContext app) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),mac.getAlgorithm()));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+app.getWebServer().getPort()+"/api/webhooks/meta/facebook"))
            .timeout(Duration.ofSeconds(10)).header("Content-Type","application/json")
            .header("X-Hub-Signature-256","sha256="+HexFormat.of().formatHex(mac.doFinal(NOTICE)))
            .POST(HttpRequest.BodyPublishers.ofByteArray(NOTICE)).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(request,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        }
    }
    private static HttpServer fakeGraph(AtomicInteger retrievals) throws Exception {
        var graph = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        graph.createContext("/v27.0/",exchange->{
            String path = exchange.getRequestURI().getPath().substring("/v27.0/".length());
            String response = switch(path) {
                case "debug_token" -> """
                    {"data":{"is_valid":true,"app_id":"test-app","scopes":["leads_retrieval","pages_manage_metadata",
                    "pages_show_list","pages_manage_ads","pages_read_engagement"]}}
                    """;
                case "me" -> "{\"id\":\"page-1\",\"name\":\"Test Page\"}";
                case "page-1/leadgen_forms" -> "{\"data\":["+FORM+"]}";
                case "form-1/leads" -> "{\"data\":[]}";
                case "page-1/subscribed_apps" -> "{\"data\":[{\"id\":\"test-app\",\"subscribed_fields\":[\"leadgen\"]}]}";
                case "submission-1" -> { retrievals.incrementAndGet(); yield SUBMISSION; }
                default -> null;
            };
            try (exchange) {
                byte[] body = Objects.requireNonNullElse(response,"{}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(response==null?404:200,body.length);
                exchange.getResponseBody().write(body);
            }
        });
        graph.start();
        return graph;
    }
}
