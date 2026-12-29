package com.leadsrelay.iam;

import static com.leadsrelay.iam.WorkspaceSettings.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties={"app.reminder-delay-ms=3600000","app.outbound-dispatch-enabled=false","app.webhook-worker-enabled=false"})
class WorkspaceSettingsIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired JdbcTemplate db;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired IamService iam;
    @Autowired WorkspaceSettings settings;
    @Autowired ServiceCatalogue services;
    @Autowired LeadService leads;
    @Autowired WorkService work;
    @Autowired ConfigHistory history;
    private UUID wid,team,pipeline,service;
    private Staff admin,manager,rep,other;
    private static final String URL="/api/workspaces/{wid}/settings";

    record Staff(UUID id,String token) {}
    private UUID insert(String sql,Object... args) {return db.queryForObject(sql,UUID.class,args);}
    private Staff member(UUID workspace,String role) {
        UUID user=insert("insert into app_user(email,display_name,password_hash) values(?,?,'test') returning id",UUID.randomUUID()+"@example.test",role);
        UUID id=insert("""
            insert into workspace_membership(workspace_id,user_id,role) values(?,?,?::workspace_role) returning id
            """,workspace,user,role);
        String token=iam.randomToken();
        db.update("insert into user_session(user_id,token_hash,active_workspace_id,expires_at) values(?,?,?,current_timestamp+interval '1 hour')",
            user,iam.hash(token),workspace);
        return new Staff(id,token);
    }

    @BeforeEach void setup() {
        wid=insert("insert into workspace(name,slug) values('Training',?) returning id",UUID.randomUUID().toString());
        pipeline=insert("select default_pipeline_id from workspace where id=?",wid);
        admin=member(wid,"WORKSPACE_ADMIN");
        manager=member(wid,"SALES_MANAGER");
        rep=member(wid,"SALES_REPRESENTATIVE");
        other=member(wid,"SALES_REPRESENTATIVE");
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where id=?",admin.id);
        team=insert("insert into team(workspace_id,name) values(?,'Admissions') returning id",wid);
        iam.assignTeam(admin.token,wid,team,rep.id,false);
        iam.assignTeam(admin.token,wid,team,manager.id,true);
        service=(UUID)leads.createService(admin.token,wid,"Cloud computing").get("id");
    }

    private General general(long version,UUID queue,boolean claim,List<Policy> reminders) {
        return new General("Cloud training","Africa/Harare","USD",pipeline,queue,team,true,claim,"REOPEN",
            Set.of("WHATSAPP","INSTAGRAM"),version,reminders);
    }
    private Map<String,Object> intake(String key) {
        return leads.create(admin.token,wid,new LeadService.Create(null,new LeadService.ContactInput("Learner",null,"a@example.test",null),
            service,"Cloud course",null,null,null),key);
    }

    @Test void workspaceApiUsesRoleIsolationOptimisticVersionsAndValidZones() throws Exception {
        var cookie=new Cookie(IamService.COOKIE,admin.token);
        http.perform(get(URL,wid).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.automaticRouting").value(false))
            .andExpect(jsonPath("$.manualClaiming").value(true)).andExpect(jsonPath("$.pipelines[0].name").value("Sales"));
        String payload=json.writeValueAsString(general(0,team,true,List.of()));
        http.perform(post(URL,wid).cookie(new Cookie(IamService.COOKIE,rep.token)).contentType("application/json").content(payload))
            .andExpect(status().isForbidden());
        http.perform(post(URL,wid).cookie(cookie).contentType("application/json").content(payload.replace("Africa/Harare","Unknown/Zone")))
            .andExpect(status().isBadRequest());
        http.perform(post(URL,wid).cookie(cookie).contentType("application/json").content(payload))
            .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.timezone").value("Africa/Harare"));
        http.perform(post(URL,wid).cookie(cookie).contentType("application/json").content(payload)).andExpect(status().isConflict());
        assertThat(history.history(admin.token,wid,0)).anySatisfy(h->assertThat(h).containsEntry("type","workspace"));
        UUID foreign=insert("insert into workspace(name,slug) values('Other',?) returning id",UUID.randomUUID().toString());
        UUID queue=insert("insert into team(workspace_id,name) values(?,'Other') returning id",foreign);
        assertThatThrownBy(()->settings.get(admin.token,foreign)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->settings.save(admin.token,wid,general(1,queue,true,List.of()))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->history.history(manager.token,wid,0)).isInstanceOf(ApiException.class);
    }

    @Test void availabilityIsScopedAndDoesNotRevokeAnActiveAssignment() {
        UUID id=(UUID)intake("preserved").get("id");
        leads.assignOwner(admin.token,wid,id,rep.id,0);
        var pause=new Availability(rep.id,true,Instant.now().plusSeconds(3600),"Personal appointment",0L);
        settings.availability(manager.token,wid,pause);
        assertThat(leads.detail(rep.token,wid,id)).containsEntry("title","Cloud course");
        assertThat(history.history(admin.token,wid,0).toString()).doesNotContain("Personal appointment");
        assertThatThrownBy(()->settings.availability(manager.token,wid,pause)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->settings.availability(manager.token,wid,new Availability(other.id,true,null,null,0L)))
            .isInstanceOf(ApiException.class);
        assertThatThrownBy(()->settings.availability(rep.token,wid,pause)).isInstanceOf(ApiException.class);
        settings.availability(manager.token,wid,new Availability(rep.id,false,null,null,1L));
    }

    @Test void serviceTeamEligibilityAndHistoricalReferencesSurviveRenameAndDeactivation() {
        UUID id=(UUID)intake("retain").get("id");
        var edit=new ServiceCatalogue.Item(service,"Cloud admissions","Cloud course",true,pipeline,Set.of(team),Set.of(),1L);
        assertThat(services.save(admin.token,wid,edit).getFirst()).containsEntry("leads",1L).containsEntry("version",2L);
        assertThatThrownBy(()->services.save(admin.token,wid,edit)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->leads.claim(other.token,wid,id,0)).isInstanceOf(ApiException.class);
        leads.claim(rep.token,wid,id,0);
        leads.deactivateService(admin.token,wid,service);
        assertThat(leads.detail(rep.token,wid,id).get("service").toString()).contains("Cloud admissions","active=false");
        assertThatThrownBy(()->intake("rejected")).isInstanceOf(ApiException.class);
    }

    @Test void duplicateSchedulersReconfigurationAndClaimOnlyNotifyOncePerPolicyRevision() throws Exception {
        var policy=new Policy(UUID.randomUUID(),"UNASSIGNED",15,"MANAGERS",team,null,true);
        settings.save(admin.token,wid,general(0,team,false,List.of(policy)));
        var lead=intake("course-request");
        UUID id=(UUID)lead.get("id");
        assertThat(intake("course-request").get("id")).isEqualTo(id);
        assertThat(leads.unassigned(manager.token,wid,"Cloud",service,0,20,team,"MANUAL","No matching",0,false))
            .containsEntry("total",1L);
        assertThatThrownBy(()->leads.claim(rep.token,wid,id,(Long)lead.get("version"))).isInstanceOf(ApiException.class);
        assertThat(work.process(wid,Instant.now().plusSeconds(300))).isZero();
        Instant late=Instant.now().plusSeconds(960);
        try(var pool=Executors.newFixedThreadPool(3)) {
            for(var result:pool.invokeAll(Collections.nCopies(3,(Callable<Integer>)()->work.process(wid,late)))) result.get();
        }
        assertThat(work.reminders(manager.token,wid)).hasSize(1);
        settings.save(admin.token,wid,general(1,team,true,List.of(policy)));
        assertThat(work.process(wid,late)).isZero();
        var change=new Policy(policy.id(),"UNASSIGNED",30,"MANAGERS",team,null,true);
        settings.save(admin.token,wid,general(2,team,true,List.of(change)));
        assertThat(work.reminders(manager.token,wid)).isEmpty();
        work.process(wid,late.plusSeconds(1200));
        assertThat(work.reminders(manager.token,wid)).hasSize(1);
        leads.claim(rep.token,wid,id,(Long)lead.get("version"));
        assertThat(work.reminders(manager.token,wid)).isEmpty();
        assertThat(work.process(wid,late.plusSeconds(3600))).isZero();
        iam.membershipState(admin.token,wid,rep.id,true,"Suspended");
        assertThat(work.reminders(manager.token,wid)).isEmpty();
        work.process(wid,late.plusSeconds(3600));
        assertThat(work.reminders(manager.token,wid)).hasSize(1);
    }

    @Test void formerOwnersAndRemovedTeamMembersKeepOnlyCurrentGrants() {
        var policy=new Policy(UUID.randomUUID(),"FIRST_RESPONSE",15,"OWNER",null,null,true);
        settings.save(admin.token,wid,general(0,null,true,List.of(policy)));
        var lead=intake("course-owner");
        UUID id=(UUID)lead.get("id");
        var assigned=leads.assignOwner(admin.token,wid,id,rep.id,(Long)lead.get("version"));
        work.process(wid,Instant.now().plusSeconds(3600));
        assertThat(work.reminders(rep.token,wid)).extracting(r->r.get("trigger")).contains("FIRST_RESPONSE");
        leads.transfer(admin.token,wid,id,other.id,"Handover",true,(Long)assigned.get("version"));
        iam.removeTeamMember(admin.token,wid,team,rep.id,false);
        assertThatThrownBy(()->settings.availability(manager.token,wid,new Availability(rep.id,true,null,null,0L)))
            .isInstanceOf(ApiException.class);
        assertThat(leads.detail(rep.token,wid,id)).containsEntry("title","Cloud course");
        assertThat(work.reminders(rep.token,wid)).isEmpty();
        work.process(wid,Instant.now().plusSeconds(3600));
        assertThat(work.reminders(other.token,wid)).extracting(r->r.get("trigger")).contains("FIRST_RESPONSE");
    }
}
