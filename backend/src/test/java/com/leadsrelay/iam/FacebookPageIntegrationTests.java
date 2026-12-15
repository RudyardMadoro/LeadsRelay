package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={"app.meta-app-secret=synthetic-secret","app.meta-webhook-verify-token=synthetic-verify",
        "app.credential-encryption-key=synthetic-test-key","app.webhook-worker-enabled=false","app.webhook-max-attempts=2","app.bootstrap-secret=test-bootstrap"})
class FacebookPageIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }

    @Autowired IamService iam;
    @Autowired FacebookPageService pages;
    @Autowired FacebookWebhookService webhook;
    @Autowired IntegrationService worker;
    @Autowired JdbcTemplate db;
    @MockitoBean FacebookLeadAdsClient graph;
    private UUID wid,id;
    private String session,page;

    @BeforeEach void connect() {
        String suffix=UUID.randomUUID().toString().substring(0,8);
        String email="admin-"+suffix+"@example.test", password="synthetic example password";
        wid=(UUID)iam.bootstrap("test-bootstrap","Test "+suffix,"fb-"+suffix,email,"Test Admin",password).get("workspaceId");
        session=iam.login(email,password).value();
        page="page-"+suffix;
        when(graph.version()).thenReturn("v27.0");
        when(graph.verify(eq(page),anyString(),anyBoolean())).thenReturn(new FacebookLeadAdsClient.Verification("Example Page",FacebookLeadAdsClient.REQUIRED,true));
        id=pages.connect(session,wid,page,"synthetic-token","SANDBOX").id();
    }

    @Test void replacesCredentialDisablesAndDoesNotAdvertiseProductionReadiness() {
        var current=pages.pages(session,wid).getFirst();
        assertThat(current).extracting("webhookSubscribed","testReady","productionReady").containsExactly(true,true,false);
        assertThat(db.queryForObject("select secret_ciphertext from integration_connection where id=?",String.class,id))
                .startsWith("v1:").doesNotContain("synthetic-token");
        assertThat(pages.verify(session,wid,id,null,false).id()).isEqualTo(id);
        assertThat(pages.disable(session,wid,id).enabled()).isFalse();
        assertThat(db.queryForObject("select secret_ciphertext from integration_connection where id=?",String.class,id)).isEmpty();
        assertThatThrownBy(()->pages.credential(wid,id)).isInstanceOf(FacebookLeadAdsClient.Failure.class);
        assertThat(pages.verify(session,wid,id,"synthetic-replacement",true).id()).isEqualTo(id);
        assertThat(pages.credential(wid,id)).isEqualTo("synthetic-replacement");
        assertThatThrownBy(()->pages.verify(session,UUID.randomUUID(),id,null,false)).isInstanceOf(ApiException.class);
    }

    @Test void productionRejectsLocalEncryptionMaterialBeforeContactingMeta() {
        assertThatThrownBy(()->pages.connect(session,wid,"production-page","synthetic-token","PRODUCTION"))
                .isInstanceOf(ApiException.class).hasMessageContaining("CREDENTIAL_ENCRYPTION_KEY");
        verify(graph,never()).verify(eq("production-page"),anyString(),anyBoolean());
        when(graph.remoteEndpoint()).thenReturn(true);
        assertThatThrownBy(()->pages.connect(session,wid,"live-test-page","synthetic-token","SANDBOX"))
                .isInstanceOf(ApiException.class).hasMessageContaining("CREDENTIAL_ENCRYPTION_KEY");
        verify(graph,never()).verify(eq("live-test-page"),anyString(),anyBoolean());
    }

    @Test void reconnectRemainsHealthyAfterOldInFlightRequestFails() throws Exception {
        UUID item=receiveLead();
        var fetching=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        when(graph.retrieve("lead-1","synthetic-token")).thenAnswer(call->{
            fetching.countDown();
            if (!release.await(8,TimeUnit.SECONDS)) throw new AssertionError("Test did not release retrieval.");
            throw new FacebookLeadAdsClient.Failure("CREDENTIAL","Original token was revoked.",false,0);
        });
        try(var pool=Executors.newFixedThreadPool(2)) {
            var work=pool.submit(()->worker.processOne(item));
            assertThat(fetching.await(5,TimeUnit.SECONDS)).isTrue();
            var replacing=new CountDownLatch(1);
            var renewed=pool.submit(()->{
                replacing.countDown();
                return pages.verify(session,wid,id,"replacement-token",true);
            });
            try {
                assertThat(replacing.await(3,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->renewed.get(150,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            } finally { release.countDown(); }
            assertThat(work.get(5,TimeUnit.SECONDS)).isFalse();
            var fresh=renewed.get(5,TimeUnit.SECONDS);
            assertThat(fresh.testReady()).isTrue();
            assertThat(fresh.latestError()).isNull();
            assertThat(fresh.lastFailureReason()).isEqualTo("Original token was revoked.");
            assertThat(pages.credential(wid,id)).isEqualTo("replacement-token");
        }
    }

    @Test void pagedDiscoveryPreservesHistoricalFormAndItsConfiguration() {
        var question=new FacebookLeadAdsClient.Question("email","Work email","EMAIL",true,List.of());
        var form=new FacebookLeadAdsClient.Form("form-a","Example enquiry","ACTIVE",List.of(question));
        when(graph.forms(page,"synthetic-token")).thenReturn(List.of(form),List.of());
        assertThat(pages.sync(session,wid,id)).containsEntry("count",1);
        var listed=pages.forms(session,wid,id,"example","ACTIVE",0,10);
        assertThat(listed.get("total")).isEqualTo(1L);
        var result=(FacebookPageService.Form)((List<?>)listed.get("items")).getFirst();
        assertThat(result.questions()).containsExactly(question);
        assertThat(result.submissionCount()).isZero();
        assertThat(result.mappingStatus()).isEqualTo("UNCONFIGURED");
        pages.enable(session,wid,result.id(),true);
        pages.sync(session,wid,id);
        var archived=pages.details(session,wid,result.id());
        assertThat(archived.available()).isFalse();
        assertThat(archived.questions()).containsExactly(question);
        assertThatThrownBy(()->pages.enable(session,wid,result.id(),true)).isInstanceOf(ApiException.class);
    }

    @Test void signedBatchIsDurableDeduplicatedAndRetriableAfterCredentialRevocation() throws Exception {
        byte[] body=("""
                {"object":"page","entry":[{"id":"%s","time":1762000000,"changes":[
                  {"field":"feed","value":{"text":"unrelated private content"}},
                  {"field":"leadgen","value":{"leadgen_id":"lead","form_id":"form","created_time":1761999999}},
                  {"field":"leadgen","value":{"page_id":"other-page","leadgen_id":"wrong-asset"}}
                ]}]}
                """.formatted(page)).getBytes(StandardCharsets.UTF_8);
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("synthetic-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature="sha256="+HexFormat.of().formatHex(mac.doFinal(body));
        assertThat(webhook.receive(signature,body)).extracting("accepted","ignored").containsExactly(2,1);
        assertThat(webhook.receive(signature,body).deduplicated()).isEqualTo(2);
        verify(graph,never()).retrieve(anyString(),anyString());
        UUID item=db.queryForObject("select id from facebook_lead_submission where workspace_id=?",UUID.class,wid);
        assertThat(db.queryForObject("select count(*) from webhook_item where external_asset_id=? and state='QUARANTINED' and workspace_id is null",Integer.class,page)).isOne();
        assertThat(db.queryForObject("select count(*) from webhook_receipt where payload::text like '%unrelated private content%'",Integer.class)).isZero();
        when(graph.retrieve("lead","synthetic-token")).thenThrow(new FacebookLeadAdsClient.Failure("CREDENTIAL","Reconnect this Page.",false,0));
        assertThat(worker.processOne(item)).isFalse();
        assertThat(pages.pages(session,wid).getFirst().verificationState()).isEqualTo("ERROR");
        assertThat(db.queryForObject("select status from facebook_lead_submission where id=?",String.class,item)).isEqualTo("REVIEW_REQUIRED");
        assertThat(pages.verify(session,wid,id,"synthetic-replacement",true).testReady()).isTrue();
    }

    @Test void rateLimitPersistsProviderGuidanceAndExhaustionRequiresManualReview() throws Exception {
        UUID item=receiveLead();
        when(graph.retrieve("lead-1","synthetic-token")).thenThrow(
            new FacebookLeadAdsClient.Failure("RATE_LIMIT","Facebook rate limit.",true,42,"code 80005, trace abc123"));
        assertThat(worker.processOne(item)).isFalse();
        assertThat(db.queryForObject("select next_attempt_at>=created_at+interval '42 seconds' from webhook_item where id=?",Boolean.class,item)).isTrue();
        assertThat(worker.processOne(item)).isFalse();
        verify(graph,times(1)).retrieve("lead-1","synthetic-token");
        db.update("update webhook_item set next_attempt_at=current_timestamp where id=?",item);
        assertThat(worker.processOne(item)).isFalse();
        assertThat(db.queryForMap("select status,failure_category,retrieval_attempts from facebook_lead_submission where id=?",item))
                .containsEntry("status","REVIEW_REQUIRED").containsEntry("failure_category","RETRY_EXHAUSTED").containsEntry("retrieval_attempts",2);
        assertThat(db.queryForObject("select item_payload->>'providerErrorReference' from webhook_item where id=?",String.class,item)).contains("abc123");
        assertThat(worker.processOne(item)).isFalse();
        verify(graph,times(2)).retrieve("lead-1","synthetic-token");
    }

    @Test void permissionRevocationStopsRetriesAndDisabledPageStopsInFlightRetrieval() throws Exception {
        UUID item=receiveLead();
        when(graph.retrieve("lead-1","synthetic-token")).thenThrow(
                new FacebookLeadAdsClient.Failure("PERMISSION","Restore Page leads access.",false,0));
        assertThat(worker.processOne(item)).isFalse();
        assertThat(db.queryForMap("select status,failure_category from facebook_lead_submission where id=?",item))
                .containsEntry("status","REVIEW_REQUIRED").containsEntry("failure_category","PERMISSION");
        assertThat(pages.pages(session,wid).getFirst().testReady()).isFalse();
        assertThat(worker.processOne(item)).isFalse();
        verify(graph,times(1)).retrieve("lead-1","synthetic-token");
        pages.verify(session,wid,id,"replacement-token",true);
        UUID second=receiveLead("lead-2");
        pages.disable(session,wid,id);
        assertThat(worker.processOne(second)).isFalse();
        verify(graph,never()).retrieve(eq("lead-2"),anyString());
        assertThat(db.queryForObject("select status from facebook_lead_submission where id=?",String.class,second)).isEqualTo("REVIEW_REQUIRED");
    }

    private UUID receiveLead() throws Exception { return receiveLead("lead-1"); }
    private UUID receiveLead(String lead) throws Exception {
        byte[] body=("""
                {"object":"page","entry":[{"id":"%s","changes":[{"field":"leadgen","value":{"leadgen_id":"%s","form_id":"form"}}]}]}
                """.formatted(page,lead)).getBytes(StandardCharsets.UTF_8);
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("synthetic-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        webhook.receive("sha256="+HexFormat.of().formatHex(mac.doFinal(body)),body);
        return db.queryForObject("select id from facebook_lead_submission where workspace_id=? and external_lead_id=?",UUID.class,wid,lead);
    }
}
