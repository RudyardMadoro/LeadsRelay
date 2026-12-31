package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static com.leadsrelay.iam.BillingStore.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@ActiveProfiles("test")
@AutoConfigureMockMvc
@SpringBootTest(properties={"PAYMENTS_ENABLED=true","PAYMENT_COLLECTIONS_ENABLED=true","PAYMENTS_MODE=TEST","PAYMENTS_LIVE_ENABLED=false",
    "PAYSTACK_SECRET_KEY=sk_test_fixture","PAYSTACK_CALLBACK_URL=http://localhost:4200/billing","PAYSTACK_WEBHOOK_SECRET=whsec_fixture",
    "PAYMENT_ENCRYPTION_KEY=fixture-only-encryption-material-for-test","app.bootstrap-secret=test-fixture","PAYSTACK_READ_TIMEOUT_MS=500"})
class PaymentGatewayTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    static final ObjectMapper JSON=new ObjectMapper();
    static final Map<String,ObjectNode> transactions=new ConcurrentHashMap<>(),refunds=new ConcurrentHashMap<>();
    static final AtomicInteger sequence=new AtomicInteger(),charges=new AtomicInteger(),initializations=new AtomicInteger(),refundPosts=new AtomicInteger();
    static final HttpServer server=mock();
    static String outcome,refundStatus;
    static volatile boolean disconnect,timeout;
    static List<ObjectNode> list=List.of();
    static final OffsetDateTime BASE=OffsetDateTime.parse("2026-01-31T08:00:00Z");
    static OffsetDateTime now=BASE;
    @TestConfiguration static class Config {
        @Bean @Primary Clock paymentTestClock() {
            return new Clock() {
                public ZoneId getZone(){ return ZoneOffset.UTC; }
                public Clock withZone(ZoneId z){ return Clock.fixed(instant(),z); }
                public Instant instant(){ return now.toInstant(); }
            };
        }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("PAYSTACK_BASE_URL",()->"http://127.0.0.1:"+server.getAddress().getPort());
    }
    static HttpServer mock() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",x->{
                String path=x.getRequestURI().getPath();
                JsonNode body=JSON.readTree(x.getRequestBody());
                String ref=body==null?"":body.path("reference").asText();
                Object data=null;
                if(path.equals("/transaction/initialize") || path.equals("/transaction/charge_authorization")) {
                    boolean hosted=path.endsWith("initialize");
                    if(hosted) initializations.incrementAndGet(); else charges.incrementAndGet();
                    var result=JSON.createObjectNode().put("reference",ref).put("id",sequence.incrementAndGet()).put("amount",body.get("amount").asLong())
                        .put("domain","test").put("status",hosted?"success":outcome).put("currency",body.get("currency").asText())
                        .put("fees",10).put("paid_at",now.toString()).put("gateway_response","Insufficient funds");
                    result.putObject("customer").put("email",body.get("email").asText()).put("customer_code","CUS_1");
                    result.putObject("authorization").put("reusable",true).put("authorization_code","AUTH_private").put("signature","SIG_fixture")
                        .put("brand","Visa").put("last4","4242").put("channel","card").put("exp_year","2035").put("exp_month","08");
                    transactions.put(ref,result);
                    if(!hosted && disconnect) { x.close();return; }
                    if(!hosted && timeout) {
                        try { Thread.sleep(650); }
                        catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    }
                    data=hosted?Map.of("reference",ref,"authorization_url","https://checkout.paystack.com/example"):result;
                } else if(path.startsWith("/transaction/verify/")) data=transactions.get(path.substring(path.lastIndexOf('/')+1));
                else if(path.equals("/transaction")) data=list;
                else if(path.equals("/refund") && x.getRequestMethod().equals("GET")) data=List.of();
                else if(path.equals("/refund")) {
                    refundPosts.incrementAndGet();
                    var remote=String.valueOf(sequence.incrementAndGet());
                    var result=JSON.createObjectNode().put("id",remote).put("reference",ref).put("domain","test")
                        .put("transaction",transactions.get(body.get("transaction").asText()).get("id").asInt())
                        .put("amount",body.get("amount").asLong()).put("currency","ZAR").put("status",refundStatus);
                    refunds.put(remote,result);data=result;
                } else if(path.startsWith("/refund/")) data=refunds.get(path.substring(8));
                byte[] response=JSON.writeValueAsBytes(data==null?Map.of("status",false):Map.of("status",true,"data",data));
                x.sendResponseHeaders(data==null?404:200,response.length);
                x.getResponseBody().write(response);
                x.close();
            });
            server.start();
            return server;
        } catch(IOException ex) { throw new UncheckedIOException(ex); }
    }
    @AfterAll static void stop() { server.stop(0); }
    @Autowired IamService iam;
    @Autowired BillingStore b;
    @Autowired PaymentCollections collections;
    @Autowired PaymentMethods methods;
    @Autowired PaymentVerification verification;
    @Autowired PaymentRefunds refund;
    @Autowired SubscriptionService service;
    @Autowired PaymentJobs jobs;
    @Autowired TransactionTemplate tx;
    @Autowired BillingQueries queries;
    @Autowired CollectionReports reports;
    @Autowired MockMvc mvc;
    @Autowired EntitlementService access;
    @Autowired PaymentGatewayRegistry registry;
    @Autowired CredentialCipher cipher;
    UUID wid,actor,iid;
    Cookie user;
    String root;

    @BeforeEach void fixture() {
        now=BASE;
        outcome="success"; refundStatus="processed";disconnect=false;timeout=false;list=List.of();
        String slug="p"+UUID.randomUUID();
        String email=slug+"@example.test";
        String password="strong-test-password";
        var owner=iam.bootstrap("test-fixture","Billing test",slug,email,"Owner",password);
        actor=(UUID)owner.get("userId");wid=(UUID)owner.get("workspaceId");
        user=new Cookie(IamService.COOKIE,iam.login(email,password).value());
        root="/api/workspaces/"+wid+"/billing";
        b.db.update("update billing_settings set config=jsonb_set(config,'{currencies}','[\"ZAR\",\"USD\"]')");
        b.db.update("update payment_consent set enabled=false");
        var selection=new SubscriptionService.Selection(id(b.offer("STARTER"),"id"),"MONTHLY","ZAR",new BigDecimal("99.99"),b.contract(wid,false).get("revision").asLong());
        iid=id((JsonNode)service.change(wid,actor,selection,"test",true,false),"id");
    }
    PaymentCollections.Checkout start() { return collections.start(wid,actor,iid,UUID.randomUUID(),true,"v1"); }
    PaymentCollections.Checkout pay() {
        var p=start();
        assertThat(verification.verify(wid,p.id()).get("status").asText()).isEqualTo("APPROVED");
        return p;
    }
    void advance(int days) {
        now=BASE.plusDays(days);
        tx.executeWithoutResult(status->service.advance(wid));
    }
    String signature(byte[] body,long stamp) throws Exception {
        Mac mac=Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec("whsec_fixture".getBytes(StandardCharsets.UTF_8),"HmacSHA512"));
        mac.update((stamp+".").getBytes(StandardCharsets.US_ASCII));
        return "t="+stamp+",v1=whk_fixture:"+HexFormat.of().formatHex(mac.doFinal(body));
    }
    @Test void webhookBeforeBrowserAndReplay() throws Exception {
        var p=start();
        assertThat(collections.resume(wid,actor,p.id()).url()).isEqualTo(p.url());
        assertThatThrownBy(()->collections.resume(wid,UUID.randomUUID(),p.id())).isInstanceOf(ApiException.class);
        byte[] raw=JSON.writeValueAsBytes(Map.of("event","charge.success","data",transactions.get(p.reference())));
        long stamp=now.toEpochSecond();
        for(String invalid:List.of("bad",signature(raw,stamp-301),signature(new byte[]{1},stamp)))
            mvc.perform(post("/api/webhooks/paystack").header("Paystack-Signature",invalid).content(raw)).andExpect(status().isUnauthorized());
        for(int i=0;i<2;i++)
            mvc.perform(post("/api/webhooks/paystack").header("Paystack-Signature",signature(raw,stamp)).content(raw)).andExpect(status().isOk());
        jobs.inbox();
        var events=b.rows("select * from payment_webhook where reference=?",p.reference());
        assertThat(events).hasSize(1);
        assertThat(events.toString()).doesNotContain("AUTH_private");
        assertThat(events.getFirst().path("status").asText()).isEqualTo("PROCESSED");
        jobs.replay(actor,id(events.getFirst(),"id"));jobs.inbox();
        mvc.perform(post(root+"/payments/"+p.id()+"/verify").cookie(user)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        assertThat(b.rows("select * from payment_receipt where payment_id=?",p.id())).hasSize(1);
        assertThatThrownBy(()->b.db.update("update billing_payment set status='FAILED' where id=?",p.id()))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->collections.resume(wid,actor,p.id())).isInstanceOf(ApiException.class);
        assertThat(b.rows("select * from notification where workspace_id=? and billing_key=?",wid,"payment:"+p.id())).hasSize(1);
        assertThat(queries.receipt(wid,p.id()).getBody()).startsWith("%PDF".getBytes());
        assertThat(queries.details(wid,false).toString()).doesNotContain("AUTH_private","encrypted_code","SIG_fixture");
        assertThat(methods.current(wid).get("encrypted_code").asText()).doesNotContain("AUTH_private");
        assertThat(b.contract(wid,false).get("code").asText()).isEqualTo("STARTER");
        assertThat(access.effective(wid,null).get("USERS").asInt()).isEqualTo(5);
    }
    @Test void callbackFirstAndAdminOnlyApi() throws Exception {
        assertThatThrownBy(()->registry.get("STRIPE",PaymentGateway.Capability.HOSTED)).isInstanceOf(ApiException.class);
        for(String request:List.of("{\"accepted\":false,\"terms\":\"v1\"}","{\"accepted\":true,\"terms\":\"v1\",\"amount\":1}"))
            mvc.perform(post(root+"/invoices/"+iid+"/pay").cookie(user).header("Idempotency-Key",UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isBadRequest());
        var p=pay();
        var result=transactions.get(p.reference());
        byte[] raw=JSON.writeValueAsBytes(Map.of("event","charge.success","data",result));
        mvc.perform(post("/api/webhooks/paystack").header("Paystack-Signature",signature(raw,now.toEpochSecond())).content(raw))
            .andExpect(status().isOk());
        jobs.inbox();
        assertThat(b.rows("select * from payment_event where payment_id=?",p.id())).hasSize(1);
        mvc.perform(get(root+"/payments/"+p.id()+"/receipt").cookie(user)).andExpect(status().isOk()).andExpect(content().contentType("application/pdf"));
        var card=id(methods.current(wid),"id");
        String other="other-"+UUID.randomUUID();
        var stranger=iam.bootstrap("test-fixture","Other team",other,other+"@example.test","Other","other-test-password");
        UUID tenant=(UUID)stranger.get("workspaceId");
        assertThatThrownBy(()->methods.change(tenant,(UUID)stranger.get("userId"),card,"DEFAULT",null)).isInstanceOf(ApiException.class);
        mvc.perform(put("/api/workspaces/"+tenant+"/billing/auto-renewal").cookie(user).contentType(MediaType.APPLICATION_JSON)
            .content("{\"accepted\":false}")).andExpect(status().isNotFound());
        assertThat(methods.consented(wid)).isTrue();
    }
    @Test void changedMerchantModeAndKeysFailClosed() {
        var env=new org.springframework.mock.env.MockEnvironment();
        env.setActiveProfiles("test");
        var cfg=registry.policy;
        assertThatThrownBy(()->new PaystackGateway(env.withProperty("PAYSTACK_SECRET_KEY","sk_live_fixture"),cfg,b,
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->b.db.update("update merchant_environment set environment='LIVE'"))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
        var p=pay();
        String oldKey=cfg.key;
        try {
            cfg.oldId=cfg.keyId;cfg.oldKey=oldKey;cfg.keyId="2";cfg.key=oldKey+"-rotated";
            assertThat(methods.code(methods.current(wid))).isEqualTo("AUTH_private");
            assertThat(methods.current(wid).path("encrypted_code").asText()).startsWith("2:");
        } finally { cfg.key=oldKey;cfg.keyId="1";cfg.oldId="";cfg.oldKey=""; }
        assertThatThrownBy(()->refund.initiate(actor,p.id(),UUID.randomUUID(),
            new PaymentRefunds.Request(BigDecimal.ONE,"",true))).isInstanceOf(ApiException.class);
    }
    @Test void checkoutAndSchedulerRaces() throws Exception {
        UUID key=UUID.randomUUID();
        int before=initializations.get();
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<PaymentCollections.Checkout> call=()->collections.start(wid,actor,iid,key,true,"v1");
            var a=pool.submit(call);var c=pool.submit(call);
            var p=a.get();
            assertThat(c.get().id()).isEqualTo(p.id());
            assertThat(initializations.get()).isEqualTo(before+1);
            assertThatThrownBy(this::start).isInstanceOf(ApiException.class);
            assertThatThrownBy(()->collections.start(wid,actor,null,key,true,"v1")).isInstanceOf(ApiException.class);
            verification.verify(wid,p.id());
            advance(28);
            int initial=charges.get();
            assertThat(collections.due()).contains(wid);
            var left=pool.submit(()->collections.collect(wid));var right=pool.submit(()->collections.collect(wid));
            left.get();right.get();
            assertThat(charges.get()).isEqualTo(initial+1);
            assertThat(time(b.contract(wid,false),"period_end")).isEqualTo(BASE.plusMonths(2));
            assertThat(b.rows("select * from invoice where workspace_id=? and status='PAID'",wid)).hasSize(2);
        }
    }
    @Test void failureGraceRetryAndRecoveryPreserveHold() {
        pay();advance(28);
        outcome="failed";collections.collect(wid);
        assertThat(collections.due()).doesNotContain(wid);
        assertThat(access.enabled(wid,"LEAD_MANAGEMENT")).isTrue();
        advance(29);
        assertThat(collections.due()).contains(wid);
        outcome="success";collections.collect(wid);
        assertThat(b.contract(wid,false).get("status").asText()).isEqualTo("ACTIVE");
        advance(59);
        outcome="failed";collections.collect(wid);
        advance(67);
        assertThat(access.enabled(wid,"LEAD_MANAGEMENT")).isFalse();
        advance(73);
        assertThat(b.contract(wid,false).get("status").asText()).isEqualTo("SUSPENDED");
        service.action(wid,actor,"SUSPEND","risk",0,true);
        iid=id(service.open(wid),"id");
        pay();
        assertThat(b.contract(wid,false).path("held").asBoolean()).isTrue();
        assertThat(access.enabled(wid,"LEAD_MANAGEMENT")).isFalse();
    }
    @Test void lostChargeResponseNeverRedispatchesAndScanRecovers() {
        pay();advance(28);
        iid=id(service.open(wid),"id");
        int initial=charges.get();
        outcome="pending";disconnect=true;
        collections.collect(wid);
        collections.collect(wid);
        assertThatThrownBy(this::start).isInstanceOf(ApiException.class);
        var payment=b.one("select * from billing_payment where invoice_id=?",iid);
        var result=transactions.get(payment.get("reference").asText());
        result.put("status","success");list=List.of(result);
        now=now.plusHours(1);
        jobs.reconcile();jobs.run();
        assertThat(charges.get()).isEqualTo(initial+1);
        assertThat(service.open(wid)).isNull();
        assertThat(b.rows("select * from payment_comparison where reference=? and finding='MISSING_WEBHOOK'",payment.get("reference").asText())).hasSize(1);
    }
    @Test void mismatchesAndLateEventsCannotGrantOrRegress() {
        var p=start();var data=transactions.get(p.reference());
        for(String field:List.of("domain","currency","amount","reference")) {
            var old=data.get(field);data.put(field,"wrong");
            assertThat(verification.verify(wid,p.id()).get("status").asText()).isEqualTo("PENDING");
            data.set(field,old);
        }
        assertThat(service.open(wid)).isNotNull();
        verification.verify(wid,p.id());
        data.put("status","failed");
        assertThat(verification.verify(wid,p.id()).get("status").asText()).isEqualTo("APPROVED");
        assertThat(service.open(wid)).isNull();
    }
    @Test void pendingAndConcurrentRefundsReserveBalance() throws Exception {
        var p=pay();refundStatus="pending";
        var input=new PaymentRefunds.Request(new BigDecimal("60.00"),"Customer request",true);
        var before=refundPosts.get();
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<JsonNode> action=()->{
                try { return refund.initiate(actor,p.id(),UUID.randomUUID(),input); }
                catch(ApiException ex) { return null; }
            };
            var left=pool.submit(action); var right=pool.submit(action);
            var r=left.get();var other=right.get();
            if(r==null) r=other;
            assertThat(r).isNotNull();
            var key=id(r,"id");
            assertThat(refund.initiate(actor,p.id(),key,input).path("status").asText()).isEqualTo("PROCESSING");
            assertThat(refundPosts.get()).isEqualTo(before+1);
            refunds.get(r.path("remote_id").asText()).put("status","processed");
            refund.check(key);refund.check(key);
            assertThat(b.rows("select * from billing_adjustment where payment_id=?",p.id())).hasSize(1);
            assertThatThrownBy(()->refund.initiate(actor,p.id(),UUID.randomUUID(),input)).isInstanceOf(ApiException.class);
        }
        for(String section:List.of("transactions","failed","attempts","scheduled","overdue","refunds","reconciliation","webhooks"))
            reports.rows(section,Map.of("business","Billing"),0,25);
        assertThat(reports.summary(Map.of("reference",p.reference())).get("cash").toString()).contains("99.99","39.89");
    }
    @Test void setupWithdrawalAndTenantBoundaries() throws Exception {
        var setup=collections.start(wid,actor,null,UUID.randomUUID(),true,"v1");
        assertThat(transactions.get(setup.reference()).get("amount").asInt()).isEqualTo(100);
        verification.verify(wid,setup.id());
        assertThat(service.open(wid)).isNotNull();
        var card=id(methods.current(wid),"id");
        var pending=start();
        methods.change(wid,actor,null,"DISABLE",null);
        verification.verify(wid,pending.id());
        assertThat(methods.consented(wid)).isFalse();
        assertThatThrownBy(()->verification.verify(UUID.randomUUID(),setup.id())).isInstanceOf(ApiException.class);
        mvc.perform(get("/api/workspaces/"+UUID.randomUUID()+"/billing/payments/"+pending.id()).cookie(user)).andExpect(status().isNotFound());
        mvc.perform(post("/api/platform/billing/collections/transactions/"+pending.id()+"/refunds").cookie(user)
            .header("Idempotency-Key",UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"confirmed\":true,\"reason\":\"x\",\"amount\":1}")).andExpect(status().isForbidden());
        methods.change(wid,actor,card,"REMOVE",null);
        assertThat(methods.current(wid)).isNull();
        advance(28);
        assertThat(collections.due()).doesNotContain(wid);
    }
    @Test void annualTrialConversionAndCancellationRespectConsent() {
        service.action(wid,actor,"ABANDON","replace",0,false);
        b.db.update("update subscription set status='TRIALING',trial_start=?,trial_end=?,period_start=?,period_end=? where workspace_id=?",
            now,now.plusDays(7),now,now.plusDays(7),wid);
        var annual=new SubscriptionService.Selection(id(b.offer("PROFESSIONAL"),"id"),"ANNUAL","ZAR",new BigDecimal("450.00"),
            b.contract(wid,false).path("revision").asLong());
        service.change(wid,actor,annual,"trial choice",true,true);
        var setup=collections.start(wid,actor,null,UUID.randomUUID(),true,"v1");
        verification.verify(wid,setup.id());
        advance(7);collections.collect(wid);
        assertThat(time(b.contract(wid,false),"period_end")).isEqualTo(now.plusYears(1));
        advance(372);collections.collect(wid);
        assertThat(time(b.contract(wid,false),"period_end")).isEqualTo(now.plusYears(1));
        service.action(wid,actor,"CANCEL","stop",0,false);
        assertThat(methods.consented(wid)).isFalse();
        assertThat(b.contract(wid,false).get("code").asText()).isEqualTo("PROFESSIONAL");
        advance(738);
        assertThat(b.contract(wid,false).get("code").asText()).isEqualTo("FREE");
        assertThat(collections.due()).doesNotContain(wid);
    }
    @Test void expiredCardCanBeReplacedAndWebhookLeaseRecovered() throws Exception {
        var first=pay();
        b.db.update("update payment_method set expiry=? where workspace_id=?",now.minusDays(1).toLocalDate(),wid);
        assertThat(methods.current(wid)).isNull();
        var setup=collections.start(wid,actor,null,UUID.randomUUID(),true,"v1");
        ((ObjectNode)transactions.get(setup.reference()).get("authorization")).put("signature","SIG_new").put("last4","0007");
        byte[] raw=JSON.writeValueAsBytes(Map.of("event","charge.success","data",transactions.get(setup.reference())));
        mvc.perform(post("/api/webhooks/paystack").header("Paystack-Signature",signature(raw,now.toEpochSecond())).content(raw))
            .andExpect(status().isOk());
        b.db.update("update payment_webhook set status='PROCESSING',available=? where reference=?",now.plusMinutes(3),setup.reference());
        jobs.inbox();assertThat(methods.current(wid)).isNull();
        now=now.plusMinutes(4);
        jobs.inbox();
        assertThat(methods.current(wid).path("last_four").asText()).isEqualTo("0007");
        assertThat(b.rows("select * from payment_method where workspace_id=? and is_default",wid)).hasSize(1);
        assertThat(queries.receipt(wid,first.id()).getBody()).isNotEmpty();
    }
    @Test void disputedFundsAndReversalsGoToReview() throws Exception {
        var p=pay();
        byte[] raw=JSON.writeValueAsBytes(Map.of("event","charge.dispute.create","data",Map.of("transaction",Map.of("reference",p.reference()))));
        mvc.perform(post("/api/webhooks/paystack").header("Paystack-Signature",signature(raw,now.toEpochSecond())).content(raw))
            .andExpect(status().isOk());
        jobs.inbox();
        assertThatThrownBy(()->refund.initiate(actor,p.id(),UUID.randomUUID(),new PaymentRefunds.Request(BigDecimal.ONE,"dispute",true)))
            .isInstanceOf(ApiException.class);
        transactions.get(p.reference()).put("status","reversed");
        assertThat(verification.verify(wid,p.id()).path("status").asText()).isEqualTo("APPROVED");
        assertThat(b.rows("select * from payment_comparison where reference=? and finding in ('DISPUTE_CREATE','REVERSED')",p.reference())).hasSize(2);
    }
    @Test void hostedHttpJourneyThenOperatorRefundAndExport() throws Exception {
        var response=mvc.perform(post(root+"/invoices/"+iid+"/pay").cookie(user).header("Idempotency-Key",UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON).content("{\"accepted\":true,\"terms\":\"v1\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.url").value("https://checkout.paystack.com/example")).andReturn().getResponse();
        var checkout=b.parse(response.getContentAsString());
        String pid=checkout.get("id").asText();
        assertThat(transactions.get(checkout.get("reference").asText()).path("amount").asLong()).isEqualTo(9999);
        mvc.perform(post(root+"/payments/"+pid+"/verify").cookie(user)).andExpect(status().isOk())
            .andExpect(jsonPath("$.receipt").value(true));
        String ops="/api/platform/billing/collections/";
        String secret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        b.db.update("insert into platform_admin(user_id,totp_ciphertext) values(?,?)",actor,cipher.forPlatform().encrypt(secret));
        mvc.perform(get(ops+"transactions/export").cookie(user)).andExpect(status().isForbidden());
        mvc.perform(post("/api/platform/authenticate").cookie(user).contentType(MediaType.APPLICATION_JSON)
            .content(JSON.writeValueAsBytes(Map.of("password","strong-test-password","code",PlatformSecurity.code(secret,now.toEpochSecond()/30)))))
            .andExpect(status().isOk());
        var key=UUID.randomUUID();
        for(int i=0;i<2;i++) mvc.perform(post(ops+"transactions/"+pid+"/refunds").cookie(user).header("Idempotency-Key",key)
            .contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true,\"amount\":\"99.99\",\"reason\":\"Return\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCESSFUL"));
        var csv=mvc.perform(get(ops+"refunds/export").cookie(user).param("reference",checkout.get("reference").asText()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(csv).contains("99.99","SUCCESSFUL").doesNotContain("AUTH_private","SIG_fixture","encrypted_code");
        assertThat(b.contract(wid,false).get("status").asText()).isEqualTo("ACTIVE");
    }
    @Test void timeoutAfterAcceptanceUsesOnlyVerification() {
        pay();advance(28);
        int initial=charges.get();
        timeout=true;
        collections.collect(wid);collections.collect(wid);
        assertThat(charges.get()).isEqualTo(initial+1);
        assertThat(service.open(wid)).isNull();
        assertThat(b.rows("""
            select * from payment_comparison c join billing_payment p on p.reference=c.reference
            where p.workspace_id=? and c.finding='TIMEOUT'
            """,wid)).hasSize(1);
    }
    @Test void legacySignatureOnlyWhenNoSigningSecretConfigured() throws Exception {
        var env=new org.springframework.mock.env.MockEnvironment();
        env.setActiveProfiles("test");
        env.withProperty("PAYSTACK_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort())
            .withProperty("PAYSTACK_SECRET_KEY","sk_test_fixture").withProperty("PAYSTACK_CALLBACK_URL","http://localhost:4200/billing")
            .withProperty("app.allowed-origin","http://localhost:4200");
        var legacy=new PaystackGateway(env,registry.policy,b,new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        byte[] body="{ \"event\":\"charge.success\", \"data\":{} }".getBytes(StandardCharsets.UTF_8);
        var headers=new HttpHeaders();
        var mac=Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec("sk_test_fixture".getBytes(StandardCharsets.UTF_8),"HmacSHA512"));
        headers.set("x-paystack-signature",HexFormat.of().formatHex(mac.doFinal(body)));
        assertThat(legacy.authenticate(body,headers).type()).isEqualTo("charge.success");
        assertThatThrownBy(()->jobs.receive("PAYSTACK",body,headers)).isInstanceOf(ApiException.class);
    }
    @Test void nonReusableAuthorizationAndManualConflict() throws Exception {
        var p=start();
        ((ObjectNode)transactions.get(p.reference()).get("authorization")).put("reusable",false);
        mvc.perform(post(root+"/manual-payments").cookie(user).param("invoice",iid.toString()).param("reference","dup")
            .param("method","Cash").param("amount","10").param("currency","ZAR").param("date",now.toLocalDate().toString()))
            .andExpect(status().isConflict());
        verification.verify(wid,p.id());
        assertThat(methods.current(wid)).isNull();
        assertThat(methods.consented(wid)).isFalse();
        advance(28);
        assertThat(collections.due()).doesNotContain(wid);
    }
    @Test void upgradeFailureLeavesPaidPeriodAndLateSuccessIsReviewed() {
        pay();advance(7);
        var s=b.contract(wid,false);
        var upgrade=new SubscriptionService.Selection(id(b.offer("PROFESSIONAL"),"id"),"MONTHLY","ZAR",new BigDecimal("150.00"),
            s.path("revision").asLong());
        var invoice=(JsonNode)service.change(wid,actor,upgrade,"upgrade",true,false);
        assertThat(invoice.get("discount").decimalValue()).isPositive();
        iid=id(invoice,"id");
        var failed=start();
        transactions.get(failed.reference()).put("status","failed");
        verification.verify(wid,failed.id());
        assertThat(b.contract(wid,false).get("plan_id")).isEqualTo(s.get("plan_id"));
        assertThat(b.contract(wid,false).get("period_end")).isEqualTo(s.get("period_end"));
        service.action(wid,actor,"ABANDON","cancel change",0,false);
        service.action(wid,actor,"CANCEL","stop",0,false);
        transactions.get(failed.reference()).put("status","success");
        verification.verify(wid,failed.id());
        assertThat(b.rows("select * from payment_comparison where reference=? and finding='UNALLOCATED'",failed.reference())).hasSize(1);
        assertThat(b.contract(wid,false).path("cancel_at_end").asBoolean()).isTrue();
    }
}
