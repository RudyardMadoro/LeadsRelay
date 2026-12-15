package com.leadsrelay.iam;

import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static com.leadsrelay.iam.FormFieldMapping.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@Testcontainers
class FacebookMappingIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
        r.add("app.bootstrap-secret",()->"test-bootstrap");
    }
    @Autowired IamService iam;
    @Autowired FacebookMappingService mappings;
    @Autowired LeadService leads;
    @Autowired JdbcTemplate db;
    private UUID wid, user, form, service;
    private String token;
    private final String password = "correct horse battery staple";
    private final String questions = """
        [{"key":"email","label":"Email","type":"EMAIL","required":true,"options":[]},
         {"key":"tags","label":"Preferences","type":"MULTI_SELECT","required":true,"options":["Morning","Evening"]}]
        """;

    @BeforeEach void setup() {
        String slug = "mapping-" + UUID.randomUUID();
        String email = slug+"@example.test";
        var boot = iam.bootstrap("test-bootstrap","Mapping tests",slug,email,"Mapping admin",password);
        token = iam.login(email,password).value();
        wid = (UUID) boot.get("workspaceId");
        user = (UUID) boot.get("userId");
        service = db.queryForObject("insert into workspace_service(workspace_id,name) values(?,'Consultation') returning id",UUID.class,wid);
        UUID connection = db.queryForObject("""
            insert into integration_connection(workspace_id,provider,app_environment,environment,external_asset_id,display_name,secret_ciphertext)
            values(?,'FACEBOOK_LEAD_ADS','test','SANDBOX',?,'Test Page','fixture') returning id
            """,UUID.class,wid,slug);
        form = db.queryForObject("""
            insert into facebook_instant_form(workspace_id,connection_id,external_form_id,name,provider_status,questions,enabled)
            values(?,?,'form-one','Enquiry','ACTIVE',?::jsonb,true) returning id
            """,UUID.class,wid,connection,questions);
    }
    private FacebookMappingService.CustomField createTags(String label) {
        return mappings.createField(token,wid,new FacebookMappingService.CustomInput(label,FieldType.MULTI_SELECT,List.of("Morning","Evening")));
    }
    private Configuration config(UUID field, int revision) {
        return new Configuration(List.of(new Rule("email","contact.email",true,"EMAIL",null,Map.of()),
            new Rule("tags","custom."+field,true,"CHOICE",null,Map.of())),service,null,null,revision);
    }
    private Map<String,List<String>> answers() {
        return Map.of("email",List.of(" Person@example.test "), "tags",List.of("Morning","Evening"));
    }

    @Test void draftsStayInactiveAndVersionsProtectHistoricalLeads() {
        var field = createTags("Preferences");
        var initial = config(field.id(),0);
        assertThat(mappings.editor(token,wid,form).suggestions().rules().getFirst().destination()).isEqualTo("contact.email");
        assertThat(mappings.validate(token,wid,form,initial).valid()).isTrue();
        var draft = mappings.save(token,wid,form,initial,false);
        assertThat(draft.activeVersionId()).isNull();
        assertThat(mappings.apply(wid,form,answers()).reviewCategory()).isEqualTo("MAPPING_REQUIRED");
        assertThatThrownBy(()->mappings.save(token,wid,form,initial,true)).isInstanceOf(ApiException.class);
        var activated = mappings.save(token,wid,form,draft.configuration(),true);
        var first = mappings.apply(wid,form,answers());
        assertThat(first.versionId()).isEqualTo(activated.activeVersionId());
        assertThat(first.errors()).isEmpty();
        UUID contact = db.queryForObject("""
            insert into contact(workspace_id,display_name,email,normalized_email,created_by)
            values(?,'Sample','person@example.test','person@example.test',?) returning id
            """,UUID.class,wid,user);
        UUID lead = db.queryForObject("""
            insert into lead(workspace_id,contact_id,service_id,title,intake_source,created_by)
            values(?,?,?,'Sample','META',?) returning id
            """,UUID.class,wid,contact,service,user);
        mappings.writeLeadFields(wid,lead,first);
        var replacement = createTags("New preferences");
        mappings.save(token,wid,form,config(replacement.id(),2),true);
        assertThat(leads.leadFields(wid,lead)).singleElement().satisfies(value ->
            assertThat(value).containsEntry("id",field.id()).containsEntry("value",List.of("Morning","Evening")));
        assertThat(mappings.apply(wid,form,answers()).values()).containsKey("custom."+replacement.id());
        assertThat(mappings.history(token,wid,form,0,2)).hasSize(2);
        assertThat(mappings.history(token,wid,form,1,2)).hasSize(1);
        assertThat(mappings.revision(token,wid,form,activated.activeVersionId()).rules().get(1).destination()).isEqualTo("custom."+field.id());
    }

    @Test void changedQuestionSetEntersReviewAndDisabledFormStaysRecoverable() {
        var field = createTags("Options");
        var saved = mappings.save(token,wid,form,config(field.id(),0),true);
        db.update("update facebook_instant_form set questions=questions || ?::jsonb where id=?",
            """
            [{"key":"new_question","label":"New question","type":"CUSTOM","required":true,"options":[]}]
            """,form);
        var stale = mappings.apply(wid,form,answers());
        assertThat(stale.reviewCategory()).isEqualTo("MAPPING_CHANGED");
        assertThat(stale.versionId()).isEqualTo(saved.activeVersionId());
        assertThatThrownBy(()->mappings.save(token,wid,form,saved.configuration(),true)).isInstanceOf(ApiException.class)
            .hasMessageContaining("mandatory");
        db.update("update facebook_instant_form set enabled=false where id=?",form);
        assertThat(mappings.apply(wid,form,answers()).reviewCategory()).isEqualTo("FORM_DISABLED");
    }

    @Test void scopedLookupsRejectForeignFieldsServicesAndInactiveMemberships() {
        String slug = "neighbour-" + UUID.randomUUID(), email = slug+"@example.test";
        var other = iam.bootstrap("test-bootstrap","Other",slug,email,"Other",password);
        UUID otherWid = (UUID)other.get("workspaceId");
        String otherToken = iam.login(email,password).value();
        var foreignField = mappings.createField(otherToken,otherWid,new FacebookMappingService.CustomInput("Other",FieldType.MULTI_SELECT,List.of("Morning","Evening")));
        assertThatThrownBy(()->mappings.editor(otherToken,otherWid,form)).isInstanceOf(ApiException.class);
        assertThat(mappings.validate(token,wid,form,config(foreignField.id(),0)).valid()).isFalse();
        db.update("update workspace_membership set status='SUSPENDED' where workspace_id=?",wid);
        assertThatThrownBy(()->mappings.save(token,wid,form,config(foreignField.id(),0),true)).isInstanceOf(ApiException.class);
    }
}
