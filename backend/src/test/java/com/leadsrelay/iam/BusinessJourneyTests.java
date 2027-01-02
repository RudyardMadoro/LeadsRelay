package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.*;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.*;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers @SpringBootTest(properties="app.billing-sandbox=true") @AutoConfigureMockMvc @ActiveProfiles("local")
class BusinessJourneyTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("app.bootstrap-secret",()->"test-bootstrap");
        r.add("app.test-invite-token",()->"false");
        r.add("app.credential-encryption-key",()->"fixture-short-connector-key");
        r.add("PLATFORM_MFA_ENCRYPTION_KEY",()->"fixture-key-long-enough-for-local-tests");
        r.add("REGISTRATION_CODE_KEY",()->Base64.getEncoder().encodeToString(new byte[32]));
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;
    @Autowired IamService iam;
    @Autowired CredentialCipher cipher;
    @Autowired NotificationWorker mail;
    @Autowired TransactionTemplate tx;
    @Autowired WorkService work;
    @Autowired IntegrationService integrations;
    @MockitoBean JavaMailSender smtp;
    final String password="a long testing password";
    final String email="owner-"+UUID.randomUUID()+"@example.test";
    final String secret="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    final Map<String,String> profile=Map.of("name","Bluebird","industry","Retail","country","South Africa",
        "email","desk@example.test","phone","+27820000001");
    final String reg="/api/registration",platform="/api/platform";
    final List<String> delivered=new ArrayList<>();
    Cookie owner,operator;
    String base,onboarding;
    UUID wid;

    @BeforeEach void init() {
        db.update("delete from request_bucket");
        db.update("update platform_policy set enabled=true,manual=false,rate=200");
        db.update("update notification set finished_at=now() where finished_at is null");
        when(smtp.createMimeMessage()).thenAnswer(i->new JavaMailSenderImpl().createMimeMessage());
        doAnswer(i->{
            MimeMessage message=i.getArgument(0);
            var root=(jakarta.mail.Multipart)message.getContent();
            Object part=root.getBodyPart(0).getContent();
            while(part instanceof jakarta.mail.Multipart multi) part=multi.getBodyPart(0).getContent();
            delivered.add(part.toString());
            return null;
        }).when(smtp).send(any(MimeMessage.class));
    }

    MvcResult call(MockHttpServletRequestBuilder request,Cookie session,Object body,int expected) throws Exception {
        if(session!=null) request.cookie(session);
        if(body!=null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        return mvc.perform(request).andExpect(status().is(expected)).andReturn();
    }
    JsonNode read(String path,Cookie cookie) throws Exception {
        return json.readTree(call(get(path),cookie,null,200).getResponse().getContentAsString());
    }
    String link() {
        while(Boolean.TRUE.equals(tx.execute(status->mail.deliver()))) { /* drain */ }
        var match=Pattern.compile("#([A-Za-z0-9_-]{43})").matcher(delivered.getLast());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }
    Map<String,Object> admin(UUID id,boolean existing) {
        return Map.ofEntries(Map.entry("requestId",id),Map.entry("firstName","Jo"),Map.entry("lastName","Shaw"),
            Map.entry("email",email),Map.entry("mobile","+27820000001"),Map.entry("password",password),
            Map.entry("confirmation",password),Map.entry("termsAccepted",true),Map.entry("privacyAccepted",true),
            Map.entry("termsVersion","test"),Map.entry("privacyVersion","test"),Map.entry("existing",existing));
    }
    String register() throws Exception {
        UUID id=UUID.randomUUID();
        call(post(reg),null,Map.of("requestId",id,"profile",profile),200);
        try(var executor=Executors.newFixedThreadPool(2)) {
            Callable<MvcResult> submit=()->call(post(reg+"/admin"),null,admin(id,false),200);
            var first=executor.submit(submit); var second=executor.submit(submit);
            first.get(); second.get();
        }
        assertThat(db.queryForObject("select count(*) from notification where registration_id=(select id from registration where request_key=?)",Integer.class,id)).isOne();
        return link();
    }
    void verify(String token) throws Exception {
        var body=Map.of("token",token,"password",password);
        owner=call(post(reg+"/verify"),null,body,200).getResponse().getCookie(IamService.COOKIE);
        call(post(reg+"/verify"),null,body,410);
        wid=UUID.fromString(read("/api/auth/me",owner).get("activeWorkspaceId").asText());
        base="/api/workspaces/"+wid;
        onboarding=base+"/onboarding";
        call(get(base+"/services"),owner,null,423);
        call(post(onboarding+"/launch"),owner,null,400);
        var initial=read(onboarding,owner);
        call(put(onboarding),owner,Map.of("profile",profile,"currency","ZAR","timezone","Africa/Johannesburg",
          "dateFormat","DD/MM/YYYY","timeFormat","24h","automatic",true,"pipeline",initial.get("pipeline"),
          "services",List.of(Map.of("name","Sales","active",true,"teamIds",List.of(),"memberIds",List.of(),"version",0))),200);
        owner=new Cookie(IamService.COOKIE,iam.login(email,password).value());
        assertThat(read(onboarding,owner).get("step").asInt()).isEqualTo(5);
    }
    void launch() throws Exception {
        for(int step:List.of(5,6)) call(post(onboarding+"/progress"),owner,Map.of("completed",step),200);
        for(int i=0;i<2;i++) call(post(onboarding+"/launch"),owner,null,200);
        assertThat(db.queryForObject("select count(*) from notification where workspace_id=? and kind in ('WELCOME','PENDING_APPROVAL')",Integer.class,wid)).isOne();
    }

    void authenticate() throws Exception {
        String id=UUID.randomUUID().toString();
        var user=iam.bootstrap("test-bootstrap","Ops",id,id+"@example.test","Ops",password).get("userId");
        db.update("insert into platform_admin(user_id,totp_ciphertext) values(?,?)",user,cipher.forPlatform().encrypt(secret));
        operator=new Cookie(IamService.COOKIE,iam.login(id+"@example.test",password).value());
        call(get(platform+"/overview"),operator,null,403);
        var challenge=Map.of("password",password,"code",PlatformSecurity.code(secret,Instant.now().getEpochSecond()/30));
        call(post(platform+"/authenticate"),operator,challenge,200);
        call(post(platform+"/authenticate"),operator,challenge,403);
    }
    void change(String action,int version,int status) throws Exception {
        call(post(platform+"/businesses/"+wid),operator,Map.of("action",action,"version",version,"reason","Test review"),status);
    }

    @Autowired MarketingWorker marketing;
    @Test void catalogueProjectsOnlyPublishedPublicTermsAndSupportedCurrencies() {
        tx.executeWithoutResult(status->{
            db.update("update billing_plan set draft=jsonb_build_object('name','Draft only') where code='STARTER'");
            db.update("update billing_settings set config=jsonb_set(config,'{currencies}','[\"USD\",\"ZAR\"]'::jsonb)");
            db.update("""
                insert into plan_version(code,version,terms) select code,version+1,
                  terms||'{"prices":{"USD":{"MONTHLY":10,"ANNUAL":120},"ZAR":{"MONTHLY":220,"ANNUAL":2000},"EUR":{"MONTHLY":40}},
                    "override":"private","limits":{"USERS":3,"OTHER":45}}'::jsonb from current_offer where code='STARTER'
                """);
            var catalog=new PublicPricing(store);
            var plan=catalog.catalogue().plans().stream().filter(p->p.code().equals("STARTER")).findFirst().orElseThrow();
            assertThat(plan.prices().keySet()).containsExactly("USD","ZAR");
            assertThat(plan.limits()).doesNotContainKey("OTHER");
            assertThat(plan.prices().get("USD").saving()).isZero();
            assertThat(plan.prices().get("ZAR").saving()).isEqualByComparingTo("640.00");
            assertThat(plan.toString()).doesNotContain("private","Draft only");
            db.update("""
                insert into plan_version(code,version,terms) select code,version+1,jsonb_set(terms,'{visible}','false')
                from current_offer where code='STARTER'
                """);
            assertThat(catalog.visible("STARTER")).isFalse();
            assertThat(catalog.catalogue().plans()).noneMatch(p->p.code().equals("STARTER"));
            status.setRollbackOnly();
        });
    }

    @Test void websiteAcquisitionAndPlanRevalidation() throws Exception {
        final String publicApi="/api/public/",acquisition="/api/platform/acquisition/";
        var plans=read(publicApi+"pricing",null);
        assertThat(plans.toString()).doesNotContain("LEGACY","revision","actor","instructions","draft","issuer");
        assertThat(plans.path("plans").toString()).contains("STARTER","PROFESSIONAL","ENTERPRISE");
        var choice=new HashMap<String,Object>(Map.of("code","STARTER","version",store.offer("STARTER").path("version").asInt(),
            "currency","USD","cycle","ANNUAL"));
        for(var key:List.of("code","currency","cycle","version")){
            var bad=new HashMap<>(choice);
            bad.put(key,switch(key){case "code"->"LEGACY";case "cycle"->"DAILY";case "version"->100000;default->"EUR";});
            call(post(reg),null,Map.of("profile",profile,"requestId",UUID.randomUUID(),"choice",bad),key.equals("cycle")?400:409);
        }
        db.update("update marketing_settings set analytics=true");
        var touch=Map.of("source","partner","campaign","acquisition-test","landing","/pricing");
        var attribution=Map.of("first",touch,"last",touch,"analytics",true);
        var visit=Map.of("id",UUID.randomUUID(),"visitor",UUID.randomUUID(),"page","/pricing","attribution",attribution);
        for(int i=0;i<2;i++)call(post(publicApi+"visits"),null,visit,204);
        call(post(publicApi+"visits"),null,Map.of("id",UUID.randomUUID(),"visitor",UUID.randomUUID(),"page","/verify","attribution",attribution),400);
        UUID key=UUID.randomUUID();
        call(post(reg),null,Map.of("profile",profile,"requestId",key,"choice",choice,"attribution",attribution),200);
        call(post(reg+"/admin"),null,admin(key,false),200);
        verify(link());
        assertThat(read(onboarding,owner).at("/intent/cycle").asText()).isEqualTo("ANNUAL");
        assertThat(read(base+"/billing",owner).at("/intent/state").asText()).isEqualTo("CURRENT");
        tx.executeWithoutResult(status->{
            db.update("""
                insert into plan_version(code,version,terms) select code,version+1,
                  jsonb_set(terms,'{prices,USD,ANNUAL}','510'::jsonb) from current_offer where code='STARTER'
                """);
            assertThat(PublicPricing.intent(store,wid).path("state").asText()).isEqualTo("CHANGED");
            db.update("update billing_plan set status='INACTIVE' where code='STARTER'");
            assertThat(PublicPricing.intent(store,wid).path("state").asText()).isEqualTo("UNAVAILABLE");
            assertThat(new PublicPricing(store).catalogue().plans()).noneMatch(o->o.code().equals("STARTER"));
            db.update("update registration set created_at=now()-interval '31 days' where request_key=?",key);
            assertThat(PublicPricing.intent(store,wid).path("state").asText()).isEqualTo("EXPIRED");
            status.setRollbackOnly();
        });
        launch();
        call(get(acquisition+"overview"),owner,null,403);
        authenticate();
        UUID other=UUID.randomUUID();
        var details=new HashMap<String,Object>(Map.of("name","Example Visitor","business","Example Business","email",email,
            "channel","Email","country","South Africa","message","Review my options"));
        var submission=new HashMap<String,Object>(Map.of("requestId",UUID.randomUUID(),"plan","ENTERPRISE","details",details,
            "privacyAccepted",true,"privacyVersion","test","workspaceId",other,"attribution",attribution));
        String contact=publicApi+"contact-enquiries";
        details.put("message","<script>invalid</script>");
        call(post(contact),null,submission,400);
        details.put("message","Review my options");
        call(post(contact).header("Origin","https://unrelated.test"),null,submission,403);
        call(post(contact).contentType(MediaType.APPLICATION_JSON).content("a".repeat(17000)),null,null,413);
        for(int i=0;i<2;i++)call(post(contact),null,submission,202);
        assertThat(marketing.process()).isTrue();
        var rows=read(acquisition+"enquiries?source=partner",operator);
        assertThat(rows.path("total").asInt()).isOne();
        String item=acquisition+"enquiries/"+rows.at("/rows/0/id").asText();
        assertThat(read(item,operator).path("status").asText()).isEqualTo("PENDING");
        call(get(item),owner,null,403);
        var service=db.queryForObject("select id from workspace_service where workspace_id=?",UUID.class,wid);
        var config=new HashMap<String,Object>(Map.of("revision",1,"workspace_id",wid,"contact_service",service,"demo_service",service,
            "follow_up_hours",24,"analytics",true,"retention_days",180,"reason","Synthetic test"));
        call(put(acquisition+"settings"),operator,config,400);
        marketing.allowed=wid.toString();
        call(put(acquisition+"settings"),operator,config,200);
        assertThat(read(publicApi+"website",null).toString()).doesNotContain(wid.toString(),service.toString());
        db.update("update workspace_service set active=false where id=?",service);
        assertThat(marketing.process()).isTrue();
        assertThat(read(item,operator).path("status").asText()).isEqualTo("FAILED");
        db.update("update workspace_service set active=true where id=?",service);
        UUID user=db.queryForObject("insert into app_user(email,display_name,password_hash,email_verified_at) values(?,'Member','unused',now()) returning id",
            UUID.class,"rep-"+email);
        UUID rep=db.queryForObject("insert into workspace_membership(workspace_id,user_id,role) values(?,?,'SALES_REPRESENTATIVE') returning id",UUID.class,wid,user);
        db.update("insert into team_member(workspace_id,team_id,membership_id) select workspace_id,id,? from team where workspace_id=?",rep,wid);
        call(post(item+"/retry"),operator,Map.of(),200);
        assertThat(marketing.process()).isTrue();
        assertThat(read(item,operator).path("status").asText()).isEqualTo("PROCESSED");
        call(post(item+"/retry"),operator,Map.of(),200);
        assertThat(marketing.process()).isFalse();
        details.put("date",LocalDate.now().plusDays(3).toString());details.put("time","10:00");details.put("zone","Africa/Johannesburg");
        submission.put("requestId",UUID.randomUUID());
        call(post(publicApi+"demo-requests"),null,submission,202);
        assertThat(marketing.process()).isTrue();
        assertThat(db.queryForObject("select count(*) from contact where workspace_id=? and normalized_email=?",Integer.class,wid,email)).isOne();
        assertThat(db.queryForObject("select count(*) from lead where workspace_id=? and intake_source='WEBSITE'",Integer.class,wid)).isOne();
        assertThat(db.queryForObject("select count(*) from marketing_enquiry where workspace_id=?",Integer.class,wid)).isEqualTo(2);
        assertThat(db.queryForObject("select count(*) from lead_assignment where workspace_id=? and membership_id=?",Integer.class,wid,rep)).isOne();
        for(int i=0;i<2;i++)assertThat(tx.execute(status->marketing.followUp()).booleanValue()).isTrue();
        assertThat(tx.execute(status->marketing.followUp()).booleanValue()).isFalse();
        var report=read(acquisition+"overview?campaign=acquisition-test",operator);
        assertThat(report.at("/metrics/traffic/pricing_views").asInt()).isOne();
        assertThat(report.at("/metrics/registration/trials").asInt()).isOne();
        assertThat(report.at("/metrics/enquiries/demos").asInt()).isOne();
        assertThat(report.at("/metrics/enquiries/contacts").asInt()).isOne();
        call(get(acquisition+"export"),operator,null,200);
        for(int i=0;i<10;i++)call(post(contact).with(req->{req.setRemoteAddr("192.0.2.2");return req;}),null,Map.of(),400);
        for(int i=0;i<3;i++)call(post(contact).with(req->{req.setRemoteAddr("192.0.2.2");return req;}),null,Map.of(),i==2?429:400);
        db.update("update marketing_settings set analytics=false,workspace_id=null,contact_service=null,demo_service=null");
        marketing.allowed="";
    }

    @Autowired BillingJob billing;
    @Autowired PaymentService payments;

    @Test void billingDemoSeedsOnceAndRecordsPendingReview() throws Exception {
        var demo=new BillingDemo(store,subscriptions,payments,encoder);
        demo.password="private test demo password";
        demo.run(null); demo.run(null);
        assertThat(db.queryForObject("select count(*) from workspace where slug like 'billing-%'",Integer.class)).isEqualTo(12);
        assertThat(db.queryForObject("""
            select status from billing_payment p join workspace w on w.id=p.workspace_id where w.slug='billing-manual'
            """,String.class)).isEqualTo("PENDING");
        assertThat(db.queryForObject("""
            select status from subscription s join workspace w on w.id=s.workspace_id where w.slug='billing-suspended'
            """,String.class)).isEqualTo("SUSPENDED");
    }
    @Autowired SubscriptionService subscriptions;
    @Autowired EntitlementService entitlements;
    @Autowired LeadService leads;
    @Autowired BillingStore store;
    final String ops="/api/platform/billing";

    String startBilling() throws Exception {
        verify(register()); launch();
        var s=read(base+"/billing/subscription",owner);
        assertThat(s.get("code").asText()).isEqualTo("PROFESSIONAL");
        assertThat(Duration.between(BillingStore.time(s,"trial_start"),BillingStore.time(s,"trial_end")).toDays()).isEqualTo(14);
        tx.executeWithoutResult(t->subscriptions.provision(wid,null));
        assertThat(db.queryForObject("select count(*) from subscription_history where workspace_id=? and action='TRIAL_STARTED'",Integer.class,wid)).isOne();
        return base+"/billing";
    }
    void tick() { tx.executeWithoutResult(t->billing.process(wid)); }
    void expire() {
        passTrialBoundary();
        tick();
    }
    void passTrialBoundary() {
        db.update("""
            update subscription set trial_start=now()-interval '15 days',trial_end=now()-interval '1 day',
            period_start=now()-interval '15 days',period_end=now()-interval '1 day' where workspace_id=?
            """,wid);
    }
    Map<String,Object> choice(String plan,String cycle) {
        return Map.of("plan",store.offer(plan).get("id"),"currency","USD","cycle",cycle,"revision",store.contract(wid,false).get("revision"));
    }
    JsonNode send(String path,Cookie cookie,Object request) throws Exception {
        return json.readTree(call(post(path),cookie,request,200).getResponse().getContentAsString());
    }

    @Test void trialFreeCheckoutIsolationAndRenewal() throws Exception {
        String path=startBilling();
        expire();
        assertThat(read(path,owner).at("/subscription/code").asText()).isEqualTo("FREE");
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isFalse();
        authenticate();
        var before=usdRevenue(read(ops+"/analytics",operator));
        var input=choice("STARTER","ANNUAL");
        assertThat(send(path+"/changes/preview",owner,input).get("total").asInt()).isEqualTo(228);
        var invoice=send(path+"/changes",owner,input);
        var iid=invoice.get("id").asText();
        assertThat(send(path+"/changes",owner,input).get("id").asText()).isEqualTo(iid);
        assertThat(call(get(path+"/invoices/"+iid+"/pdf"),owner,null,200).getResponse().getContentAsByteArray()).startsWith("%PDF".getBytes());
        var p=send(path+"/checkout",owner,Map.of("invoice",iid,"reference","sandbox1"));
        String event=path+"/sandbox/"+p.get("id").asText();
        var confirmed=Map.of("key",UUID.randomUUID(),"outcome","APPROVED");
        send(event,owner,Map.of("key",UUID.randomUUID(),"outcome","PENDING"));
        send(event,owner,confirmed); send(event,owner,confirmed);
        assertThat(send(event,owner,Map.of("key",UUID.randomUUID(),"outcome","FAILED")).get("status").asText()).isEqualTo("APPROVED");
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isTrue();
        for(String sub:List.of("","/usage","/profile","/payments","/payments/"+p.get("id").asText(),"/subscription","/invoices/"+iid,"/invoices/"+iid+"/pdf"))
            call(get(path+sub),operator,null,404);
        call(get(ops+"/analytics"),owner,null,403);
        var report=read(ops+"/analytics",operator);
        var after=usdRevenue(report);
        assertThat(report.path("trend").size()).isPositive();
        for(String metric:List.of("mrr","arr","collected")) {
            var delta=after.get(metric).decimalValue().subtract(before.get(metric).decimalValue());
            assertThat(delta).as(metric).isEqualByComparingTo(metric.equals("mrr")?"19":"228");
        }
        assertThat(after.get("outstanding").decimalValue()).isEqualByComparingTo(before.get("outstanding").decimalValue());
        for(String page:List.of("subscriptions","payments","invoices","catalog",wid+"/details")) read(ops+"/"+page,operator);
        var s=store.contract(wid,false);
        assertThat(s.get("price").asInt()).isEqualTo(228);
        var next=choice("FREE","MONTHLY");
        send(path+"/changes",owner,next);
        assertThat(store.contract(wid,false).hasNonNull("next_plan")).isTrue();
        call(post(path+"/subscription/REACTIVATE"),owner,null,200);
        call(post(path+"/subscription/CANCEL"),owner,null,200);
        call(post(path+"/subscription/REACTIVATE"),owner,null,200);
        db.update("update subscription set period_start=now()-interval '1 year',period_end=now()-interval '1 hour' where workspace_id=?",wid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(this::tick); var c=pool.submit(this::tick); a.get(); c.get();
        }
        tick();
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("GRACE_PERIOD");
        assertThat(db.queryForObject("select count(*) from invoice where workspace_id=? and kind='RENEWAL'",Integer.class,wid)).isOne();
        db.update("update subscription set grace_end=now()-interval '1 day' where workspace_id=?",wid);
        tick();
        call(get(base+"/services"),owner,null,402);
        var renewal=read(path+"/invoices",owner).get(0);
        var retry=send(path+"/checkout",owner,Map.of("invoice",renewal.get("id"),"reference","retry"));
        send(path+"/sandbox/"+retry.get("id").asText(),owner,confirmed);
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("ACTIVE");
    }

    private JsonNode usdRevenue(JsonNode report) {
        for(var row:report.get("revenue")) if(row.get("currency").asText().equals("USD")) return row;
        throw new AssertionError("Expected USD revenue");
    }

    @Test void rejectedOrExcessiveManualPaymentLeavesInvoiceOpen() throws Exception {
        var path=startBilling();
        authenticate();
        var iid=send(path+"/changes",owner,choice("STARTER","MONTHLY")).get("id").asText();
        for(String amount:List.of("20","19")) {
            call(multipart(path+"/manual-payments").param("invoice",iid).param("method","Cash")
                .param("reference","cash-review").param("date",LocalDate.now(ZoneOffset.UTC).toString())
                .param("currency","USD").param("amount",amount),owner,null,amount.equals("19")?200:400);
        }
        var pid=read(path+"/payments",owner).get(0).get("id").asText();
        var review=ops+"/"+wid+"/payments/"+pid;
        send(review,operator,Map.of("action","REJECTED","reason","No matching deposit"));
        send(review,operator,Map.of("action","APPROVED","reason","Conflicting late decision"));
        assertThat(read(path+"/payments/"+pid,owner).get("status").asText()).isEqualTo("REJECTED");
        assertThat(read(path+"/invoices/"+iid,owner).get("balance").asInt()).isEqualTo(19);
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("TRIALING");
    }

    @Test void pricingPublicationAndDowngradeImpact() throws Exception {
        var path=startBilling();
        authenticate();
        var source=store.offer("PROFESSIONAL");
        String code="CUSTOM_"+wid.toString().substring(0,6).toUpperCase(Locale.ROOT);
        var terms=(com.fasterxml.jackson.databind.node.ObjectNode)source.get("terms");
        var body=new HashMap<String,Object>(Map.of("code",code,"action","PUBLISH","terms",terms,"reason","Custom contract","revision",0));
        send(ops+"/plans",operator,body);
        var first=send(path+"/changes",owner,choice(code,"MONTHLY"));
        var attempt=send(path+"/checkout",owner,Map.of("invoice",first.get("id"),"reference","failed"));
        send(path+"/sandbox/"+attempt.get("id").asText(),owner,Map.of("key",UUID.randomUUID(),"outcome","FAILED"));
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("TRIALING");
        attempt=send(path+"/checkout",owner,Map.of("invoice",first.get("id"),"reference","confirmed"));
        send(path+"/sandbox/"+attempt.get("id").asText(),owner,Map.of("key",UUID.randomUUID(),"outcome","APPROVED"));
        body.put("revision",2);
        ((com.fasterxml.jackson.databind.node.ObjectNode)terms.at("/prices/USD")).put("MONTHLY",69);
        send(ops+"/plans",operator,body);
        assertThat(store.contract(wid,false).get("price").asInt()).isEqualTo(49);
        assertThat(send(path+"/changes/preview",owner,choice(code,"MONTHLY")).get("discount").asInt()).isGreaterThan(47);
        for(int n=0;n<5;n++){
            var uid=db.queryForObject("insert into app_user(email,display_name,password_hash) values(?,'Rep','test') returning id",UUID.class,UUID.randomUUID()+"@example.test");
            db.update("insert into workspace_membership(workspace_id,user_id,role) values(?,?,'SALES_REPRESENTATIVE')",wid,uid);
        }
        var target=choice("STARTER","MONTHLY");
        var quote=send(path+"/changes/preview",owner,target);
        assertThat(quote.at("/excess/USERS").asInt()).isOne();
        assertThat(quote.get("scheduled").asBoolean()).isTrue();
        send(path+"/changes",owner,target);
        db.update("update subscription set period_start=now()-interval '1 month',period_end=now()-interval '1 hour' where workspace_id=?",wid);
        tick();
        assertThat(entitlements.usage(wid).path("USERS").asInt()).isEqualTo(6);
        assertThatThrownBy(()->iam.invite(owner.getValue(),wid,"one-more@example.test","SALES_REPRESENTATIVE",Set.of(),List.of()))
            .satisfies(ex->assertThat(EntitlementService.restriction(ex)).isNotNull());
    }

    @Test void partialReviewEvidenceCreditsAndReversal() throws Exception {
        String path=startBilling();
        authenticate();
        String conversions=platform+"/acquisition/overview";
        int initial=read(conversions,operator).at("/metrics/registration/trial_to_paid").asInt();
        var invoice=send(path+"/changes",owner,choice("PROFESSIONAL","MONTHLY"));
        var iid=invoice.get("id").asText();
        byte[] bytes=call(get(path+"/invoices/"+iid+"/pdf"),owner,null,200).getResponse().getContentAsByteArray();
        var proof=new org.springframework.mock.web.MockMultipartFile("proof","receipt.pdf","application/pdf",bytes);
        var manual=call(multipart(path+"/manual-payments").file(proof).param("invoice",iid).param("method","Cash")
            .param("reference","partial-1").param("date",LocalDate.now(ZoneOffset.UTC).toString()).param("currency","USD")
            .param("amount","20.00"),owner,null,200);
        var pid=json.readTree(manual.getResponse().getContentAsString()).get("id").asText();
        String evidence="/payments/"+pid+"/evidence";
        call(get(path+evidence),operator,null,404);
        assertThat(call(get(ops+"/"+wid+evidence),operator,null,200).getResponse().getContentAsByteArray()).isEqualTo(bytes);
        send(ops+"/"+wid+"/payments/"+pid,operator,Map.of("action","APPROVED","reason","Verified cash"));
        assertThat(read(path+"/invoices/"+iid,owner).get("status").asText()).isEqualTo("PARTIALLY_PAID");
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("TRIALING");
        assertThat(read(conversions,operator).at("/metrics/registration/trial_to_paid").asInt()).isEqualTo(initial);
        String adjustment=ops+"/"+wid+"/adjustments";
        var credit=Map.of("key",UUID.randomUUID(),"invoice",iid,"kind","CREDIT","amount","29.00","reason","Welcome discount");
        call(post(adjustment),operator,credit,200);
        call(post(adjustment),operator,credit,200);
        assertThat(read(path+"/invoices/"+iid,owner).get("status").asText()).isEqualTo("PAID");
        for(int n=0;n<2;n++)assertThat(read(conversions,operator).at("/metrics/registration/trial_to_paid").asInt()).isEqualTo(initial+1);
        call(post(adjustment),operator,Map.of("key",UUID.randomUUID(),"invoice",iid,"kind","REVERSAL","amount","5.00",
            "payment",pid,"reason","Correct duplicate receipt"),200);
        assertThat(read(path+"/payments",owner).get(0).get("refunded").asInt()).isEqualTo(5);
    }

    @Test void scheduledPaidMigrationRequiresSettlementAndPreservesHold() throws Exception {
        String path=startBilling();
        authenticate();
        var request=Map.of("action","SCHEDULE","selection",choice("STARTER","MONTHLY"),"reason","End of evaluation");
        send(ops+"/"+wid+"/subscription",operator,request);
        passTrialBoundary();
        assertThat(entitlements.effective(wid,null).get("USERS").asInt()).isEqualTo(2);
        assertThat(entitlements.effective(wid,null).get("CSV_EXPORT").asInt()).isZero();
        tick();
        assertThat(store.contract(wid,false).path("code").asText()).isEqualTo("FREE");
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isFalse();
        var i=read(path+"/invoices",owner).get(0);
        call(post(ops+"/"+wid+"/subscription"),operator,Map.of("action","SUSPEND","reason","Review"),200);
        var p=send(path+"/checkout",owner,Map.of("invoice",i.get("id"),"reference","migration"));
        send(path+"/sandbox/"+p.get("id").asText(),owner,Map.of("key",UUID.randomUUID(),"outcome","APPROVED"));
        call(get(base+"/services"),owner,null,402);
        send(ops+"/"+wid+"/subscription",operator,Map.of("action","RESTORE","reason","Review complete"));
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isTrue();
        call(get(base+"/services"),owner,null,200);
    }

    @Test void configurationRoundingAndTrialPolicy() throws Exception {
        authenticate();
        var settings=read(ops+"/catalog",operator).get("settings");
        var config=(com.fasterxml.jackson.databind.node.ObjectNode)settings.get("config").deepCopy();
        config.put("trialDays",3).put("tax",new java.math.BigDecimal("7.50")).put("fallback",false);
        var update=Map.of("config",config,"revision",settings.get("revision"),"reason","Test billing settings");
        call(put(ops+"/settings"),operator,update,200);
        try {
            call(put(ops+"/settings"),operator,update,409);
            verify(register()); launch();
            var s=store.contract(wid,false);
            assertThat(Duration.between(BillingStore.time(s,"trial_start"),BillingStore.time(s,"trial_end")).toDays()).isEqualTo(3);
            expire();
            assertThat(store.contract(wid,false).path("status").asText()).isEqualTo("EXPIRED");
            var quote=send(base+"/billing/changes/preview",owner,choice("STARTER","MONTHLY"));
            assertThat(quote.path("tax").decimalValue()).isEqualByComparingTo("1.43");
        } finally {
            call(put(ops+"/settings"),operator,Map.of("config",settings.get("config"),
                "revision",settings.get("revision").asLong()+1,"reason","Restore defaults"),200);
        }
    }

    @Test void manualApprovalAndOverride() throws Exception {
        var path=startBilling();
        authenticate();
        var invoice=send(path+"/changes",owner,choice("PROFESSIONAL","MONTHLY"));
        var iid=invoice.get("id").asText();
        for(String currency:List.of("ZAR","USD")) {
            call(multipart(path+"/manual-payments").file("proof",new byte[0]).param("invoice",iid).param("method","Cash")
              .param("reference","cash-1").param("date",LocalDate.now(ZoneOffset.UTC).toString()).param("currency",currency)
              .param("amount","49"),owner,null,currency.equals("USD")?200:400);
        }
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("TRIALING");
        var pid=read(path+"/payments",owner).get(0).get("id").asText();
        var review=ops+"/"+wid+"/payments/"+pid;
        var approve=Map.of("action","APPROVED","reason","Matched bank statement");
        call(post(review),owner,approve,403);
        change("SUSPEND",1,200);
        send(review,operator,approve); send(review,operator,approve);
        call(get(path),owner,null,403);
        change("REACTIVATE",2,200);
        assertThat(read(path+"/invoices/"+iid,owner).get("balance").asInt()).isZero();
        assertThat(store.contract(wid,false).get("status").asText()).isEqualTo("ACTIVE");
        call(post(ops+"/"+wid+"/overrides"),operator,Map.of("key","CSV_EXPORT","value",0,"reason","Test"),200);
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isFalse();
        db.update("update entitlement_override set starts=now()-interval '2 days',ends=now()-interval '1 day' where workspace_id=?",wid);
        assertThat(entitlements.enabled(wid,"CSV_EXPORT")).isTrue();
        assertThatThrownBy(()->db.update("update invoice set description='altered' where id=?::uuid",iid)).hasMessageContaining("immutable");
    }

    @Test void concurrentLeadLimitAndBlockedReplay() throws Exception {
        String path=startBilling();
        expire();
        var service=UUID.fromString(read(base+"/services",owner).get(0).get("id").asText());
        db.update("insert into usage_counter values(?,date_trunc('month',now() at time zone 'UTC')::date,99)",wid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Boolean> create=()->{
                try {
                    var in=new LeadService.Create(null,new LeadService.ContactInput("First",null,UUID.randomUUID()+"@example.test",null),service,"Test",null,null,null);
                    leads.create(owner.getValue(),wid,in,UUID.randomUUID().toString());
                    return true;
                } catch(Exception ex) { assertThat(EntitlementService.restriction(ex)).isNotNull(); return false; }
            };
            var a=pool.submit(create); var c=pool.submit(create);
            assertThat(List.of(a.get(),c.get())).containsExactlyInAnyOrder(true,false);
        }
        call(post(base+"/leads"),owner,Map.of("contact",Map.of("displayName","Pat","email","pat@example.test"),
            "title","Private enquiry","serviceId",service),402);
        UUID connection=UUID.randomUUID(),receipt=UUID.randomUUID(),item=UUID.randomUUID();
        db.update("""
            insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,display_name,secret_ciphertext)
            values(?,?,'FIXTURE','test','FIXTURE',?,'Demo','fixture')
            """,connection,wid,item.toString());
        db.update("insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256) values(?,'FIXTURE','test','{}',?)",receipt,"a".repeat(64));
        db.update("""
            insert into webhook_item(id,receipt_id,connection_id,workspace_id,provider,external_asset_id,deduplication_key,item_payload)
            values(?,?,?,?,'FIXTURE',?,?,'{"participantId":"+27820000007","messageId":"recovered","body":"Hello"}')
            """,item,receipt,connection,wid,item.toString(),item.toString());
        assertThat(integrations.processOne(item)).isFalse();
        tick(); tick();
        assertThat(read(path,owner).get("blocked").size()).isOne();
        assertThat(db.queryForObject("select count(*) from notification where workspace_id=? and billing_key like 'usage:%:LEADS:%'",Integer.class,wid)).isEqualTo(3);
        db.update("update usage_counter set month=month-interval '1 month' where workspace_id=?",wid);
        tick();
        assertThat(integrations.processOne(item)).isTrue();
        assertThat(integrations.processOne(item)).isFalse();
        assertThat(entitlements.usage(wid).get("LEADS").asLong()).isOne();
    }

    @Test void launchCaptureSuspendRestoreAndSwitch() throws Exception {
        verify(register()); launch();
        var service=read(base+"/services",owner).get(0).get("id");
        call(post(base+"/leads"),owner,Map.of("contact",Map.of("displayName","Pat","email","pat@example.test"),
            "title","Private enquiry","serviceId",service),201);
        call(get(platform+"/overview"),owner,null,403);
        authenticate();
        for(String page:List.of("overview","businesses","registrations","users","channels","audit","settings","businesses/"+wid))
            assertThat(read(platform+"/"+page,operator).toString()).doesNotContain("Private enquiry","password_hash","pat@example.test");
        assertThat(read(platform+"/overview?country=South%20Africa".replace("%20"," "),operator).path("summary").path("active").asInt()).isPositive();
        UUID id=UUID.randomUUID();
        call(post(reg),owner,Map.of("requestId",id,"profile",profile),200);
        call(post(reg+"/admin"),owner,admin(id,true),200);
        call(post(reg+"/admin"),owner,admin(id,true),200);
        UUID second=db.queryForObject("select workspace_id from registration where request_key=?",UUID.class,id);
        String other="/api/workspaces/"+second+"/onboarding";
        call(get(other),operator,null,404);
        change("SUSPEND",1,200);
        change("SUSPEND",1,409);
        call(get(base+"/services"),owner,null,423);
        call(post(onboarding+"/launch"),owner,null,400);
        assertThat(work.process(wid,Instant.now())).isZero();
        iam.switchWorkspace(owner.getValue(),second);
        assertThat(read(other,owner).path("step").asInt()).isEqualTo(4);
        change("REACTIVATE",2,200);
        call(get(base+"/services"),owner,null,200);
        assertThat(db.queryForObject("select count(*) from lead where workspace_id=?",Integer.class,wid)).isOne();
        assertThat(db.queryForObject("select count(*) from lead where workspace_id=?",Integer.class,second)).isZero();
    }

    @Test void invitesBeforeLaunchAndApprovalGate() throws Exception {
        verify(register());
        var team=read(onboarding,owner).get("teams").get(0).get("id");
        call(post(onboarding+"/invitations"),owner,Map.of("members",List.of(
            Map.of("name","Manager","email","manager@example.test","role","SALES_MANAGER","team",team),
            Map.of("name","Rep","email","new-rep@example.test","role","SALES_REPRESENTATIVE","team",team))),200);
        for(String name:List.of("Manager","Rep")) {
            assertThat(tx.execute(status->mail.deliver()).booleanValue()).isTrue();
            String token=delivered.getLast().split("#")[1].substring(0,43);
            var join=Map.of("name",name,"password",password,"token",token);
            var session=call(post(reg+"/join"),null,join,200).getResponse().getCookie(IamService.COOKIE);
            call(post(reg+"/join"),null,join,410);
            call(get(base+"/services"),session,null,423);
            call(get(onboarding),session,null,404);
        }
        db.update("update platform_policy set manual=true");
        launch();
        call(get(base+"/services"),owner,null,423);
        authenticate();
        change("APPROVE",1,200);
        call(get(base+"/services"),owner,null,200);
    }

    @Test void preLaunchIntakeRemainsPendingAndIsProcessedOnce() throws Exception {
        verify(register());
        UUID connection=UUID.randomUUID(),receipt=UUID.randomUUID(),item=UUID.randomUUID();
        db.update("""
            insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,display_name,secret_ciphertext)
            values(?,?,'FIXTURE','test','FIXTURE',?,'Demo','fixture')
            """,connection,wid,item.toString());
        db.update("insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256) values(?,'FIXTURE','test','{}',?)",receipt,"a".repeat(64));
        db.update("""
            insert into webhook_item(id,receipt_id,connection_id,workspace_id,provider,external_asset_id,deduplication_key,item_payload)
            values(?,?,?,?,'FIXTURE',?,?,'{"participantId":"+27820000007","messageId":"deferred","body":"Hello","occurredAt":"2026-12-01T00:00:00Z"}')
            """,item,receipt,connection,wid,item.toString(),item.toString());
        assertThat(integrations.processOne(item)).isFalse();
        assertThat(db.queryForObject("select attempt_count from webhook_item where id=?",Integer.class,item)).isZero();
        launch();
        assertThat(integrations.processOne(item)).isTrue();
        assertThat(integrations.processOne(item)).isFalse();
    }

    @Test void emailCorrectionAndGlobalAccountControls() throws Exception {
        UUID id=UUID.randomUUID();
        call(post(reg),null,Map.of("requestId",id,"profile",profile),200);
        call(post(reg+"/admin"),null,admin(id,false),200);
        String old=link();
        call(post(reg+"/correct"),null,Map.of("requestId",id,"password",password,"email","new-"+email),200);
        call(post(reg+"/verify"),null,Map.of("token",old,"password",password),410);
        owner=call(post(reg+"/verify"),null,Map.of("token",link(),"password",password),200).getResponse().getCookie(IamService.COOKIE);
        String uid=read("/api/auth/me",owner).path("user").path("id").asText();
        authenticate();
        var suspend=Map.of("action","SUSPEND","reason","test","version",0);
        call(post(platform+"/users/"+read("/api/auth/me",operator).path("user").path("id").asText()),operator,suspend,409);
        call(post(platform+"/users/"+uid),operator,suspend,200);
        call(get("/api/auth/me"),owner,null,401);
        call(post(platform+"/users/"+uid),operator,Map.of("action","REACTIVATE","reason","test","version",1),200);
        call(get("/api/auth/me"),owner,null,401);
        assertThat(iam.login("new-"+email,password)).isNotNull();
        db.update("update user_session set platform_mfa_at=now()-interval '10 minutes' where token_hash=?",iam.hash(operator.getValue()));
        call(post(platform+"/users/"+uid),operator,suspend,403);
    }
    @Test void localDemoDoesNotPromoteRealAccounts() {
        var demo=new PlatformDemo(db,cipher,encoder);
        demo.password=password;demo.secret=secret;
        demo.run(null);demo.run(null);
        assertThat(db.queryForObject("select count(*) from workspace where slug like 'demo-%'",Integer.class)).isEqualTo(4);
        assertThat(db.queryForObject("select count(*) from workspace_membership m join app_user u on u.id=m.user_id where u.email='operator@example.test'",Integer.class)).isZero();
    }

    @Test void platformPolicyChangesAreVersionedAndAudited() throws Exception {
        authenticate();
        String endpoint=platform+"/settings";
        JsonNode original=read(endpoint,operator);
        var policy=Map.of("version",original.get("version").asLong(),"manual",true,"enabled",false,
            "rate",200,"verify_minutes",20,"invite_hours",24,"support","help@example.test");
        call(put(endpoint),operator,policy,200);
        call(put(endpoint),operator,policy,409);
        assertThat(read(reg,null).path("enabled").asBoolean()).isFalse();
        assertThat(read(platform+"/audit?q=POLICY_UPDATED",operator).get(0).path("action").asText()).isEqualTo("POLICY_UPDATED");
        call(put(endpoint),operator,Map.of("rate",0),400);
        call(post(reg).header("Origin","https://untrusted.example.test"),null,Map.of("requestId",UUID.randomUUID(),"profile",profile),403);
    }

    @Test void temporaryMailFailureAndCooldownDoNotCreateDuplicateJobs() throws Exception {
        UUID id=UUID.randomUUID();
        call(post(reg),null,Map.of("requestId",id,"profile",profile),200);
        call(post(reg+"/admin"),null,admin(id,false),200);
        call(post(reg+"/resend"),null,Map.of("email",email),200);
        doThrow(new org.springframework.mail.MailSendException("controlled test")).doNothing().when(smtp).send(any(MimeMessage.class));
        tx.executeWithoutResult(s->mail.deliver());
        assertThat(db.queryForObject("select attempts from notification where finished_at is null",Integer.class)).isOne();
        db.update("update notification set due_at=now() where finished_at is null");
        tx.executeWithoutResult(s->mail.deliver());
        assertThat(db.queryForObject("select count(*) from notification where finished_at is null",Integer.class)).isZero();
    }

    String lastCode() {
        var match=Pattern.compile("Verification code: ([0-9]{8})").matcher(delivered.getLast());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }

    @Test void registrationCodesExpireRotateAndRequireTheOriginalPassword() throws Exception {
        assertThat(read(reg,null).path("verificationCodes").asBoolean()).isTrue();
        register();
        String path=reg+"/verify-code",code=lastCode();
        var body=Map.of("email",email,"password",password,"code",code);
        call(post(path),null,Map.of("email","other-"+email,"password",password,"code",code),400);
        call(post(path),null,Map.of("email",email,"password","wrong password","code",code),400);
        db.update("update registration set valid_until=now()-interval '1 hour',requested_at=now()-interval '2 minutes' where email=?",email);
        call(post(path),null,body,400);
        call(post(reg+"/resend"),null,Map.of("email",email),200);
        String token=link();
        call(post(path),null,body,400);
        assertThat(db.queryForObject("select count(*) from app_user where email=?",Integer.class,email)).isZero();
        call(post(reg+"/verify"),null,Map.of("token",token,"password",password),200);
        call(post(path),null,Map.of("email",email,"password",password,"code",lastCode()),400);
    }

    @Test void attemptsAreLimitedPerAddressEvenAcrossClients() throws Exception {
        for(int i=1;i<=6;i++) {
            String ip="192.0.2."+i;
            call(post(reg+"/verify-code").with(r->{r.setRemoteAddr(ip);return r;}),null,
                Map.of("email",email,"password",password,"code","00001234"),i==6?429:400);
        }
    }

    @Test void expiryResendRollbackAndRecovery() throws Exception {
        String old=register();
        db.update("update registration set valid_until=now()-interval '1 hour',requested_at=now()-interval '2 minutes' where email=?",email);
        call(post(reg+"/verify"),null,Map.of("token",old,"password",password),410);
        call(post(reg+"/resend"),null,Map.of("email",email),200);
        String fresh=link();
        assertThat(fresh).isNotEqualTo(old);
        var input=Map.of("token",fresh,"password",password);
        db.execute("alter table workspace add constraint prevent_test_provision check (lifecycle<>'ONBOARDING') not valid");
        try { call(post(reg+"/verify"),null,input,503); }
        finally { db.execute("alter table workspace drop constraint prevent_test_provision"); }
        assertThat(db.queryForObject("select count(*) from app_user where email=?",Integer.class,email)).isZero();
        verify(fresh);
        db.update("update platform_policy set enabled=false");
        call(post(reg),null,Map.of("requestId",UUID.randomUUID(),"profile",profile),400);
    }
}
