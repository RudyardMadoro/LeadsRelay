package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={
    "app.meta-app-secret=test-meta-secret",
    "app.credential-encryption-key=test-credential-key",
    "app.webhook-worker-enabled=false",
    "app.outbound-dispatch-enabled=true",
    "app.meta-template-cache-minutes=15"
})
class WhatsAppOutboundIntegrationTests {
    private static final Instant NOW=Instant.parse("2026-12-11T10:00:00Z");
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r){r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);r.add("app.bootstrap-secret",()->"test-bootstrap");}
    @Autowired IamService iam;@Autowired IntegrationService integrations;@Autowired LeadService leads;@Autowired JdbcTemplate db;@Autowired CredentialCipher cipher;
    @MockitoBean MetaGraphClient meta;@MockitoBean Clock clock;
    String adminToken,phoneAsset,wabaAsset;UUID workspace,connection,conversation,lead,contact;Member repA,repB;

    @BeforeEach void setup(){
        when(clock.instant()).thenReturn(NOW);when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        String suffix=UUID.randomUUID().toString().substring(0,8),password="correct horse battery staple";
        phoneAsset="phone-"+suffix;wabaAsset="waba-"+suffix;
        var boot=iam.bootstrap("test-bootstrap","Outbound "+suffix,"outbound-"+suffix,"admin-"+suffix+"@test.local","Pilot admin",password);
        workspace=(UUID)boot.get("workspaceId");adminToken=iam.login("admin-"+suffix+"@test.local",password).value();
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",workspace);
        repA=createRep("a");repB=createRep("b");UUID service=(UUID)leads.createService(adminToken,workspace,"Pilot service").get("id");
        var created=leads.create(adminToken,workspace,new LeadService.Create(null,new LeadService.ContactInput("Pilot recipient",null,null,"27820000999"),service,"WhatsApp pilot",null,null,null),null);
        lead=(UUID)created.get("id");contact=(UUID)((Map<?,?>)created.get("contact")).get("id");leads.assignOwner(adminToken,workspace,lead,repA.membership,0);
        connection=UUID.randomUUID();db.update("insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,waba_id,display_name,business_display_number,verification_state,webhook_subscribed,test_ready,verified_at,enabled,secret_ciphertext) values(?,?,'WHATSAPP_CLOUD',?,'SANDBOX',?,?,'Pilot WhatsApp','+27 87 000 0999','VERIFIED',true,true,current_timestamp,true,?)",connection,workspace,"pilot-test-"+suffix,phoneAsset,wabaAsset,cipher.encrypt("test-access-token"));
        db.update("insert into contact_channel_identity(workspace_id,connection_id,contact_id,external_participant_id) values(?,?,?,'27820000999')",workspace,connection,contact);
        conversation=UUID.randomUUID();db.update("insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,contact_id,lead_id,link_state,latest_customer_at) values(?,?,?,'WHATSAPP','27820000999','27820000999',?,?,'LINKED',?)",conversation,workspace,connection,contact,lead,OffsetDateTime.ofInstant(NOW.minus(Duration.ofHours(1)),ZoneOffset.UTC));
        db.update("insert into conversation_message(workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,content_type,body,provider_occurred_at,received_at,lead_id,sender_external_id) values(?,?,?,'WHATSAPP_CLOUD','wamid.inbound.pilot','INBOUND','TEXT','Pilot enquiry',?,?,?,'27820000999')",workspace,conversation,connection,OffsetDateTime.ofInstant(NOW.minus(Duration.ofHours(1)),ZoneOffset.UTC),OffsetDateTime.ofInstant(NOW.minus(Duration.ofHours(1)),ZoneOffset.UTC),lead);
        var approved=new MetaGraphClient.Template("template-approved","pilot_follow_up","en_US","UTILITY","APPROVED","POSITIONAL",List.of(Map.of("type","BODY","text","Hello {{1}}, your consultant will follow up.")));
        var paused=new MetaGraphClient.Template("template-paused","paused_offer","en_US","MARKETING","PAUSED","POSITIONAL",List.of(Map.of("type","BODY","text","Offer for {{1}}")));
        var unsupported=new MetaGraphClient.Template("template-buttons","button_offer","en_US","UTILITY","APPROVED","POSITIONAL",List.of(Map.of("type","BODY","text","Choose"),Map.of("type","BUTTONS","buttons",List.of())));
        when(meta.templates(eq(wabaAsset),eq("test-access-token"))).thenReturn(List.of(approved,paused,unsupported));
        AtomicInteger ids=new AtomicInteger();when(meta.sendMessage(eq(phoneAsset),eq("test-access-token"),anyMap())).thenAnswer(i->new MetaGraphClient.SendResult("wamid.outbound."+ids.incrementAndGet()));
    }

    @Test void serviceWindowBoundaryAndApprovedTemplateParametersAreEnforced(){
        setInbound(NOW.minus(Duration.ofHours(24)).plusMillis(1));assertThat(integrations.replyEligibility(repA.token,workspace,conversation,true)).containsEntry("freeFormAllowed",true);
        setInbound(NOW.minus(Duration.ofHours(24)));Map<String,Object> atExpiry=integrations.replyEligibility(repA.token,workspace,conversation,false);assertThat(atExpiry).containsEntry("windowOpen",false).containsEntry("freeFormAllowed",false).containsEntry("templateRequired",true);
        setInbound(NOW.minus(Duration.ofHours(25)));integrations.recordMessagingPreference(repA.token,workspace,conversation,"OPT_IN","WHATSAPP_ALL","Recipient consent recorded for the pilot");
        Map<String,Object> closed=integrations.replyEligibility(repA.token,workspace,conversation,true);assertThat(closed).containsEntry("templateAllowed",true);
        @SuppressWarnings("unchecked") List<Map<String,Object>> templates=(List<Map<String,Object>>)closed.get("templates");
        assertThat(templates).anySatisfy(t->assertThat(t).containsEntry("name","pilot_follow_up").containsEntry("eligible",true));
        assertThat(templates).anySatisfy(t->assertThat(t).containsEntry("name","paused_offer").containsEntry("eligible",false));
        assertThat(templates).anySatisfy(t->assertThat(t).containsEntry("name","button_offer").containsEntry("eligible",false));
        assertThatThrownBy(()->queue("missing-parameter","TEMPLATE",null,"pilot_follow_up","en_US",Map.of())).isInstanceOf(ApiException.class).hasMessageContaining("Missing template parameters");
        Map<String,Object> queued=queue("template-send","TEMPLATE",null,"pilot_follow_up","en_US",Map.of("body.1","Rudyard"));assertThat(integrations.processOneOutbound((UUID)queued.get("id"))).isTrue();
        ArgumentCaptor<Map<String,Object>> payload=ArgumentCaptor.forClass(Map.class);verify(meta).sendMessage(eq(phoneAsset),eq("test-access-token"),payload.capture());assertThat(payload.getValue()).containsEntry("to","27820000999").containsEntry("type","template");
        assertThat(db.queryForObject("select state::text from outbound_send where id=?",String.class,queued.get("id"))).isEqualTo("ACCEPTED");
        db.update("update whatsapp_template_cache set synced_at=? where connection_id=?",OffsetDateTime.ofInstant(NOW.minus(Duration.ofHours(1)),ZoneOffset.UTC),connection);when(meta.templates(eq(wabaAsset),eq("test-access-token"))).thenThrow(new MetaGraphClient.GraphFailure("temporarily unavailable",true));
        Map<String,Object> stale=integrations.replyEligibility(repA.token,workspace,conversation,false);assertThat(stale).containsEntry("templateAllowed",false);@SuppressWarnings("unchecked") List<Map<String,Object>> staleTemplates=(List<Map<String,Object>>)stale.get("templates");assertThat(staleTemplates).anySatisfy(t->assertThat(t).containsEntry("name","pilot_follow_up").containsEntry("eligible",false).containsEntry("reason","Template status is stale; refresh templates before sending"));
    }

    @Test void idempotencyOptOutAndHandoverPreserveVisibleOutcome(){
        Map<String,Object> first=queue("double-click","FREE_FORM","Thanks for contacting us",null,null,Map.of());Map<String,Object> repeated=queue("double-click","FREE_FORM","Thanks for contacting us",null,null,Map.of());assertThat(repeated.get("id")).isEqualTo(first.get("id"));
        assertThatThrownBy(()->queue("double-click","FREE_FORM","Changed content",null,null,Map.of())).isInstanceOf(ApiException.class).extracting("code").isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(integrations.processOneOutbound((UUID)first.get("id"))).isTrue();assertThat(integrations.processOneOutbound((UUID)first.get("id"))).isFalse();verify(meta,times(1)).sendMessage(anyString(),anyString(),anyMap());
        Map<String,Object> blocked=queue("queued-before-opt-out","FREE_FORM","A second reply",null,null,Map.of());integrations.recordMessagingPreference(repA.token,workspace,conversation,"OPT_OUT","WHATSAPP_ALL","Customer requested no further messages");assertThat(integrations.processOneOutbound((UUID)blocked.get("id"))).isFalse();verify(meta,times(1)).sendMessage(anyString(),anyString(),anyMap());
        long version=((Number)leads.detail(adminToken,workspace,lead).get("version")).longValue();leads.transfer(adminToken,workspace,lead,repB.membership,"Pilot handover",false,version,List.of());
        assertThat(integrations.replyEligibility(repB.token,workspace,conversation,false)).containsEntry("optedOut",true).containsEntry("freeFormAllowed",false);
        @SuppressWarnings("unchecked") List<Map<String,Object>> messages=(List<Map<String,Object>>)integrations.thread(repB.token,workspace,conversation,0,20).get("messages");
        assertThat(messages).filteredOn(m->"OUTBOUND".equals(m.get("direction"))).extracting(m->m.get("sentBy")).containsOnly("Rep a");
        assertThat(messages).extracting(m->m.get("deliveryState")).contains("ACCEPTED","BLOCKED");
        assertThatThrownBy(()->integrations.replyEligibility(repA.token,workspace,conversation,false)).isInstanceOf(ApiException.class);
    }

    @Test void lostResponseIsNeverResentAndReliableCorrelationCanResolveIt()throws Exception{
        when(meta.sendMessage(anyString(),anyString(),anyMap())).thenThrow(new MetaGraphClient.SendFailure("response dropped",MetaGraphClient.SendOutcome.UNCERTAIN,"NO_RESPONSE"));
        Map<String,Object> correlated=queue("uncertain-correlated","FREE_FORM","First uncertain reply",null,null,Map.of());Map<String,Object> unmatched=queue("uncertain-unmatched","FREE_FORM","Second uncertain reply",null,null,Map.of());
        assertThat(integrations.processOneOutbound((UUID)correlated.get("id"))).isFalse();assertThat(integrations.processOneOutbound((UUID)unmatched.get("id"))).isFalse();
        assertThat(integrations.processOneOutbound((UUID)correlated.get("id"))).isFalse();assertThat(integrations.processOneOutbound((UUID)unmatched.get("id"))).isFalse();verify(meta,times(2)).sendMessage(anyString(),anyString(),anyMap());
        long version=((Number)leads.detail(adminToken,workspace,lead).get("version")).longValue();leads.transfer(adminToken,workspace,lead,repB.membership,"Continue uncertain pilot conversation",false,version,List.of());
        String resolved=status("wamid.provider.correlated","sent",NOW.plusSeconds(10),(UUID)correlated.get("correlationId"));integrations.receiveWhatsApp(sign(resolved),bytes(resolved));assertThat(integrations.processDue()).isOne();
        String uncorrelated=status("wamid.provider.unknown","sent",NOW.plusSeconds(11),null);integrations.receiveWhatsApp(sign(uncorrelated),bytes(uncorrelated));assertThat(integrations.processDue()).isOne();
        assertThat(db.queryForObject("select state::text from outbound_send where id=?",String.class,correlated.get("id"))).isEqualTo("SENT");assertThat(db.queryForObject("select state::text from outbound_send where id=?",String.class,unmatched.get("id"))).isEqualTo("UNCERTAIN");
        assertThat(db.queryForObject("select count(*) from outbound_status_update where provider_message_id='wamid.provider.unknown' and outbound_send_id is null",Integer.class)).isOne();
        @SuppressWarnings("unchecked") List<Map<String,Object>> messages=(List<Map<String,Object>>)integrations.thread(repB.token,workspace,conversation,0,20).get("messages");assertThat(messages).extracting(m->m.get("deliveryState")).contains("SENT","UNCERTAIN");
    }

    @Test void duplicateAndOutOfOrderStatusesDoNotRegressAndUnassignedRepCannotSend()throws Exception{
        Map<String,Object> queued=queue("status-order","FREE_FORM","Track this reply",null,null,Map.of());assertThat(integrations.processOneOutbound((UUID)queued.get("id"))).isTrue();String provider=db.queryForObject("select provider_message_id from outbound_send where id=?",String.class,queued.get("id"));
        String wrongAsset=status(provider,"delivered",NOW.plusSeconds(20),(UUID)queued.get("correlationId")).replace(phoneAsset,"phone-unmapped");integrations.receiveWhatsApp(sign(wrongAsset),bytes(wrongAsset));assertThat(integrations.processDue()).isZero();
        assertThat(db.queryForObject("select state::text from outbound_send where id=?",String.class,queued.get("id"))).isEqualTo("ACCEPTED");assertThat(db.queryForObject("select count(*) from webhook_item where provider='WHATSAPP_CLOUD' and external_asset_id='phone-unmapped' and state='QUARANTINED'",Integer.class)).isOne();
        String read=status(provider,"read",NOW.plusSeconds(30),(UUID)queued.get("correlationId")),sent=status(provider,"sent",NOW.plusSeconds(10),(UUID)queued.get("correlationId"));integrations.receiveWhatsApp(sign(read),bytes(read));integrations.receiveWhatsApp(sign(sent),bytes(sent));integrations.receiveWhatsApp(sign(read),bytes(read));assertThat(integrations.processDue()).isEqualTo(2);
        assertThat(db.queryForObject("select state::text from outbound_send where id=?",String.class,queued.get("id"))).isEqualTo("READ");assertThat(db.queryForObject("select count(*) from outbound_status_update where outbound_send_id=?",Integer.class,queued.get("id"))).isEqualTo(2);
        Member unassigned=createRep("unassigned");assertThatThrownBy(()->integrations.queueReply(unassigned.token,workspace,conversation,new WhatsAppOutboundService.Reply("forbidden","FREE_FORM","No access",null,null,Map.of()))).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND);
        assertThatThrownBy(()->integrations.queueReply(repA.token,repA.homeWorkspace,conversation,new WhatsAppOutboundService.Reply("wrong-workspace","FREE_FORM","No access",null,null,Map.of()))).isInstanceOf(ApiException.class).extracting("status").isEqualTo(org.springframework.http.HttpStatus.FORBIDDEN);
        assertThat(db.queryForObject("select count(*) from outbound_send where client_request_id='wrong-workspace'",Integer.class)).isZero();
    }

    private Map<String,Object> queue(String request,String kind,String text,String template,String language,Map<String,String> parameters){return integrations.queueReply(repA.token,workspace,conversation,new WhatsAppOutboundService.Reply(request,kind,text,template,language,parameters));}
    private void setInbound(Instant instant){db.update("update conversation_message set provider_occurred_at=? where workspace_id=? and conversation_id=? and direction='INBOUND'",OffsetDateTime.ofInstant(instant,ZoneOffset.UTC),workspace,conversation);db.update("update conversation set latest_customer_at=? where id=?",OffsetDateTime.ofInstant(instant,ZoneOffset.UTC),conversation);}
    private Member createRep(String label){String suffix=UUID.randomUUID().toString().substring(0,8),password="correct horse battery staple",email="outbound-rep-"+label+"-"+suffix+"@test.local";Map<String,Object> boot=iam.bootstrap("test-bootstrap","Other "+suffix,"other-"+suffix,email,"Rep "+label,password);String repToken=iam.login(email,password).value();Map<String,Object> invitation=iam.invite(adminToken,workspace,email,"SALES_REPRESENTATIVE",Set.of(),List.of());Map<String,Object> accepted=iam.accept(repToken,(String)invitation.get("token"));return new Member(repToken,(UUID)accepted.get("membershipId"),(UUID)boot.get("workspaceId"));}
    private String status(String provider,String state,Instant occurred,UUID correlation){String opaque=correlation==null?"":",\"biz_opaque_callback_data\":\""+correlation+"\"";return "{\"object\":\"whatsapp_business_account\",\"entry\":[{\"id\":\""+wabaAsset+"\",\"changes\":[{\"field\":\"messages\",\"value\":{\"metadata\":{\"phone_number_id\":\""+phoneAsset+"\"},\"statuses\":[{\"id\":\""+provider+"\",\"status\":\""+state+"\",\"timestamp\":\""+occurred.getEpochSecond()+"\",\"recipient_id\":\"27820000999\""+opaque+"}]}}]}]}";}
    private byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    private String sign(String body)throws Exception{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec("test-meta-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return "sha256="+HexFormat.of().formatHex(mac.doFinal(bytes(body)));}
    private record Member(String token,UUID membership,UUID homeWorkspace){}
}
