package com.leadsrelay.iam;

import static com.leadsrelay.iam.FormFieldMapping.FieldType.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.leadsrelay.iam.LeadFields.Field;
import com.leadsrelay.iam.PipelineConfiguration.Pipeline;
import com.leadsrelay.iam.PipelineService.Stage;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
class PipelineConfigurationIntegrationTests {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username",POSTGRES::getUsername);
        r.add("spring.datasource.password",POSTGRES::getPassword);
        r.add("app.bootstrap-secret",()->"test-bootstrap");
    }

    @Autowired JdbcTemplate db;
    @Autowired IamService iam;
    @Autowired LeadFields fields;
    @Autowired LeadService leads;
    @Autowired PipelineService pipeline;
    @Autowired PipelineConfiguration config;
    private UUID wid,service;
    private String token;

    @BeforeEach
    void workspace() {
        String key=UUID.randomUUID().toString();
        String email=key+"@example.test";
        String password="correct horse battery staple";
        wid=(UUID)iam.bootstrap("test-bootstrap","Sales "+key,key,email,"Owner",password).get("workspaceId");
        token=iam.login(email,password).value();
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",wid);
        service=(UUID)leads.createService(token,wid,"Renovations").get("id");
    }

    private Stage stage(Pipeline p,String category) {
        return p.stages().stream().filter(s->s.category().equals(category)).findFirst().orElseThrow();
    }
    private Pipeline original() {
        var schema=config.schema(token,wid);
        return schema.pipelines().stream().filter(p->p.id().equals(schema.defaultPipelineId())).findFirst().orElseThrow();
    }
    private Map<String,Object> create(Map<UUID,Object> values) {
        return leads.create(token,wid,new LeadService.Create(null,new LeadService.ContactInput("Customer",null,"test@example.test",null),
            service,"Enquiry",null,null,null,null,null,values),null);
    }
    private Field field(String key, FormFieldMapping.FieldType type, boolean required,List<UUID> stageIds) {
        return fields.save(token,wid,new Field(null,0,key,key,"",type,List.of(),null,required,0,false,
            List.of(service),stageIds,type==NUMBER?BigDecimal.ZERO:null,type==NUMBER?BigDecimal.valueOf(1000000):null,null));
    }
    private Field revise(Field field,String label,FormFieldMapping.FieldType type,boolean archived) {
        return fields.save(token,wid,new Field(field.id(),field.version(),field.key(),label,"",type,List.of(),null,
            false,0,archived,List.of(),List.of(),null,null,null));
    }

    @Test
    void editableLabelsAndArchivesPreserveTypedHistoryAndSearch() {
        var location=field("location",SHORT_TEXT,false,List.of());
        UUID id=(UUID)create(Map.of(location.id(),"Harare")).get("id");
        assertThatThrownBy(()->revise(location,"Budget",NUMBER,false)).isInstanceOf(ApiException.class);
        var renamed=revise(location,"Property location",SHORT_TEXT,false);
        assertThatThrownBy(()->revise(location,"Stale edit",SHORT_TEXT,false)).isInstanceOf(ApiException.class);
        assertThat(leads.list(token,wid,"Harare",null,null,null,null,0,10)).containsEntry("total",1L);
        var filter=new LeadService.LeadFilter(null,null,location.id(),"HARARE");
        assertThat(leads.scopedList(token,wid,null,null,null,null,null,0,10,false,null,null,null,null,filter))
            .containsEntry("total",1L);
        revise(renamed,"Property location",SHORT_TEXT,true);
        assertThat(leads.detail(token,wid,id).get("customFields").toString()).contains("Harare","Property location");
        assertThatThrownBy(()->leads.editFields(token,wid,id,0,Map.of(location.id(),"Test"))).isInstanceOf(ApiException.class);
        assertThat(create(Map.of()).get("customFields")).isEqualTo(List.of());
    }

    @Test
    void requiredDateBlocksManualIntakeButPreservesInboundAndCanBeCorrected() {
        var visit=field("site_visit",DATE,true,List.of());
        assertThatThrownBy(()->create(Map.of())).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->create(Map.of(visit.id(),"2027-02-30"))).isInstanceOf(ApiException.class);
        UUID contact=leads.insertContact(wid,new LeadService.ContactInput("Inbound",null,"in@example.test",null),null);
        UUID lead=leads.insertOpportunity(wid,contact,new LeadService.Create(contact,null,service,"Received",null,null,null),"META",null);
        pipeline.finishInbound(wid,lead);
        assertThat(leads.detail(token,wid,lead)).containsEntry("reviewRequired",true).containsEntry("missingFields",List.of("site_visit"));
        assertThatThrownBy(()->leads.move(token,wid,lead,"CONTACTED",null,0)).isInstanceOf(ApiException.class);
        var edited=leads.editFields(token,wid,lead,0,Map.of(visit.id(),"2027-03-01"));
        assertThat(edited).containsEntry("reviewRequired",false).containsEntry("version",1L);
        assertThat(leads.move(token,wid,lead,"CONTACTED",null,1)).containsEntry("status","CONTACTED");
    }

    @Test
    void qualificationChecksLaterFieldsAndSupportsIndependentServiceDefaults() {
        var first=original();
        config.save(token,wid,new Pipeline(null,0,"Consultations",false,"REOPEN",List.of("Timing"),first.stages(),Map.of()));
        var copy=config.schema(token,wid).pipelines().stream().filter(p->p.name().equals("Consultations")).findFirst().orElseThrow();
        assertThat(stage(first,"NEW").id()).isNotEqualTo(stage(copy,"NEW").id());
        db.update("update workspace_service set default_pipeline_id=? where workspace_id=? and id=?",copy.id(),wid,service);
        var budget=field("budget",NUMBER,true,List.of(stage(copy,"QUALIFIED").id()));
        assertThatThrownBy(()->create(Map.of(budget.id(),-1))).isInstanceOf(ApiException.class);
        var lead=create(Map.of());
        UUID id=(UUID)lead.get("id");
        assertThat(lead).containsEntry("pipelineId",copy.id());
        assertThatThrownBy(()->leads.move(token,wid,id,stage(first,"CONTACTED").id().toString(),null,0)).isInstanceOf(ApiException.class);
        leads.move(token,wid,id,stage(copy,"CONTACTED").id().toString(),null,0);
        assertThatThrownBy(()->leads.move(token,wid,id,"QUALIFIED","OK",1)).isInstanceOf(ApiException.class);
        leads.editFields(token,wid,id,1,Map.of(budget.id(),66000));
        leads.move(token,wid,id,"QUALIFIED","OK",2);
        assertThatThrownBy(()->leads.lose(token,wid,id,"Other",3)).isInstanceOf(ApiException.class);
        leads.lose(token,wid,id,"Timing",3);
        assertThat(pipeline.inboundMessage(wid,id)).isEqualTo("REOPEN");
        assertThat(leads.detail(token,wid,id)).containsEntry("status","QUALIFIED").containsEntry("version",5L);
        assertThat(leads.timeline(token,wid,id,0,50).toString()).contains("LEAD_REOPENED","Timing","previousOutcome");
    }

    @Test
    void retiringAnOccupiedStageRequiresAnExplicitMappingAndRecordsTheOldLabel() {
        var before=original();
        UUID id=(UUID)create(Map.of()).get("id");
        leads.move(token,wid,id,"CONTACTED",null,0);
        UUID old=stage(before,"CONTACTED").id(), replacement=stage(before,"NEW").id();
        var changes=new ArrayList<Stage>();
        for(Stage s:before.stages()) {
            var to=new ArrayList<>(s.allowedTransitions());
            if(to.remove(old)) to.add(s.id().equals(replacement)?stage(before,"QUALIFIED").id():replacement);
            changes.add(new Stage(s.id(),s.name(),s.colour(),s.category(),s.qualificationRequired(),s.requiredFieldIds(),to,s.id().equals(old)));
        }
        var invalid=new Pipeline(before.id(),before.version(),before.name(),false,"INHERIT",List.of(),changes,Map.of());
        assertThatThrownBy(()->config.save(token,wid,invalid)).isInstanceOf(ApiException.class).hasMessageContaining("replacement");
        assertThat(leads.detail(token,wid,id)).containsEntry("stageId",old);
        var revised=new Pipeline(before.id(),before.version(),before.name(),false,"INHERIT",List.of(),changes,Map.of(old,replacement));
        config.save(token,wid,revised);
        assertThat(leads.detail(token,wid,id)).containsEntry("stageId",replacement).containsEntry("version",2L);
        assertThat(leads.timeline(token,wid,id,0,50).toString()).contains("Stage retired","Contacted",old.toString());
        assertThatThrownBy(()->config.save(token,wid,revised)).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsForeignReferencesAndInvalidGraphsAndKeepsConfiguredRequirements() {
        var first=original();
        var field=field("location",SHORT_TEXT,false,List.of());
        assertThatThrownBy(()->field("foreign",DATE,false,List.of(UUID.randomUUID()))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->config.save(token,wid,new Pipeline(null,0,"Broken",false,"INHERIT",List.of(),
            List.of(stage(first,"NEW")),Map.of()))).isInstanceOf(ApiException.class);
        var revised=first.stages().stream().map(s->s.category().equals("QUALIFIED")?
            new Stage(s.id(),"Site visited",s.colour(),s.category(),false,List.of(field.id()),s.allowedTransitions(),false):s).toList();
        config.save(token,wid,new Pipeline(first.id(),first.version(),"Revised",false,"INHERIT",List.of(),revised,Map.of()));
        assertThatThrownBy(()->revise(field,"Location",SHORT_TEXT,true)).isInstanceOf(ApiException.class);
        UUID lead=(UUID)create(Map.of()).get("id");
        leads.move(token,wid,lead,"CONTACTED",null,0);
        assertThatThrownBy(()->leads.move(token,wid,lead,"QUALIFIED",null,1)).isInstanceOf(ApiException.class);
        leads.editFields(token,wid,lead,1,Map.of(field.id(),"Harare"));
        assertThat(leads.move(token,wid,lead,"QUALIFIED",null,2)).containsEntry("stageName","Site visited");
    }
}
