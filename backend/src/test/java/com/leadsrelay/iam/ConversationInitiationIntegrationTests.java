package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@SpringBootTest(properties={"app.bootstrap-secret=init-test","app.webhook-worker-enabled=false",
    "app.meta-app-secret=callback-test","app.credential-encryption-key=test-only","app.outbound-dispatch-enabled=true"})
@AutoConfigureMockMvc
class ConversationInitiationIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired IamService iam;
    @Autowired LeadService leads;
    @Autowired JdbcTemplate db;
    @Autowired IntegrationService integration;
    @Autowired CredentialCipher cipher;
    @MockitoBean MetaGraphClient meta;
    private static final String PASSWORD="correct horse battery staple";
    private static final String NUMBER="+27641727623";
    private String admin,base,asset,waba;
    private UUID wid,service,connection,lead,contact;
    private Member rep;

    @BeforeEach void setUp() {
        String suffix=UUID.randomUUID().toString().substring(0,8),email=suffix+"@test.local";
        var boot=iam.bootstrap("init-test","Business "+suffix,"firm-"+suffix,email,"Admin",PASSWORD);
        wid=(UUID)boot.get("workspaceId");
        admin=iam.login(email,PASSWORD).value();
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",wid);
        rep=rep();
        service=(UUID)leads.createService(admin,wid,"Custom kitchens").get("id");
        base="/api/workspaces/"+wid+"/";
        asset="asset-"+suffix;
        waba="waba-"+suffix;
        connection=connect(asset);
        var template=new MetaGraphClient.Template("approved","welcome","en","UTILITY","APPROVED","NAMED",
            List.of(Map.of("type","BODY","text","Hello {{first_name}}. Thanks for your enquiry.")));
        when(meta.templates(eq(waba),eq("mock-credential"))).thenReturn(List.of(template));
        when(meta.sendMessage(anyString(),anyString(),anyMap())).thenAnswer(i->new MetaGraphClient.SendResult("wamid."+UUID.randomUUID()));
    }

    private UUID connect(String number) {
        UUID id=UUID.randomUUID();
        db.update("""
            insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,
                waba_id,display_name,business_display_number,webhook_subscribed,test_ready,secret_ciphertext)
            values(?,?,'WHATSAPP_CLOUD','test','SANDBOX',?,?,'Design team','+27870000999',true,true,?)
            """,id,wid,number,waba,cipher.encrypt("mock-credential"));
        return id;
    }

    private Member rep() {
        String suffix=UUID.randomUUID().toString().substring(0,8),email="rep-"+suffix+"@test.local";
        UUID other=(UUID)iam.bootstrap("init-test","Other "+suffix,"other-"+suffix,email,"Sales rep",PASSWORD).get("workspaceId");
        String token=iam.login(email,PASSWORD).value();
        var invite=iam.invite(admin,wid,email,"SALES_REPRESENTATIVE",Set.of(),List.of());
        return new Member(token,(UUID)iam.accept(token,(String)invite.get("token")).get("membershipId"),other);
    }
    private record Member(String token,UUID membership,UUID other) {}

    private Map<String,Object> evidence(String decision) {
        return Map.of("preference",decision,"scope","WHATSAPP_ALL",
            "source","TELEPHONE","countryCode","ZA","evidenceAt",Instant.now().minusSeconds(2).toString(),"reason","Call reference A");
    }

    private void createLead(boolean consent) throws Exception {
        var input=new HashMap<String,Object>();
        input.put("title","Walk-in opportunity");
        input.put("marketingChannel","Referral");
        input.put("campaign","Winter campaign");
        input.put("serviceId",service);
        input.put("contact",Map.of("displayName","Jane Test","phone","064 172 7623","email","jane@example.org","companyName","Acme"));
        if (consent) input.put("consent",evidence("OPT_IN"));
        JsonNode saved=call(post(base+"leads"),rep.token,input,201);
        lead=UUID.fromString(saved.path("id").asText());
        contact=UUID.fromString(saved.at("/contact/id").asText());
        assertThat(saved.at("/primaryOwner/membershipId").asText()).isEqualTo(rep.membership.toString());
    }

    private JsonNode call(MockHttpServletRequestBuilder request,String token,Object body,int status) throws Exception {
        if (body!=null) request.contentType("application/json").content(json.writeValueAsBytes(body));
        var response=mvc.perform(request.cookie(new Cookie(IamService.COOKIE,token))).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        return json.readTree(response.getContentAsString());
    }

    private JsonNode resolve() throws Exception {
        return call(post(base+"inbox/resolve"),rep.token,Map.of("leadId",lead,"channel","WHATSAPP"),200);
    }

    private Map<String,Object> message(String key) {
        var input=new LinkedHashMap<String,Object>();
        input.put("leadId",lead);
        input.put("contactId",contact);
        input.put("channel","WHATSAPP");
        input.put("connectionId",connection);
        input.put("normalizedPhone",NUMBER);
        input.put("countryCode","ZA");
        input.put("kind","TEMPLATE");
        input.put("templateName","welcome");
        input.put("language","en");
        input.put("parameters",Map.of("first_name","Jane"));
        input.put("requestId",key);
        return input;
    }

    private int count(String table) {
        return db.queryForObject("select count(*) from "+table+" where workspace_id=?",Integer.class,wid);
    }

    @Test void manualLeadThroughQueueToSignedReplyAndHandover() throws Exception {
        createLead(true);
        for (String search:List.of("jane","walk-in","064172","@example.org","acme","kitchens")) {
            var page=call(get(base+"inbox/recipients").param("search",search),rep.token,null,200);
            assertThat(page.at("/items/0/contactId").asText()).isEqualTo(contact.toString());
            assertThat(page.at("/items/0/hasConversation").asBoolean()).isFalse();
        }
        JsonNode resolved=resolve();
        assertThat(resolved.path("normalizedPhone").asText()).isEqualTo(NUMBER);
        assertThat(resolved.at("/fields/first_name").asText()).isEqualTo("Jane");
        assertThat(resolved.at("/eligibility/templateAllowed").asBoolean()).isTrue();
        assertThat(resolved.at("/eligibility/freeFormAllowed").asBoolean()).isFalse();
        assertThat(resolved.toString()).doesNotContain("mock-credential","secret_ciphertext","encryptedToken");
        assertThat(count("conversation")).isZero();
        assertThat(count("contact_channel_identity")).isZero();
        var free=message("forbidden");
        free.put("kind","FREE_FORM");
        free.put("text","Hello");
        free.keySet().removeAll(Set.of("templateName","language","parameters"));
        call(post(base+"inbox/initiate"),rep.token,free,409);
        assertThat(count("conversation")).isZero();
        assertThat(count("contact_channel_identity")).isZero();

        var queued=call(post(base+"inbox/initiate"),rep.token,message("original"),202);
        UUID conversation=UUID.fromString(queued.get("conversationId").asText());
        UUID send=UUID.fromString(queued.get("id").asText());
        assertThat(call(post(base+"inbox/initiate"),rep.token,message("original"),202)).isEqualTo(queued);
        assertThat(count("outbound_send")).isOne();
        assertThat(queued.get("state").asText()).isEqualTo("QUEUED");
        verify(meta,never()).sendMessage(anyString(),anyString(),anyMap());
        String url=base+"inbox/"+conversation;
        var list=call(get(base+"inbox").param("leadId",lead.toString()),rep.token,null,200);
        assertThat(list.at("/items/0/preview").asText()).startsWith("Hello Jane");
        assertThat(list.at("/items/0/unread").asBoolean()).isFalse();
        assertThat(call(get(url),rep.token,null,200).at("/messages/0/deliveryState").asText()).isEqualTo("QUEUED");
        assertThat(integration.processOneOutbound(send)).isTrue();
        verify(meta).sendMessage(eq(asset),eq("mock-credential"),argThat(p->"27641727623".equals(p.get("to"))));
        var pending=resolve();
        assertThat(pending.path("conversationId").asText()).isEqualTo(conversation.toString());
        assertThat(pending.at("/eligibility/waitingForResponse").asBoolean()).isTrue();
        assertThat(pending.at("/eligibility/freeFormAllowed").asBoolean()).isFalse();

        String provider=db.queryForObject("select provider_message_id from outbound_send where id=?",String.class,send);
        for (String status:List.of("sent","delivered","read")) {
            webhook(Map.of("statuses",List.of(Map.of("id",provider,"status",status,"timestamp",Instant.now().getEpochSecond()))));
            assertThat(integration.processDue()).isOne();
            assertThat(resolve().at("/eligibility/windowOpen").asBoolean()).isFalse();
        }
        assertThat(call(get(url),rep.token,null,200).at("/messages/0/deliveryState").asText()).isEqualTo("READ");
        var reply=Map.of("messages",List.of(Map.of("from","27641727623","type","text","id","in."+asset,
            "timestamp",Instant.now().getEpochSecond(),"text",Map.of("body","Please call"))));
        webhook(reply);
        webhook(reply);
        assertThat(integration.processDue()).isOne();
        assertThat(count("contact")).isOne();
        assertThat(count("lead")).isOne();
        assertThat(count("conversation")).isOne();
        assertThat(count("conversation_message")).isEqualTo(2);
        assertThat(resolve().at("/eligibility/freeFormAllowed").asBoolean()).isTrue();
        assertThat(call(get(base+"inbox"),rep.token,null,200).at("/items/0/unread").asBoolean()).isTrue();
        assertThat(call(get(base+"inbox"),rep.token,null,200).at("/items/0/unreadCount").asInt()).isOne();
        mvc.perform(post(url+"/read").cookie(new Cookie(IamService.COOKIE,rep.token))).andReturn();
        assertThat(call(get(base+"inbox"),rep.token,null,200).at("/items/0/unread").asBoolean()).isFalse();
        free.put("conversationId",conversation);
        call(post(base+"inbox/initiate"),rep.token,free,202);
        assertThat(count("conversation")).isOne();
        var original=leads.detail(rep.token,wid,lead);
        assertThat(original).containsEntry("marketingChannel","Referral").containsEntry("campaign","Winter campaign")
            .containsEntry("status","NEW").containsEntry("intakeSource","MANUAL");
        Member next=rep();
        leads.transfer(admin,wid,lead,next.membership,"handover",false,((Number)original.get("version")).longValue());
        call(get(url),rep.token,null,404);
        assertThat(call(get(url),next.token,null,200).get("messages")).hasSize(3);
    }

    @Test void protectsAccessPhoneAndConsentAndRechecksWithdrawalAtDispatch() throws Exception {
        createLead(false);
        assertThat(resolve().path("phoneError").asText()).contains("country");
        db.update("update contact set country='South Africa' where id=?",contact);
        assertThat(resolve().at("/eligibility/templateAllowed").asBoolean()).isFalse();
        call(post(base+"inbox/initiate"),rep.token,message("no-permission"),409);
        var stranger=rep();
        call(post(base+"inbox/initiate"),stranger.token,message("other"),404);
        call(post("/api/workspaces/"+rep.other+"/inbox/initiate"),rep.token,message("other"),403);
        assertThat(call(get(base+"inbox/recipients"),stranger.token,null,200).get("total").asInt()).isZero();
        var forged=message("forged");
        forged.put("normalizedPhone","+263771234567");
        call(post(base+"inbox/initiate"),rep.token,forged,400);
        forged=message("forged");
        forged.put("connectionId",UUID.randomUUID());
        call(post(base+"inbox/initiate"),rep.token,forged,403);
        String path=base+"inbox/recipients/"+contact+"/consent";
        var utility=new HashMap<>(evidence("OPT_IN"));
        utility.put("scope","WHATSAPP_UTILITY");
        call(post(path),rep.token,utility,200);
        assertThat(resolve().path("purpose").asText()).isEqualTo("WHATSAPP_UTILITY");
        var queued=call(post(base+"inbox/initiate"),rep.token,message("withdraw"),202);
        call(post(path),rep.token,evidence("OPT_OUT"),200);
        assertThat(integration.processOneOutbound(UUID.fromString(queued.get("id").asText()))).isFalse();
        assertThat(resolve().get("consent").asText()).isEqualTo("OPT_OUT");
        assertThat(count("contact_messaging_preference_event")).isEqualTo(2);
        call(post(path),rep.token,evidence("OPT_IN"),403);
        verify(meta,never()).sendMessage(anyString(),anyString(),anyMap());
    }

    @Test void simultaneousInitiatorsAndDifferentOpportunitiesDoNotDuplicateOrRelink() throws Exception {
        createLead(true);
        Member collaborator=rep();
        leads.addCollaborator(admin,wid,lead,collaborator.membership,0);
        resolve();
        var start=new CyclicBarrier(2);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var results=pool.invokeAll(List.<Callable<Integer>>of(
                ()->race(rep.token,"a",start), ()->race(collaborator.token,"b",start)));
            assertThat(List.of(results.get(0).get(),results.get(1).get())).containsExactlyInAnyOrder(202,409);
        }
        assertThat(count("conversation")).isOne();
        assertThat(count("outbound_send")).isOne();
        assertThat(count("lead_assignment")).isEqualTo(2);
        var originalLead=lead;
        lead=(UUID)leads.create(rep.token,wid,new LeadService.Create(contact,null,service,"Follow up",null,null,null),null).get("id");
        var options=call(get(base+"inbox/recipients").param("contactId",contact.toString()).param("size","1"),rep.token,null,200);
        assertThat(options.path("total").asInt()).isEqualTo(2);
        call(post(base+"inbox/resolve"),rep.token,Map.of("channel","WHATSAPP","contactId",contact),400);
        assertThat(resolve().path("conflict").asText()).contains("opportunity");
        call(post(base+"inbox/initiate"),rep.token,message("wrong-lead"),409);
        assertThat(db.queryForObject("select lead_id from conversation where workspace_id=?",UUID.class,wid)).isEqualTo(originalLead);
        connection=connect("second-"+asset);
        call(post(base+"inbox/resolve"),rep.token,Map.of("channel","WHATSAPP","connectionId",connection,"leadId",lead),200);
        call(post(base+"inbox/initiate"),rep.token,message("second-number"),202);
        assertThat(count("conversation")).isEqualTo(2);
    }

    @Test void anAuthorisedManagerMustExplicitlyConfirmTheExistingAssociation() throws Exception {
        createLead(true);
        resolve();
        var queued=call(post(base+"inbox/initiate"),rep.token,message("first"),202);
        String url=base+"inbox/"+queued.path("conversationId").asText()+"/link";
        UUID previous=lead;
        lead=(UUID)leads.create(rep.token,wid,new LeadService.Create(contact,null,service,"Second lead",null,null,null),null).get("id");
        assertThat(resolve().path("canLink").asBoolean()).isFalse();
        var review=call(post(base+"inbox/resolve"),admin,Map.of("channel","WHATSAPP","leadId",lead),200);
        assertThat(review.path("canLink").asBoolean()).isTrue();
        assertThat(review.path("currentLeadId").asText()).isEqualTo(previous.toString());
        var change=Map.of("leadId",lead,"expectedLeadId",previous,"reason","Confirmed with customer");
        call(post(url),rep.token,change,403);
        call(post(url),admin,Map.of("leadId",lead,"expectUnlinked",true,"reason","Stale request"),409);
        call(post(url),admin,change,204);
        assertThat(resolve().has("conflict")).isFalse();
        assertThat(count("conversation")).isOne();
        assertThat(count("outbound_send")).isOne();
        assertThat(integration.processOneOutbound(UUID.fromString(queued.path("id").asText()))).isFalse();
        verify(meta,never()).sendMessage(anyString(),anyString(),anyMap());
    }

    @Test void duplicatePhoneAndOtherPeoplesThreadsDoNotRevealHistory() throws Exception {
        createLead(true);
        resolve();
        call(post(base+"inbox/initiate"),rep.token,message("first"),202);
        var other=rep();
        var created=leads.create(other.token,wid,new LeadService.Create(null,
            new LeadService.ContactInput("Other person",null,null,NUMBER),service,"Conflicting number",null,null,null),null);
        var review=call(post(base+"inbox/resolve"),other.token,Map.of("channel","WHATSAPP","leadId",created.get("id")),200);
        assertThat(review.get("conflict").asText()).contains("contact match");
        assertThat(review.has("conversationId")).isFalse();
        assertThat(review.has("eligibility")).isFalse();
        assertThat(review.toString()).doesNotContain("Walk-in opportunity","Jane Test");
        var second=connect("other-"+asset);
        var ambiguous=call(post(base+"inbox/resolve"),other.token,Map.of(
            "channel","WHATSAPP","leadId",created.get("id"),"connectionId",second),200);
        assertThat(ambiguous.get("conflict").asText()).contains("contact match");
    }

    @Test void contactWithoutALeadCanBeReachedWithoutCreatingAnOpportunity() throws Exception {
        contact=db.queryForObject("""
            insert into contact(workspace_id,display_name,email,created_by)
            values(?,'Existing customer','customer@test.local',?) returning id
            """,UUID.class,wid,iam.require(admin,wid,"VIEW_SALES_DATA").user().id());
        String path=base+"inbox/recipients/"+contact;
        var input=Map.of("contactId",contact,"channel","WHATSAPP");
        assertThat(call(post(base+"inbox/resolve"),admin,input,200).get("phoneError").asText()).contains("Add");
        call(patch(path+"/phone"),rep.token,Map.of("phone",NUMBER),404);
        call(patch(path+"/phone"),admin,Map.of("phone","064 172 7623","countryCode","ZA"),200);
        call(post(path+"/consent"),admin,evidence("OPT_IN"),200);
        var resolution=call(post(base+"inbox/resolve"),admin,input,200);
        assertThat(resolution.at("/eligibility/templateAllowed").asBoolean()).isTrue();
        var intent=message("no-lead");
        intent.put("templateVersion",resolution.at("/eligibility/templates/0/templateVersion").asText());
        var queued=call(post(base+"inbox/initiate"),admin,intent,202);
        assertThat(integration.processOneOutbound(UUID.fromString(queued.get("id").asText()))).isTrue();
        webhook(Map.of("messages",List.of(Map.of("from","27641727623","type","button","id","stop."+asset,
            "timestamp",Instant.now().getEpochSecond(),"button",Map.of("text","Unsubscribe")))));
        assertThat(integration.processDue()).isOne();
        assertThat(count("lead")).isZero();
        assertThat(count("contact")).isOne();
        assertThat(count("conversation")).isOne();
        assertThat(count("inbound_review_item")).isZero();
        assertThat(call(post(base+"inbox/resolve"),admin,input,200).path("consent").asText()).isEqualTo("OPT_OUT");
    }

    @Test void phoneReplacementBlocksPendingSendAndDoesNotTransferPermission() throws Exception {
        createLead(true);
        resolve();
        var queued=call(post(base+"inbox/initiate"),rep.token,message("change"),202);
        call(patch(base+"inbox/recipients/"+contact+"/phone"),rep.token,Map.of("phone","+263771234567"),200);
        assertThat(resolve().get("consent").asText()).isEqualTo("UNKNOWN");
        assertThat(integration.processOneOutbound(UUID.fromString(queued.get("id").asText()))).isFalse();
        verify(meta,never()).sendMessage(anyString(),anyString(),anyMap());
        assertThat(count("conversation")).isOne();
    }

    @Test void unavailableNumbersAndMissingTemplatesNeverLeaveAnEmptyThread() throws Exception {
        createLead(true);
        db.update("update integration_connection set enabled=false where id=?",connection);
        assertThat(resolve().at("/connections/0/eligible").asBoolean()).isFalse();
        call(post(base+"inbox/initiate"),rep.token,message("disabled"),409);
        db.update("update integration_connection set enabled=true,verification_state='RESTRICTED' where id=?",connection);
        assertThat(resolve().at("/connections/0/status").asText()).contains("restricted");
        db.update("update integration_connection set verification_state='VERIFIED' where id=?",connection);
        when(meta.templates(anyString(),anyString())).thenReturn(List.of());
        assertThat(resolve().at("/eligibility/templateAllowed").asBoolean()).isFalse();
        call(post(base+"inbox/initiate"),rep.token,message("missing"),409);
        assertThat(count("conversation")).isZero();
        assertThat(count("outbound_send")).isZero();
    }

    private int race(String token,String key,CyclicBarrier start) throws Exception {
        start.await(5,TimeUnit.SECONDS);
        return mvc.perform(post(base+"inbox/initiate").cookie(new Cookie(IamService.COOKIE,token)).contentType("application/json")
            .content(json.writeValueAsBytes(message(key)))).andReturn().getResponse().getStatus();
    }

    private void webhook(Map<String,?> event) throws Exception {
        var value=new HashMap<String,Object>(event);
        value.put("metadata",Map.of("phone_number_id",asset));
        byte[] body=json.writeValueAsBytes(Map.of("object","whatsapp_business_account","entry",
            List.of(Map.of("id",waba,"changes",List.of(Map.of("field","messages","value",value))))));
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("callback-test".getBytes(),"HmacSHA256"));
        String signature="sha256="+HexFormat.of().formatHex(mac.doFinal(body));
        assertThat(mvc.perform(post("/api/webhooks/meta/whatsapp").header("X-Hub-Signature-256",signature)
            .contentType("application/json").content(body)).andReturn().getResponse().getStatus()).isEqualTo(200);
    }
}
