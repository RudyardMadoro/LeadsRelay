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

@Testcontainers @SpringBootTest @AutoConfigureMockMvc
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
