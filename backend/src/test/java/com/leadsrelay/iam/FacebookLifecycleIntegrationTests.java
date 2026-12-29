package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties={"app.webhook-worker-enabled=false","app.meta-app-secret=signed-test-secret","app.bootstrap-secret=test-bootstrap"})
class FacebookLifecycleIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired JdbcTemplate db;
    @Autowired IamService iam;
    @Autowired FacebookPageService pages;
    @Autowired FacebookMappingService mapping;
    @Autowired FacebookWebhookService webhook;
    @Autowired FacebookSubmissionService submissions;
    @Autowired FacebookSubmissionQueries query;
    @Autowired LeadService leads;
    @Autowired WorkService work;
    @Autowired IntegrationService worker;
    @Autowired ObjectMapper json;
    @Autowired MockMvc http;
    @MockitoBean FacebookLeadAdsClient graph;

    UUID wid,connection,form,service,dateField,interests;
    String session,page;
    FormFieldMapping.Configuration config;
    static final String PASSWORD="test unique passphrase";
    static final String FORM="form-42";

    @BeforeEach void setup() throws Exception {
        String suffix=UUID.randomUUID().toString();
        page="page-"+suffix;
        String email=suffix+"@example.test";
        wid=(UUID)iam.bootstrap("test-bootstrap","Form test","fb-"+suffix,email,"Admin",PASSWORD).get("workspaceId");
        session=iam.login(email,PASSWORD).value();
        db.update("update workspace_membership set delegated_permissions=array['MANAGE_SALES','VIEW_SALES_DATA'] where workspace_id=?",wid);
        service=(UUID)leads.createService(session,wid,"General enquiries").get("id");
        when(graph.version()).thenReturn("v27.0");
        when(graph.verify(eq(page),anyString(),anyBoolean())).thenReturn(new FacebookLeadAdsClient.Verification("Test Page",Set.of("leads_retrieval"),true));
        connection=pages.connect(session,wid,page,"server-test-token","SANDBOX").id();
        var questions=new ArrayList<FacebookLeadAdsClient.Question>();
        for(String field:List.of("full_name","email","phone_number","estimated_budget","preferred_date","interests"))
            questions.add(new FacebookLeadAdsClient.Question(field,field,field.equals("interests")?"MULTI_SELECT":"CUSTOM",field.equals("email"),List.of()));
        when(graph.forms(eq(page),anyString())).thenReturn(List.of(new FacebookLeadAdsClient.Form(FORM,"Enquiry","ACTIVE",questions)));
        pages.sync(session,wid,connection);
        form=db.queryForObject("select id from facebook_instant_form where connection_id=?",UUID.class,connection);
        dateField=mapping.createField(session,wid,new FacebookMappingService.CustomInput("Preferred date",FormFieldMapping.FieldType.DATE,List.of())).id();
        interests=mapping.createField(session,wid,new FacebookMappingService.CustomInput("Services of interest",FormFieldMapping.FieldType.MULTI_SELECT,List.of("Installation","Support"))).id();
        var rules=mapping.editor(session,wid,form).suggestions().rules().stream().map(r->{
            String dest=switch(r.source()){case "interests"->"custom."+interests;case "preferred_date"->"custom."+dateField;default->r.destination();};
            return new FormFieldMapping.Rule(r.source(),dest,r.required(),"AUTO",null,Map.of());
        }).toList();
        config=new FormFieldMapping.Configuration(rules,service,null,null,0);
        mapping.save(session,wid,form,config,true);
        pages.enable(session,wid,form,true);
        when(graph.retrieve(anyString(),anyString())).thenAnswer(i->response(i.getArgument(0)));
    }
    private Map<String,Object> response(String external) throws Exception {
        return json.readValue(fixture("facebook-answers.json").replace("LEAD_ID",external),new TypeReference<>(){});
    }
    private String fixture(String name)throws Exception {
        return new ClassPathResource("meta/"+name).getContentAsString(StandardCharsets.UTF_8);
    }
    private FacebookWebhookService.Receipt deliver(String external)throws Exception {
        return signed(webhook,external);
    }
    private FacebookWebhookService.Receipt signed(FacebookWebhookService receiver,String external)throws Exception {
        byte[] raw=fixture("facebook-leadgen.json").replace("PAGE_ID",page).replace("LEAD_ID",external).getBytes(StandardCharsets.UTF_8);
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("signed-test-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return receiver.receive("sha256="+HexFormat.of().formatHex(mac.doFinal(raw)),raw);
    }
    private UUID id(String external) {return db.queryForObject("select id from facebook_lead_submission where workspace_id=? and external_lead_id=?",UUID.class,wid,external);}
    private Map<String,Object> detail(String external) {return query.detail(session,wid,id(external));}
    private long count(String table) {return db.queryForObject("select count(*) from "+table+" where workspace_id=?",Long.class,wid);}
    private UUID completed(String external) throws Exception {
        deliver(external);worker.processDue();
        assertThat(detail(external)).containsEntry("status","COMPLETED");
        return (UUID)detail(external).get("leadId");
    }
    private FacebookSubmissionService.Resolution decision(long version,UUID contact,boolean newOpportunity) {
        return new FacebookSubmissionService.Resolution(version,"Reviewed the synthetic enquiry",contact,false,null,newOpportunity,null,Map.of());
    }

    @Autowired RoutingCatalog routing;

    @Test void routingUsesMappedAnswersAndCampaignOnlyOnceDespiteRetriesAndAnIncompleteBusinessField() throws Exception {
        db.update("update workspace set automatic_routing=true where id=?",wid);
        db.update("insert into workspace_custom_field(workspace_id,label,field_type,required) values(?,'Study mode','SHORT_TEXT',true)",wid);
        var rep=db.queryForObject("""
            with u as (insert into app_user(email,display_name,password_hash) values(?,'Admissions','fixture') returning id)
            insert into workspace_membership(user_id,workspace_id,role) select id,?,'SALES_REPRESENTATIVE' from u returning id
            """,UUID.class,UUID.randomUUID()+"@example.test",wid);
        var rule=routing.save(session,wid,new RoutingRules.Rule(null,0,"Admissions",null,1,true,false,RoutingRules.Mode.ALL,
            List.of(new RoutingRules.Condition("campaignId",RoutingRules.Operator.EQUALS,List.of("campaign-24")),
                    new RoutingRules.Condition("custom:"+dateField,RoutingRules.Operator.EQUALS,List.of("2027-02-16"))),
            RoutingRules.Strategy.DIRECT,null,rep,List.of(),null,null,null,null,null));
        UUID lead=completed("form-routing");
        deliver("form-routing");
        worker.processDue();
        assertThat(db.queryForMap("select rule_id,membership_id,outcome from routing_decision where workspace_id=? and lead_id=?",wid,lead))
            .containsEntry("rule_id",rule.id()).containsEntry("membership_id",rep).containsEntry("outcome","ASSIGNED");
        assertThat(db.queryForObject("select field_review_required from lead where id=?",Boolean.class,lead)).isTrue();
        assertThat(count("lead_assignment")).isOne();
    }

    @Test void fiveSignedDeliveriesAndConcurrentWorkersCreateOneTypedAttributedLead() throws Exception {
        String external="lead-huge-90071992547409931223";
        try(var pool=Executors.newFixedThreadPool(5)) {
            var calls=new ArrayList<Callable<FacebookWebhookService.Receipt>>();
            for(int i=0;i<5;i++) calls.add(()->deliver(external));
            int duplicates=0;
            for(var result:pool.invokeAll(calls)) duplicates+=result.get().deduplicated();
            assertThat(duplicates).isEqualTo(4);
            assertThat(count("lead")).isZero();
            List<Callable<Integer>> jobs=Collections.nCopies(4,worker::processDue);
            for(var result:pool.invokeAll(jobs)) result.get();
        }
        worker.processDue();
        var submission=detail(external);
        assertThat(submission).containsEntry("status","COMPLETED").containsEntry("externalLeadId",external).containsEntry("formId",FORM);
        assertThat(submission.get("attribution").toString()).contains("instagram","campaign-24","set-12","90071992547409930001","FACEBOOK_LEAD_ADS");
        assertThat(submission.get("mappedValues").toString()).contains("2027-02-16","Installation","Support","example@example.test");
        assertThat(db.queryForObject("select estimated_budget from lead where id=?",java.math.BigDecimal.class,submission.get("leadId"))).isEqualByComparingTo("42.50");
        assertThat(count("lead_custom_field_value")).isEqualTo(2);
        assertThat(count("lead")).isOne();assertThat(count("contact")).isOne();assertThat(count("lead_activity")).isOne();
        assertThat(count("conversation")).isZero();assertThat(count("conversation_message")).isZero();
        assertThat(count("contact_messaging_preference_event")).isZero();
        assertThat(submission.get("disclaimerResponses").toString()).contains("test_statement","false");
        assertThat(count("facebook_lead_submission")).isOne(); verify(graph,times(1)).retrieve(eq(external),anyString());
        String api="/api/workspaces/"+wid;
        http.perform(get(api+"/leads").cookie(new Cookie(IamService.COOKIE,session)).param("pageId",page).param("formId",FORM)
                .param("campaign","campaign-24").param("intakeSource","FACEBOOK_LEAD_ADS").param("submittedFrom","2026-12-12"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].intakeChannel").value("FACEBOOK_LEAD_ADS"));
        http.perform(get(api+"/facebook/submissions").cookie(new Cookie(IamService.COOKIE,session)).param("status","COMPLETED"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
    }

    @Test void rateLimitRecoveryAndCredentialReconnectReuseSameItem() throws Exception {
        doThrow(new FacebookLeadAdsClient.Failure("RATE_LIMIT","Try later",true,15))
            .doAnswer(i->response(i.getArgument(0))).when(graph).retrieve(eq("throttled"),anyString());
        deliver("throttled");worker.processDue();
        assertThat(detail("throttled")).containsEntry("status","RETRY_SCHEDULED").containsKey("nextAttemptAt");
        assertThat(count("lead")).isZero();
        db.update("update webhook_item set next_attempt_at=current_timestamp where id=?",id("throttled"));worker.processDue();
        assertThat(detail("throttled")).containsEntry("status","COMPLETED");
        doThrow(new FacebookLeadAdsClient.Failure("CREDENTIAL","Reconnect this Page.",false,0))
            .doAnswer(i->response(i.getArgument(0))).when(graph).retrieve(eq("revoked"),anyString());
        deliver("revoked");worker.processDue();
        var review=detail("revoked");assertThat(review).containsEntry("status","REVIEW_REQUIRED").containsEntry("failureCategory","CREDENTIAL");
        assertThat(pages.pages(session,wid).getFirst().testReady()).isFalse();
        pages.verify(session,wid,connection,"server-test-token-2",true);
        submissions.act(session,wid,id("revoked"),"retry",decision((long)review.get("version"),null,false));
        worker.processDue();assertThat(detail("revoked")).containsEntry("status","COMPLETED");
        assertThat(count("lead")).isEqualTo(2);assertThat(count("contact")).isOne();
    }

    @Test void correctedVersionReprocessesSavedAnswersAndPreservesHistoricalLead() throws Exception {
        var original=completed("original");
        UUID originalVersion=(UUID)detail("original").get("mappingVersionId");
        // A newly mandatory provider question invalidates the old question snapshot.
        db.update("""
            update facebook_instant_form set questions=questions || '[{"key":"required_new","label":"New question","type":"CUSTOM","required":true,"options":[]}]'::jsonb
            where id=?
            """,form);
        deliver("changed");worker.processDue();
        var review=detail("changed");
        assertThat(review).containsEntry("status","REVIEW_REQUIRED").containsEntry("failureCategory","MAPPING_CHANGED");
        assertThat(review.get("answers").toString()).contains("preferred_date");
        var rules=new ArrayList<>(config.rules());
        rules.add(new FormFieldMapping.Rule("required_new","lead.enquiry",true,"AUTO","New enquiry",Map.of()));
        mapping.save(session,wid,form,new FormFieldMapping.Configuration(rules,service,null,null,1),true);
        submissions.act(session,wid,id("changed"),"reprocess",decision((long)review.get("version"),null,false));
        worker.processDue();
        assertThat(detail("changed")).containsEntry("status","COMPLETED");
        UUID newVersion=(UUID)detail("changed").get("mappingVersionId");
        assertThat(newVersion).isNotEqualTo(originalVersion);
        assertThat(query.leadSubmissions(session,wid,original).getFirst()).containsEntry("mappingVersionId",originalVersion);
        assertThat(query.leadSubmissions(session,wid,original).getFirst().get("mappedValues").toString()).doesNotContain("New enquiry");
        verify(graph,times(1)).retrieve(eq("changed"),anyString());
        var different=response("after-change");
        different.put("field_data",List.of(Map.of("name","email","values",List.of("another@example.test"))));
        doReturn(different).when(graph).retrieve(eq("after-change"),anyString());
        completed("after-change");assertThat(detail("after-change")).containsEntry("mappingVersionId",newVersion);
    }

    @Test void ambiguousMatchesRequireVersionedDecisionAndRetainDistinctOpportunities() throws Exception {
        var first=completed("first");UUID contact=(UUID)detail("first").get("contactId");
        leads.insertContact(wid,new LeadService.ContactInput("Other person",null,"example@example.test",null),null);
        deliver("second");worker.processDue();
        var review=detail("second");assertThat(review).containsEntry("status","REVIEW_REQUIRED").containsEntry("failureCategory","AMBIGUOUS_CONTACT");
        assertThat((List<?>)review.get("contactMatches")).hasSize(2);
        var choice=decision((long)review.get("version"),contact,true);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Boolean> resolve=()->{
                try {submissions.act(session,wid,id("second"),"resolve",choice);return true;}
                catch(ApiException stale) {return false;}
            };
            var results=pool.invokeAll(List.of(resolve,resolve));assertThat(List.of(results.get(0).get(),results.get(1).get())).containsExactlyInAnyOrder(true,false);
        }
        worker.processDue();
        assertThat(detail("second")).containsEntry("status","COMPLETED").containsEntry("contactId",contact);
        assertThat(detail("second").get("leadId")).isNotEqualTo(first);
        assertThat(count("lead")).isEqualTo(2);
        assertThat(db.queryForObject("select display_name from contact where id=?",String.class,contact)).isEqualTo("Test Person");
    }

    @Test void workspaceIsolationAndHandoverApplyToOriginalAnswersAndFollowUp() throws Exception {
        UUID lead=completed("handover");
        var a=rep();var b=rep();
        UUID stranger=UUID.fromString(b[2]);
        var cookie=new Cookie(IamService.COOKIE,b[0]);
        String foreign="/api/workspaces/"+stranger+"/facebook/submissions/"+id("handover");
        db.update("update workspace_membership set delegated_permissions=array['MANAGE_SALES','VIEW_SALES_DATA'] where workspace_id=?",stranger);
        http.perform(get(foreign).cookie(cookie)).andExpect(status().isNotFound());
        http.perform(post(foreign+"/retry").cookie(cookie).contentType("application/json").content("{\"version\":0,\"reason\":\"test\"}"))
            .andExpect(status().isNotFound());
        http.perform(get("/api/workspaces/"+wid+"/facebook/submissions/"+id("handover")).cookie(cookie)).andExpect(status().isForbidden());
        leads.assignOwner(session,wid,lead,UUID.fromString(a[1]),0);
        work.addNote(a[0],wid,lead,"Internal handover note");
        work.createTask(a[0],wid,lead,"Review scope","CALL","NORMAL",LocalDateTime.now().plusDays(2),UUID.fromString(a[1]));
        leads.transfer(session,wid,lead,UUID.fromString(b[1]),"Coverage change",false,(long)leads.detail(session,wid,lead).get("version"));
        var source=query.leadSubmissions(b[0],wid,lead).getFirst();
        assertThat(source.get("answers").toString()).contains("Support");assertThat(source.get("attribution").toString()).contains("campaign-24");
        assertThat(work.notes(b[0],wid,lead).getFirst()).containsEntry("body","Internal handover note");
        assertThat(work.leadTasks(b[0],wid,lead).getFirst()).containsEntry("needsReassignment",true);
        assertThatThrownBy(()->query.leadSubmissions(a[0],wid,lead)).isInstanceOf(ApiException.class);
    }

    @Test void reviewerCorrectsMissingAnswerAndSourceRedactionSurvivesReplay() throws Exception {
        var payload=response("missing-email");
        payload.put("field_data",List.of(Map.of("name","phone_number","values",List.of("+27820000042"))));
        doReturn(payload).when(graph).retrieve(eq("missing-email"),anyString());
        deliver("missing-email");worker.processDue();
        var invalid=detail("missing-email");
        assertThat(invalid).containsEntry("status","REVIEW_REQUIRED");
        assertThat(invalid.get("errors").toString()).contains("email");
        assertThat(query.filters(session,wid,true).get("pages").toString()).contains(page);
        var correction=new FacebookSubmissionService.Resolution((long)invalid.get("version"),"Synthetic correction",
            null,false,null,true,service,Map.of("email",List.of("corrected@example.test")));
        UUID id=id("missing-email");
        submissions.act(session,wid,id,"resolve",correction);
        worker.processDue(); var result=detail("missing-email");
        assertThat(result).containsEntry("status","COMPLETED");
        assertThat(result.get("answers").toString()).doesNotContain("corrected");
        assertThat(result.get("mappedValues").toString()).contains("corrected@example.test");
        assertThat(db.queryForObject("select raw_ciphertext from facebook_lead_submission where id=?",String.class,id))
            .startsWith("v1:").doesNotContain("+27820000042");
        db.update("update facebook_lead_submission set retrieved_at=current_timestamp-interval '31 days' where id=?",id);
        submissions.expireRawResponses();
        assertThat(db.queryForObject("select raw_ciphertext is null and answers<>'{}'::jsonb from facebook_lead_submission where id=?",Boolean.class,id)).isTrue();
        submissions.redactAnswers(session,wid,id,new FacebookSubmissionService.PrivacyRequest((long)result.get("version"),"Privacy case TEST-24"));
        assertThat(deliver("missing-email").deduplicated()).isOne();
        var retained=detail("missing-email");
        assertThat(retained).containsEntry("answers",Map.of()).containsEntry("mappedValues",Map.of()).containsEntry("status","COMPLETED");
        assertThat(retained.get("history").toString()).contains("ANSWERS_REDACTED");
        verify(graph,times(1)).retrieve(eq("missing-email"),anyString());
    }

    @Test void distinctSubmissionsReuseKnownContactWithoutOverwritingContactInformation() throws Exception {
        UUID originalContact=leads.insertContact(wid,new LeadService.ContactInput("Existing verified name","Established firm",
            "example@example.test","+27820000042"),null);
        deliver("new-enquiry-a");deliver("new-enquiry-b");
        try (var pool=Executors.newFixedThreadPool(2)) {
            List<Callable<Boolean>> jobs=List.of(()->worker.processOne(id("new-enquiry-a")),()->worker.processOne(id("new-enquiry-b")));
            for(var result:pool.invokeAll(jobs)) assertThat(result.get()).isTrue();
        }
        assertThat(count("lead")).isEqualTo(2);assertThat(count("facebook_lead_submission")).isEqualTo(2);
        assertThat(count("contact")).isOne();
        assertThat(detail("new-enquiry-a")).containsEntry("contactId",originalContact);
        assertThat(detail("new-enquiry-b")).containsEntry("contactId",originalContact);
        assertThat(db.queryForObject("select display_name from contact where id=?",String.class,originalContact)).isEqualTo("Existing verified name");
        assertThat(db.queryForObject("select company_name from contact where id=?",String.class,originalContact)).isEqualTo("Established firm");
    }

    @Test void subsequentTouchCanLinkToExistingOpportunityWithoutChangingItsFirstTouch() throws Exception {
        UUID lead=completed("touch-one");UUID contact=(UUID)detail("touch-one").get("contactId");
        db.update("update lead set enquiry_summary='Identical enquiry' where id=?",lead);
        var rules=new ArrayList<>(config.rules());
        rules.replaceAll(r->r.source().equals("full_name")?new FormFieldMapping.Rule("full_name","lead.enquiry",false,"AUTO",null,Map.of()):r);
        mapping.save(session,wid,form,new FormFieldMapping.Configuration(rules,service,null,null,1),true);
        var another=response("touch-two");
        another.put("campaign_name","Second campaign");
        another.put("field_data",List.of(Map.of("name","full_name","values",List.of("Identical enquiry")),
            Map.of("name","email","values",List.of("example@example.test"))));
        doReturn(another).when(graph).retrieve(eq("touch-two"),anyString());
        deliver("touch-two");worker.processDue();
        var review=detail("touch-two");assertThat(review).containsEntry("failureCategory","SUSPECTED_OPPORTUNITY");
        var selection=new FacebookSubmissionService.Resolution((long)review.get("version"),"Confirmed same opportunity",
            contact,false,lead,false,null,Map.of());
        submissions.act(session,wid,id("touch-two"),"resolve",selection);
        worker.processDue();
        assertThat(query.leadSubmissions(session,wid,lead)).hasSize(2);
        assertThat(leads.detail(session,wid,lead)).containsEntry("campaign","Winter enquiries");
        assertThat(detail("touch-two")).containsEntry("campaignName","Second campaign").containsEntry("leadId",lead);
        assertThat(count("lead")).isOne();
    }

    private String[] rep() {
        String slug=UUID.randomUUID().toString(), email=slug+"@example.test";
        UUID other=(UUID)iam.bootstrap("test-bootstrap","Other","other-"+slug,email,"Rep",PASSWORD).get("workspaceId");
        String token=iam.login(email,PASSWORD).value();
        var invite=iam.invite(session,wid,email,"SALES_REPRESENTATIVE",Set.of(),List.of());
        UUID member=(UUID)iam.accept(token,(String)invite.get("token")).get("membershipId");
        return new String[]{token,member.toString(),other.toString()};
    }
}
