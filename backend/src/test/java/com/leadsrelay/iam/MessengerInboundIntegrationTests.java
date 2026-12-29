package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={
    "app.bootstrap-secret=fixture-bootstrap", "app.meta-app-id=601", "app.meta-app-secret=fixture-secret",
    "app.meta-webhook-verify-token=fixture-verify", "app.meta-app-environment=primary",
    "app.webhook-worker-enabled=false", "app.webhook-max-attempts=2"
})
class MessengerInboundIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }

    @Autowired IamService iam;
    @Autowired IntegrationService inbox;
    @Autowired LeadService leads;
    @Autowired WorkService work;
    @Autowired MetaWebhookAuth auth;
    @Autowired FacebookWebhookService webhook;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired CredentialCipher cipher;
    @MockitoBean MessengerPageClient graph;
    @MockitoBean MessengerDownload download;

    record Admin(UUID wid,String token) {}
    private static final String PASSWORD="local-test-passphrase";
    record Rep(UUID membership,String token) {}
    private UUID wid,connection;
    private String session,page;
    private final long now=System.currentTimeMillis()-60000;

    @BeforeEach void setup() {
        var admin=workspace();
        wid=admin.wid;
        session=admin.token;
        page=Long.toString(ThreadLocalRandom.current().nextLong(20000,Long.MAX_VALUE));
        connection=connect(wid,page);
    }

    @Autowired RoutingCatalog routing;

    @Test void pausedIntakeRetainsSignedEventsAndReopeningPreservesOwnership() throws Exception {
        var owner=rep();
        routing.save(session,wid,new RoutingRules.Rule(null,0,"New enquiries",null,1,true,false,RoutingRules.Mode.ALL,
            List.of(new RoutingRules.Condition("channel",RoutingRules.Operator.EQUALS,List.of("FACEBOOK_MESSENGER"))),
            RoutingRules.Strategy.DIRECT,null,owner.membership,List.of(),null,null,null,null,null));
        db.update("update workspace set automatic_routing=true,enabled_channels='{}' where id=?",wid);
        var initial=event("9123","new-enquiry","Initial");
        receive(initial);
        var item=id("webhook_item");
        assertThat(inbox.processOne(item)).isFalse();
        assertThat(count("lead")).isZero();
        db.update("update workspace set enabled_channels=array['FACEBOOK_MESSENGER'],reopen_policy='REOPEN' where id=?",wid);
        assertThat(inbox.processOne(item)).isTrue();
        UUID lead=id("lead");
        long version=(long)leads.detail(owner.token,wid,lead).get("version");
        leads.loseAuthorized(session,wid,lead,"No response",version);
        db.update("update workspace_membership set routing_paused=true where id=?",owner.membership);
        receive(initial);
        receive(event("9123","return-enquiry","Returning"));
        inbox.processDue();
        assertThat(leads.detail(owner.token,wid,lead)).containsEntry("status","NEW");
        assertThat(count("lead")).isOne();
        assertThat(count("routing_decision")).isOne();
        assertThat(count("lead_assignment")).isOne();
        assertThat(count("conversation_message")).isEqualTo(2);
    }

    @Test void meta03TwoWorkspacesSamePsidAndMidBatchedSignedInboxUnreadSearchAndIsolation() throws Exception {
        Admin other=workspace();
        String otherPage=page+"2";
        connect(other.wid,otherPage);
        String batch=new ClassPathResource("meta/messenger-batch.json").getContentAsString(StandardCharsets.UTF_8)
            .replace("10001",page).replace("10002",otherPage);
        assertThat(auth.verify("subscribe","valid","fixture-verify")).isEqualTo("valid");
        assertThatThrownBy(()->auth.verify("subscribe","invalid","other")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->webhook.receive(sign(batch),bytes(batch+" "))).isInstanceOf(ApiException.class);
        assertThat(receive(batch).accepted()).isEqualTo(3);
        assertThat(receive(batch).deduplicated()).isEqualTo(3);
        assertThat(count("contact")).isZero();
        assertThat(inbox.processDue()).isEqualTo(3);
        assertThat(count("lead")).isOne();
        assertThat(count("contact")).isOne();
        assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(db.queryForMap("select intake_channel,marketing_channel,campaign,first_touch->>'ad_id' ad from lead where workspace_id=?",wid))
            .containsEntry("intake_channel","FACEBOOK_MESSENGER").containsEntry("marketing_channel","Facebook Ads")
            .containsEntry("ad","67001").containsEntry("campaign",null);
        UUID thread=id("conversation");
        assertThat(inbox.thread(session,wid,thread,0,20).toString()).contains("Saturday","Open day","viewing").doesNotContain("solar");
        var first=inbox.inbox(session,wid,"TEAM",0,10,null,"FACEBOOK_MESSENGER",connection,"viewing");
        assertThat(first).containsEntry("total",1L);
        assertThat(inbox.inbox(session,wid,"TEAM",0,10,null,null,null,"solar")).containsEntry("total",0L);
        assertThat(inbox.inbox(other.token,other.wid,"TEAM",0,10).toString()).contains("solar").doesNotContain("Saturday");
        assertThatThrownBy(()->inbox.thread(other.token,other.wid,thread,0,10)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->inbox.thread(session,other.wid,thread,0,10)).isInstanceOf(ApiException.class);
        assertThat(inbox.unread(session,wid)).containsEntry("unreadCount",2L);
        inbox.read(session,wid,thread);
        assertThat(inbox.unread(session,wid)).containsEntry("unreadCount",0L);
        assertThat(inbox.unread(other.token,other.wid)).containsEntry("unreadCount",1L);
    }

    @Test void mixedLeadgenAndMessengerBatchRejectsMismatchedUnknownDisconnectedAndMalformedItems() throws Exception {
        db.update("""
            insert into integration_connection(workspace_id,provider,app_environment,environment,external_asset_id,
                display_name,secret_ciphertext,verified_at)
            values(?,'FACEBOOK_LEAD_ADS','primary','SANDBOX',?,'Forms','encrypted',current_timestamp)
            """,wid,page);
        String valid=event("1","mixed","mixed");
        var mixed=valid.replace("\"messaging\":","\"changes\":[{\"field\":\"leadgen\",\"value\":{\"leadgen_id\":\"form-result\"}}],\"messaging\":");
        var receipt=receive(mixed);
        assertThat(receipt.accepted()).isEqualTo(2);
        assertThat(count("facebook_lead_submission")).isOne();
        assertThat(inbox.processOne(id("webhook_item"," and provider='FACEBOOK_MESSENGER'"))).isTrue();
        assertThat(count("lead")).isOne();
        db.update("update webhook_item set state='QUARANTINED' where workspace_id=? and provider='FACEBOOK_LEAD_ADS'",wid);
        List<String> invalid=List.of(valid.replace(page,page+"999"),valid.replace("\"recipient\":{\"id\":\""+page,"\"recipient\":{\"id\":\"6"),
            valid.replace("\"timestamp\"","\"missing\""));
        for (String body:invalid) quarantined(receive(body));
        db.update("update integration_connection set enabled=false where id=?",connection);
        quarantined(receive(event("2","blocked","private")));
        assertThat(count("conversation_message")).isOne();
    }

    @Test void concurrentDuplicateEventsReplayAndLaterReferralsDoNotOverwriteFirstTouch() throws Exception {
        String first=event("31","first","Initial");
        String later=event("31","next","Later").replace(""+now,""+(now+5000))
            .replace("\"message\":","\"referral\":{\"ref\":\"return\",\"source\":\"SHORTLINK\"},\"message\":");
        try (var pool=Executors.newFixedThreadPool(3)) {
            var received=pool.invokeAll(List.<Callable<Integer>>of(()->receive(first).accepted(),()->receive(first).accepted(),()->receive(later).accepted()));
            assertThat(received.get(0).get()+received.get(1).get()+received.get(2).get()).isEqualTo(2);
            var ids=db.queryForList("select id from webhook_item where workspace_id=?",UUID.class,wid);
            for (var result:pool.invokeAll(ids.stream().map(item->(Callable<Boolean>)()->inbox.processOne(item)).toList()))
                assertThat(result.get()).isTrue();
            db.update("update webhook_item set state='PENDING' where id=?",ids.getFirst());
            assertThat(inbox.processOne(ids.getFirst())).isTrue();
        }
        assertThat(count("lead")).isOne();
        assertThat(count("conversation")).isOne();
        assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(db.queryForObject("select first_touch->>'ref' from lead where workspace_id=?",String.class,wid)).isNull();
        assertThat(db.queryForObject("select latest_customer_at from conversation where workspace_id=?",OffsetDateTime.class,wid)
            .toInstant()).isEqualTo(Instant.ofEpochMilli(now+5000));
        assertThat(db.queryForObject("select count(*) from lead_activity where workspace_id=? and event_type='CUSTOMER_MESSAGE_RECEIVED'",Integer.class,wid)).isEqualTo(2);
    }

    @Test void profileFailureAndIdenticalDisplayNamesNeverMergeCustomersOrTreatPsidAsAPhone() throws Exception {
        for (String sender:List.of("311","312","313")) receive(event(sender,"mid"+sender,"hello"));
        assertThat(inbox.processDue()).isEqualTo(3);
        var profile=json.readTree("{\"first_name\":\"Taylor\",\"last_name\":\"Doe\"}");
        when(graph.get(anyString(),anyString())).thenReturn(profile);
        when(graph.get(startsWith("313?"),anyString())).thenThrow(new IllegalStateException("No profile available"));
        // Profile work is global and limited to five rows per poll, including other test workspaces.
        for (int poll=0;poll<10 && db.queryForObject("""
                select count(*) from contact_channel_identity where workspace_id=? and profile_state='PENDING'
                """,Integer.class,wid)>0;poll++) inbox.processDueMedia();
        assertThat(count("contact")).isEqualTo(3);
        assertThat(count("lead")).isEqualTo(3);
        assertThat(db.queryForList("select display_name from contact where workspace_id=? and phone is null and email is null",String.class,wid))
            .hasSize(3).filteredOn(name->name.equals("Taylor Doe")).hasSize(2);
        assertThat(db.queryForObject("select profile_state from contact_channel_identity where workspace_id=? and external_participant_id='313'",String.class,wid)).isEqualTo("UNAVAILABLE");
    }

    @Test void closedOpportunityReviewNewLeadThenExplicitIdentityLinkKeepsHistory() throws Exception {
        receive(event("88","a","First"));
        inbox.processDue();
        UUID initial=id("lead"),thread=id("conversation");
        leads.loseAuthorized(session,wid,initial,"No timing agreed",0);
        receive(event("88","b","Second"));
        inbox.processDue();
        var review=inbox.reviews(session,wid).getFirst();
        assertThat(review).containsEntry("reviewType","CLOSED_OPPORTUNITY").containsEntry("channel","FACEBOOK_MESSENGER");
        UUID fresh=(UUID)inbox.resolveReview(session,wid,(UUID)review.get("id"),"CREATE_NEW",null,null,null,
            "New opportunity","Different service",0).get("selectedLeadId");
        assertThat(leads.detail(session,wid,fresh)).containsEntry("intakeChannel","FACEBOOK_MESSENGER");
        assertThat(leads.detail(session,wid,initial)).containsEntry("status","LOST");
        assertThat(db.queryForObject("select lead_id from conversation_message where workspace_id=? and provider_message_id='a'",UUID.class,wid)).isEqualTo(initial);
        receive(event("99","c","Another customer"));
        inbox.processDue();
        UUID target=id("lead"," and id<>'"+initial+"' and id<>'"+fresh+"'");
        inbox.link(session,wid,thread,target,"Verified customer reference",fresh,false);
        receive(event("88","d","Confirmed"));
        inbox.processDue();
        assertThat(db.queryForObject("select count(distinct contact_id) from contact_channel_identity where workspace_id=?",Integer.class,wid)).isOne();
        assertThat(count("contact_channel_identity")).isEqualTo(2);
        assertThat(db.queryForObject("select lead_id from conversation_message where workspace_id=? and provider_message_id='d'",UUID.class,wid)).isEqualTo(target);
        assertThat(db.queryForObject("select count(*) from audit_event where workspace_id=? and action='MESSENGER_IDENTITY_LINKED'",Integer.class,wid)).isOne();
    }

    @Test void ambiguousOpportunitiesRequireAReviewedChoice() throws Exception {
        receive(event("21","a","Which service?"));
        inbox.processDue();
        UUID first=id("lead");
        db.update("""
            insert into lead(workspace_id,contact_id,service_id,title,intake_source)
            select workspace_id,contact_id,service_id,'Other option','MANUAL' from lead where id=?
            """,first);
        db.update("update conversation set lead_id=null,link_state='UNLINKED' where workspace_id=?",wid);
        receive(event("21","b","Need a decision"));
        inbox.processDue();
        var review=inbox.reviews(session,wid).getFirst();
        assertThat(review).containsEntry("reviewType","OPPORTUNITY_AMBIGUITY");
        inbox.resolveReview(session,wid,(UUID)review.get("id"),"LINK_EXISTING",first,null,null,null,"Confirmed",0);
        assertThat(inbox.thread(session,wid,id("conversation"),0,20)).containsEntry("leadId",first);
    }

    @Test void failedProcessingQuarantinesThenAnAuthorisedReplayRestoresCapture() throws Exception {
        receive(event("77","paused","Store this"));
        UUID item=id("webhook_item");
        db.update("update integration_connection set enabled=false where id=?",connection);
        assertThat(inbox.processOne(item)).isFalse();
        assertThat(inbox.failures(session,wid).getFirst()).containsEntry("connectionId",connection).containsEntry("state","QUARANTINED");
        assertThatThrownBy(()->inbox.replay(session,wid,item,"Still disconnected")).isInstanceOf(ApiException.class);
        db.update("update integration_connection set enabled=true where id=?",connection);
        inbox.replay(session,wid,item,"Restored grant");
        assertThat(inbox.processOne(item)).isTrue();
        assertThat(count("webhook_replay_audit")).isOne();
        assertThat(count("lead")).isOne();
    }

    @Test void multiplePrivateAttachmentsRetrySafelyAndFollowLeadHandover() throws Exception {
        String body=event("21","parts","Photos").replace("\"text\":\"Photos\"","""
            "attachments":[{"type":"image","title":"../../unsafe.jpg","payload":{"url":"https://s.fbcdn.net/image?private=1"}},
              {"type":"file","payload":{"url":"http://127.0.0.1/internal"}}]
            """);
        receive(body);
        assertThat(inbox.processDue()).isOne();
        assertThat(count("private_attachment")).isEqualTo(2);
        UUID thread=id("conversation"),lead=id("lead");
        var view=inbox.thread(session,wid,thread,0,20);
        assertThat(view.toString()).doesNotContain("private=1","127.0.0.1","../");
        assertThat(view).containsEntry("total",1L);
        when(download.download(anyString(),eq("IMAGE"))).thenThrow(new MetaGraphClient.GraphFailure("Temporary",true))
            .thenReturn(new MetaGraphClient.Media(new byte[]{1,2,3},"image/jpeg",3,"checksum"));
        assertThat(inbox.processDueMedia()).isZero();
        db.update("update private_attachment set next_attempt_at=current_timestamp where workspace_id=?",wid);
        assertThat(inbox.processDueMedia()).isOne();
        UUID attachment=id("private_attachment"," and state='AVAILABLE'");
        Admin other=workspace();
        assertThatThrownBy(()->inbox.attachment(other.token,other.wid,attachment)).isInstanceOf(ApiException.class);
        var first=rep();
        var second=rep();
        leads.assignOwner(session,wid,lead,first.membership,0);
        work.addNote(first.token,wid,lead,"Existing context");
        assertThat(inbox.attachment(first.token,wid,attachment).getBody()).containsExactly(1,2,3);
        leads.transfer(session,wid,lead,second.membership,"New owner",false,1);
        assertThatThrownBy(()->inbox.attachment(first.token,wid,attachment)).isInstanceOf(ApiException.class);
        assertThat(inbox.attachment(second.token,wid,attachment).getBody()).containsExactly(1,2,3);
        assertThat(work.notes(second.token,wid,lead).toString()).contains("Existing context");
        assertThat(inbox.thread(second.token,wid,thread,0,20).toString()).contains("AVAILABLE","UNAVAILABLE");
    }

    @Test void postbackReferralOptoutAndUnsupportedContentRespectTheInteractionClock() throws Exception {
        String base=event("46","mid","hello");
        String textMessage=json.readTree(base).at("/entry/0/messaging/0/message").toString();
        String postback=base.replace("\"message\":"+textMessage,"""
            "postback":{"mid":"post.1","title":"Get started","payload":"START",
                "referral":{"source":"ADS","type":"OPEN_THREAD","ad_id":"654","campaign_name":"Spring"}}
            """);
        assertThat(receive(postback).accepted()).isOne();
        assertThat(receive(postback.replace(""+now,""+(now+1))).deduplicated()).isOne();
        assertThat(inbox.processDue()).isOne();
        String optout=base.replace("\"message\":"+textMessage,"\"optout\":{}").replace(""+now,""+(now+500));
        receive(optout);
        inbox.processDue();
        var thread=id("conversation");
        assertThat(inbox.replyEligibility(session,wid,thread,false)).containsEntry("optedOut",true);
        assertThat(db.queryForObject("select latest_customer_at from conversation where workspace_id=?",OffsetDateTime.class,wid)
            .toInstant()).isEqualTo(Instant.ofEpochMilli(now));
        receive(base.replace(textMessage,"{\"mid\":\"other\",\"is_unsupported\":true}"));
        inbox.processDue();
        assertThat(inbox.thread(session,wid,thread,0,25).toString()).contains("Spring","Get started","cannot be displayed");
        assertThat(count("lead")).isOne();
    }

    @Test void samePsidOnTwoPagesOfOneWorkspaceKeepsSeparateThreadsAndMediaAccess() throws Exception {
        String second=page+"3";
        UUID other=connect(wid,second);
        String body=event("55","m.1","Hi");
        receive(body);
        receive(body.replace(page,second));
        assertThat(inbox.processDue()).isEqualTo(2);
        assertThat(count("lead")).isEqualTo(2);
        assertThat(count("contact")).isEqualTo(2);
        assertThat(count("conversation")).isEqualTo(2);
        assertThat(inbox.inbox(session,wid,"TEAM",0,20,null,"FACEBOOK_MESSENGER",other,null)).containsEntry("total",1L);
    }

    @Test void safeMimeAndHostValidationRejectsRedirectTargetsAndImpersonators() {
        assertThat(MessengerDownload.allowed("https://cdn.fbsbx.com/sample")).isTrue();
        for (String url:List.of("file:///private","http://cdn.fbcdn.net/item","https://cdn.fbcdn.net@localhost/a",
            "https://cdn.fbcdn.net.example.net/sample","https://cdn.fbcdn.net:8443/asset","https://[::1]/file"))
            assertThat(MessengerDownload.allowed(url)).isFalse();
        assertThat(MessengerMedia.validate(bytes("%PDF-1.5"),"application/pdf")).isTrue();
        assertThat(MessengerMedia.validate(bytes("<html>"),"image/jpeg")).isFalse();
    }

    private Admin workspace() {
        String id=UUID.randomUUID().toString().substring(0,8),email=id+"@fixture.invalid";
        var created=iam.bootstrap("fixture-bootstrap","Workspace "+id,"ws-"+id,email,"Administrator",PASSWORD);
        UUID workspace=(UUID)created.get("workspaceId");
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",workspace);
        return new Admin(workspace,iam.login(email,PASSWORD).value());
    }

    private Rep rep() {
        String id=UUID.randomUUID().toString().substring(0,8),email=id+"@fixture.invalid";
        iam.bootstrap("fixture-bootstrap","Member "+id,"ws-"+id,email,"Representative",PASSWORD);
        String token=iam.login(email,PASSWORD).value();
        var invite=iam.invite(session,wid,email,"SALES_REPRESENTATIVE",Set.of(),List.of());
        return new Rep((UUID)iam.accept(token,(String)invite.get("token")).get("membershipId"),token);
    }

    private UUID connect(UUID workspace,String asset) {
        return db.queryForObject("""
            insert into integration_connection(workspace_id,provider,app_environment,environment,external_asset_id,
                display_name,webhook_subscribed,test_ready,verified_at,secret_ciphertext,meta_app_id,required_permissions)
            values(?,'FACEBOOK_MESSENGER','primary','SANDBOX',?,'Example Page',true,true,current_timestamp,?,'601',
                array['pages_messaging','pages_manage_metadata','pages_show_list']) returning id
            """,UUID.class,workspace,asset,cipher.encrypt("fixture-page-token"));
    }

    private String event(String sender,String mid,String text) {
        return """
            {"object":"page","entry":[{"id":"%s","messaging":[{"sender":{"id":"%s"},"recipient":{"id":"%s"},"timestamp":%d,
             "message":{"mid":"%s","text":"%s"}}]}]}
            """.formatted(page,sender,page,now,mid,text);
    }

    private void quarantined(FacebookWebhookService.Receipt receipt) {
        assertThat(db.queryForMap("select workspace_id,state::text state,item_payload::text payload from webhook_item where receipt_id=?",receipt.receiptId()))
            .containsEntry("workspace_id",null).containsEntry("state","QUARANTINED")
            .satisfies(r->assertThat(r.get("payload").toString()).doesNotContain("private","event"));
    }

    private UUID id(String table) { return id(table,""); }
    private UUID id(String table,String suffix) { return db.queryForObject("select id from "+table+" where workspace_id=?"+suffix,UUID.class,wid); }
    private int count(String table) { return db.queryForObject("select count(*) from "+table+" where workspace_id=?",Integer.class,wid); }
    private FacebookWebhookService.Receipt receive(String body) throws Exception { return webhook.receive(sign(body),bytes(body)); }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private String sign(String body) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(bytes("fixture-secret"),"HmacSHA256"));
        return "sha256="+HexFormat.of().formatHex(mac.doFinal(bytes(body)));
    }
}
