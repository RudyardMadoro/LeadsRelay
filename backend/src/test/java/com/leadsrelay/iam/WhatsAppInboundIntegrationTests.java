package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;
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
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={
    "app.meta-app-secret=test-meta-secret",
    "app.meta-webhook-verify-token=test-verify-token",
    "app.credential-encryption-key=test-credential-key",
    "app.webhook-worker-enabled=false"
})
class WhatsAppInboundIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r){r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);r.add("app.bootstrap-secret",()->"test-bootstrap");}
    @Autowired IamService iam;@Autowired IntegrationService integrations;@Autowired LeadService leads;@Autowired JdbcTemplate db;@Autowired CredentialCipher cipher;
    @MockitoBean MetaGraphClient meta;
    @Autowired RoutingCatalog routing;
    String token;UUID workspace;UUID connection;

    @BeforeEach void setup(){
        db.update("delete from webhook_item where provider='WHATSAPP_CLOUD'");
        db.update("update integration_connection set enabled=false where provider='WHATSAPP_CLOUD'");
        String suffix=UUID.randomUUID().toString().substring(0,8),password="correct horse battery staple";
        var boot=iam.bootstrap("test-bootstrap","WhatsApp "+suffix,"wa-"+suffix,"wa-admin-"+suffix+"@test.local","Admin",password);
        workspace=(UUID)boot.get("workspaceId");token=iam.login("wa-admin-"+suffix+"@test.local",password).value();
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",workspace);
        connection=seedConnection(workspace,"waba-test-100","phone-test-100","+27 87 000 0100");
    }

    @Test void clickToWhatsAppAndOrganicFollowUpRetainOneLeadAndFirstTouch()throws Exception{
        String first=fixture("whatsapp-ctwa-first.json"),second=fixture("whatsapp-organic-second.json");
        integrations.receiveWhatsApp(sign(first),bytes(first));integrations.receiveWhatsApp(sign(first),bytes(first));
        assertThat(integrations.processDue()).isOne();
        integrations.receiveWhatsApp(sign(second),bytes(second));assertThat(integrations.processDue()).isOne();
        assertThat(count("contact")).isOne();assertThat(count("conversation")).isOne();assertThat(count("lead")).isOne();assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(db.queryForObject("select intake_channel from lead where workspace_id=?",String.class,workspace)).isEqualTo("WHATSAPP");
        assertThat(db.queryForObject("select intake_asset_id from lead where workspace_id=?",String.class,workspace)).isEqualTo("phone-test-100");
        assertThat(db.queryForObject("select first_touch->>'ctwa_clid' from lead where workspace_id=?",String.class,workspace)).isEqualTo("fixture-click-100");
        assertThat(db.queryForObject("select count(*) from conversation_message where workspace_id=? and referral is not null",Integer.class,workspace)).isOne();
        UUID conversation=db.queryForObject("select id from conversation where workspace_id=?",UUID.class,workspace);
        Map<String,Object> thread=integrations.thread(token,workspace,conversation,0,20);
        assertThat(thread.get("receivingNumber")).isEqualTo("+27 87 000 0100");
        assertThat(thread.get("firstTouch").toString()).contains("fixture-click-100");
    }

    @Test void replayOfAnOldMessageCannotReopenALaterClosedLead() throws Exception {
        db.update("update workspace set reopen_policy='REOPEN' where id=?",workspace);
        var first=fixture("whatsapp-ctwa-first.json");
        integrations.receiveWhatsApp(sign(first),bytes(first));
        assertThat(integrations.processDue()).isOne();
        UUID id=db.queryForObject("select id from lead where workspace_id=?",UUID.class,workspace);
        leads.loseAuthorized(token,workspace,id,"Declined",0);
        db.update("update webhook_item set state='PENDING' where workspace_id=?",workspace);
        assertThat(integrations.processDue()).isOne();
        assertThat(leads.detail(token,workspace,id)).containsEntry("status","LOST");
        assertThat(count("routing_decision")).isOne();
        assertThat(count("conversation_message")).isOne();
    }

    @Test void verifiedNumberRoutesExactlyOnceEvenOnRepeatMessagesReplayAndAvailabilityChanges() throws Exception {
        Member rep=createRep("WhatsApp");
        db.update("update workspace set automatic_routing=true where id=?",workspace);
        routing.save(token,workspace,new Rule(null,0,"Business line",null,1,true,false,Mode.ALL,List.of(
            new Condition("source",Operator.EQUALS,List.of("META")),
            new Condition("channel",Operator.EQUALS,List.of("WHATSAPP")),
            new Condition("whatsapp",Operator.EQUALS,List.of("phone-test-100"))),
            Strategy.ROUND_ROBIN,null,null,List.of(rep.membership()),null,null,null,null,null));
        String first=fixture("whatsapp-ctwa-first.json"),second=fixture("whatsapp-organic-second.json");
        integrations.receiveWhatsApp(sign(first),bytes(first));
        integrations.receiveWhatsApp(sign(first),bytes(first));
        assertThat(integrations.processDue()).isOne();
        UUID item=db.queryForObject("select id from webhook_item where workspace_id=?",UUID.class,workspace);
        db.update("update workspace_membership set routing_paused=true where id=?",rep.membership());
        integrations.receiveWhatsApp(sign(second),bytes(second));
        assertThat(integrations.processDue()).isOne();
        db.update("update webhook_item set state='PENDING',completed_at=null where id=?",item);
        assertThat(integrations.processOne(item)).isTrue();
        assertThat(count("lead")).isOne();
        assertThat(count("routing_decision")).isOne();
        assertThat(count("lead_assignment")).isOne();
        assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(count("outbound_send")).isZero();
        assertThat(db.queryForObject("select membership_id from lead_assignment where workspace_id=?",UUID.class,workspace))
            .isEqualTo(rep.membership());
        assertThat(db.queryForObject("select turns from routing_rotation where workspace_id=?",Long.class,workspace)).isOne();
    }

    @Test void concurrentFirstMessagesDuplicateDeliveryAndReplayStayIdempotent()throws Exception{
        String one=fixture("whatsapp-organic-second.json").replace("27820000100","27820000400").replace("wamid.fixture.organic.2","wamid.fixture.race.1");
        String two=one.replace("wamid.fixture.race.1","wamid.fixture.race.2").replace("1796983260","1796983261");
        integrations.receiveWhatsApp(sign(one),bytes(one));integrations.receiveWhatsApp(sign(two),bytes(two));integrations.receiveWhatsApp(sign(one),bytes(one));
        List<UUID> items=db.query("select id from webhook_item where workspace_id=? and provider='WHATSAPP_CLOUD' and state='PENDING'",(r,n)->r.getObject(1,UUID.class),workspace);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)){List<Future<Boolean>> results=pool.invokeAll(items.stream().map(id->(Callable<Boolean>)()->integrations.processOne(id)).toList());for(Future<Boolean> result:results)assertThat(result.get()).isTrue();}
        assertThat(count("contact")).isOne();assertThat(count("conversation")).isOne();assertThat(count("lead")).isOne();assertThat(count("conversation_message")).isEqualTo(2);
        UUID replay=items.getFirst();db.update("update webhook_item set state='PENDING',completed_at=null where id=?",replay);assertThat(integrations.processOne(replay)).isTrue();
        assertThat(count("conversation_message")).isEqualTo(2);assertThat(db.queryForObject("select count(*) from lead_activity where workspace_id=? and event_type='CUSTOMER_MESSAGE_RECEIVED'",Integer.class,workspace)).isEqualTo(2);
    }

    @Test void mixedBatchKeepsValidTextUnsupportedPlaceholderAndNoStatusMessage()throws Exception{
        String body=fixture("whatsapp-mixed.json");integrations.receiveWhatsApp(sign(body),bytes(body));assertThat(integrations.processDue()).isEqualTo(3);
        assertThat(count("lead")).isOne();assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(db.queryForObject("select count(*) from conversation_message where workspace_id=? and content_type='TEXT' and body='Valid text'",Integer.class,workspace)).isOne();
        assertThat(db.queryForObject("select count(*) from conversation_message where workspace_id=? and content_type='LOCATION' and unavailable_attachment",Integer.class,workspace)).isOne();
        assertThat(db.queryForObject("select count(*) from webhook_item where workspace_id=? and item_payload->>'kind'='STATUS' and state='COMPLETED'",Integer.class,workspace)).isOne();
    }

    @Test void mediaFailureIsVisibleRetryMakesPrivateAttachmentAvailableAndHandoverRechecksAccess()throws Exception{
        String body=fixture("whatsapp-image.json");integrations.receiveWhatsApp(sign(body),bytes(body));integrations.processDue();
        when(meta.retrieveMedia(eq("media-fixture-image"),anyString(),eq("IMAGE"))).thenThrow(new MetaGraphClient.GraphFailure("Temporary fixture failure",true));
        assertThat(integrations.processDueMedia()).isZero();
        UUID attachment=db.queryForObject("select id from private_attachment where workspace_id=?",UUID.class,workspace);
        assertThat(db.queryForObject("select state from private_attachment where id=?",String.class,attachment)).isEqualTo("RETRY_SCHEDULED");
        assertThat(db.queryForObject("select unavailable_attachment from conversation_message where workspace_id=?",Boolean.class,workspace)).isTrue();
        db.update("update private_attachment set next_attempt_at=current_timestamp where id=?",attachment);reset(meta);
        when(meta.retrieveMedia(eq("media-fixture-image"),anyString(),eq("IMAGE"))).thenReturn(new MetaGraphClient.Media(new byte[]{1,2,3},"image/jpeg",3,"fixture-checksum"));
        assertThat(integrations.processDueMedia()).isOne();assertThat(count("conversation_message")).isOne();
        assertThat(integrations.attachment(token,workspace,attachment).getBody()).containsExactly(1,2,3);
        UUID lead=db.queryForObject("select id from lead where workspace_id=?",UUID.class,workspace);Member repA=createRep("a"),repB=createRep("b");
        Map<String,Object> assigned=leads.assignOwner(token,workspace,lead,repA.membership,0);long version=((Number)assigned.get("version")).longValue();
        leads.transfer(token,workspace,lead,repB.membership,"Fixture handover",false,version);
        assertThat(integrations.attachment(repB.token,workspace,attachment).getBody()).containsExactly(1,2,3);
        assertThatThrownBy(()->integrations.attachment(repA.token,workspace,attachment)).isInstanceOf(ApiException.class);
    }

    @Test void ambiguousOpportunitiesCreateOneReviewAndConcurrentResolutionLinksOnce()throws Exception{
        String first=fixture("whatsapp-ctwa-first.json");integrations.receiveWhatsApp(sign(first),bytes(first));integrations.processDue();
        UUID contact=db.queryForObject("select id from contact where workspace_id=?",UUID.class,workspace),service=db.queryForObject("select service_id from lead where workspace_id=?",UUID.class,workspace),actor=db.queryForObject("select created_by from lead where workspace_id=?",UUID.class,workspace);
        UUID secondLead=UUID.randomUUID();db.update("insert into lead(id,workspace_id,contact_id,service_id,title,intake_source,created_by) values(?,?,?,?,?,'META',?)",secondLead,workspace,contact,service,"Second plausible opportunity",actor);
        UUID connection2=seedConnection(workspace,"waba-test-200","phone-test-200","+27 87 000 0200");db.update("insert into contact_channel_identity(workspace_id,connection_id,contact_id,external_participant_id) values(?,?,?,?)",workspace,connection2,contact,"27820000500");
        String ambiguous=fixture("whatsapp-organic-second.json").replace("waba-test-100","waba-test-200").replace("phone-test-100","phone-test-200").replace("27820000100","27820000500").replace("wamid.fixture.organic.2","wamid.fixture.ambiguous");
        integrations.receiveWhatsApp(sign(ambiguous),bytes(ambiguous));integrations.processDue();
        assertThat(db.queryForObject("select count(*) from inbound_review_item where workspace_id=? and state='PENDING'",Integer.class,workspace)).isOne();
        Map<String,Object> review=integrations.reviews(token,workspace).getFirst();assertThat((List<?>)review.get("candidates")).hasSize(2);
        UUID reviewId=(UUID)review.get("id");long version=((Number)review.get("version")).longValue();
        Callable<Map<String,Object>> resolve=()->integrations.resolveReview(token,workspace,reviewId,"LINK_EXISTING",secondLead,null,null,null,"Customer confirmed the second enquiry",version);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)){List<Future<Map<String,Object>>> results=pool.invokeAll(List.of(resolve,resolve));for(Future<Map<String,Object>> result:results)assertThat(result.get().get("selectedLeadId")).isEqualTo(secondLead);}
        assertThat(db.queryForObject("select count(*) from conversation_message where workspace_id=? and lead_id=?",Integer.class,workspace,secondLead)).isOne();
        assertThat(db.queryForObject("select count(*) from lead_activity where workspace_id=? and lead_id=? and event_type='CUSTOMER_MESSAGE_RECEIVED'",Integer.class,workspace,secondLead)).isOne();
    }

    @Test void weakContactWithoutOpportunityIsPresentedAndCanReceiveANewResolvedOpportunity()throws Exception{
        UUID actor=db.queryForObject("select user_id from workspace_membership where workspace_id=? and status='ACTIVE' order by created_at limit 1",UUID.class,workspace);
        UUID candidate=UUID.randomUUID();db.update("insert into contact(id,workspace_id,display_name,phone,normalized_phone,created_by) values(?,?,?,?,?,?)",candidate,workspace,"Existing fixture customer","27820000600",LeadService.phone("27820000600"),actor);
        String incoming=fixture("whatsapp-organic-second.json").replace("27820000100","27820000600").replace("wamid.fixture.organic.2","wamid.fixture.weak-contact");
        integrations.receiveWhatsApp(sign(incoming),bytes(incoming));assertThat(integrations.processDue()).isOne();
        Map<String,Object> review=integrations.reviews(token,workspace).getFirst();
        assertThat(review).containsEntry("reviewType","POSSIBLE_CONTACT_MATCH");
        @SuppressWarnings("unchecked") List<Map<String,Object>> candidates=(List<Map<String,Object>>)review.get("candidates");
        assertThat(candidates).anySatisfy(c->assertThat(c).containsEntry("contactId",candidate).containsEntry("owner","No opportunity").doesNotContainKey("leadId"));
        Map<String,Object> result=integrations.resolveReview(token,workspace,(UUID)review.get("id"),"CREATE_NEW",null,candidate,null,"A distinct WhatsApp enquiry", "Manager confirmed the existing customer identity",((Number)review.get("version")).longValue());
        UUID selected=(UUID)result.get("selectedLeadId");
        assertThat(db.queryForObject("select contact_id from lead where workspace_id=? and id=?",UUID.class,workspace,selected)).isEqualTo(candidate);
        assertThat(db.queryForObject("select contact_id from contact_channel_identity where workspace_id=? and connection_id=? and external_participant_id='27820000600'",UUID.class,workspace,connection)).isEqualTo(candidate);
        assertThat(db.queryForObject("select lead_id from conversation_message where workspace_id=?",UUID.class,workspace)).isEqualTo(selected);
    }

    @Test void invalidSignatureUnknownNumberAndMismatchedWabaCreateNoBusinessRecords()throws Exception{
        String valid=fixture("whatsapp-organic-second.json");assertThatThrownBy(()->integrations.receiveWhatsApp("sha256=bad",bytes(valid))).isInstanceOf(ApiException.class);
        String unknown=valid.replace("phone-test-100","phone-unknown").replace("waba-test-100","waba-unknown").replace("wamid.fixture.organic.2","wamid.fixture.unknown");integrations.receiveWhatsApp(sign(unknown),bytes(unknown));
        String mismatch=valid.replace("waba-test-100","waba-wrong").replace("wamid.fixture.organic.2","wamid.fixture.mismatch");integrations.receiveWhatsApp(sign(mismatch),bytes(mismatch));
        assertThat(count("lead")).isZero();assertThat(count("conversation_message")).isZero();
        assertThat(db.queryForObject("select count(*) from webhook_item where provider='WHATSAPP_CLOUD' and state='QUARANTINED' and deduplication_key in('message:phone-unknown:wamid.fixture.unknown','message:phone-test-100:wamid.fixture.mismatch')",Integer.class)).isEqualTo(2);
    }

    @Test void adminConnectionVerificationKeepsTestAndProductionReadinessSeparate(){
        when(meta.verifyAndSubscribe("waba-connect","phone-connect","server-only-token")).thenReturn(new MetaGraphClient.Verification("+27 87 000 0999","Verified fixture business",MetaGraphClient.REQUIRED_PERMISSIONS,true));
        when(meta.apiVersion()).thenReturn("v27.0");
        Map<String,Object> connected=integrations.connectWhatsApp(token,workspace,"waba-connect","phone-connect","SANDBOX","server-only-token",true);
        assertThat(connected).containsEntry("verificationState","VERIFIED").containsEntry("testReady",true).containsEntry("productionReady",false).containsEntry("businessDisplayNumber","+27 87 000 0999");
        String stored=db.queryForObject("select secret_ciphertext from integration_connection where id=?",String.class,connected.get("id"));
        assertThat(stored).startsWith("v1:").doesNotContain("server-only-token");
        assertThat(integrations.health(token,workspace).toString()).doesNotContain("server-only-token");
        assertThat(integrations.verifyWhatsAppCallback("subscribe","fixture-challenge","test-verify-token")).isEqualTo("fixture-challenge");
    }

    private UUID seedConnection(UUID wid,String waba,String phone,String display){UUID id=UUID.randomUUID();db.update("insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,waba_id,display_name,business_display_number,verification_state,webhook_subscribed,test_ready,verified_at,enabled,secret_ciphertext) values(?,?,'WHATSAPP_CLOUD',?,'SANDBOX',?,?,?,?,'VERIFIED',true,true,current_timestamp,true,?)",id,wid,"test-"+UUID.randomUUID(),phone,waba,"Fixture WhatsApp",display,cipher.encrypt("test-access-token"));return id;}
    private Member createRep(String label){String suffix=UUID.randomUUID().toString().substring(0,8),password="correct horse battery staple",email="rep-"+label+"-"+suffix+"@test.local";iam.bootstrap("test-bootstrap","Other "+suffix,"other-"+suffix,email,"Rep "+label,password);String repToken=iam.login(email,password).value();Map<String,Object> invitation=iam.invite(token,workspace,email,"SALES_REPRESENTATIVE",Set.of(),List.of());Map<String,Object> accepted=iam.accept(repToken,(String)invitation.get("token"));return new Member(repToken,(UUID)accepted.get("membershipId"));}
    private int count(String table){return db.queryForObject("select count(*) from "+table+" where workspace_id=?",Integer.class,workspace);}
    private String fixture(String name)throws Exception{return new String(new ClassPathResource("meta/"+name).getInputStream().readAllBytes(),StandardCharsets.UTF_8);}
    private byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private String sign(String body)throws Exception{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec("test-meta-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return "sha256="+HexFormat.of().formatHex(mac.doFinal(bytes(body)));}
    private record Member(String token,UUID membership){}
}
