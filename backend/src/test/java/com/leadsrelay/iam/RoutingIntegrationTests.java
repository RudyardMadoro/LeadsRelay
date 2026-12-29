package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;
import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.node.TextNode;
import com.leadsrelay.LeadsRelayApplication;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties={"app.webhook-worker-enabled=false","app.outbound-dispatch-enabled=false"})
class RoutingIntegrationTests {
    @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);
        r.add("spring.datasource.username",DB::getUsername);
        r.add("spring.datasource.password",DB::getPassword);
    }

    @Autowired JdbcTemplate db;
    @Autowired IamService iam;
    @Autowired RoutingService router;
    @Autowired RoutingCatalog catalog;
    @Autowired LeadService leads;
    @Autowired TransactionTemplate tx;
    UUID wid,service,contact,team,fallback,a,b,c;
    String token;

    @BeforeEach void setup() {
        wid=workspace("Property services");
        token=session(member(wid,"Operator","WORKSPACE_ADMIN"));
        db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",wid);
        service=id("insert into workspace_service(workspace_id,name) values(?,'Renovations') returning id",wid);
        team=id("insert into team(workspace_id,name) values(?,'Harare Renovations') returning id",wid);
        fallback=id("insert into team(workspace_id,name) values(?,'General enquiries') returning id",wid);
        contact=id("insert into contact(workspace_id,display_name,email,city) values(?,'Alice','alice@example.test','Harare') returning id",wid);
        var reps=new ArrayList<UUID>();
        for (String name:List.of("Sarah","Joe","Alex")) {
            UUID rep=member(wid,name,"SALES_REPRESENTATIVE");
            db.update("insert into team_member(workspace_id,team_id,membership_id) values(?,?,?)",wid,team,rep);
            reps.add(rep);
        }
        reps.sort(Comparator.comparing(UUID::toString));
        a=reps.getFirst(); b=reps.get(1); c=reps.getLast();
    }

    private UUID id(String sql,Object... params) { return db.queryForObject(sql,UUID.class,params); }
    private UUID workspace(String name) {
        return id("insert into workspace(name,slug,automatic_routing) values(?,?,true) returning id",name,UUID.randomUUID().toString());
    }
    private UUID member(UUID workspace,String name,String role) {
        UUID uid=id("insert into app_user(email,display_name,password_hash) values(?,?,'fixture') returning id",
            UUID.randomUUID()+"@example.test",name);
        return id("insert into workspace_membership(workspace_id,user_id,role) values(?,?,?::workspace_role) returning id",workspace,uid,role);
    }
    private String session(UUID member) {
        String key=iam.randomToken();
        db.update("""
            insert into user_session(user_id,token_hash,active_workspace_id,expires_at)
            select user_id,?,workspace_id,current_timestamp+interval '1 hour' from workspace_membership where id=?
            """,iam.hash(key),member);
        return key;
    }
    private UUID capture() {
        return id("""
            insert into lead(workspace_id,service_id,contact_id,title,intake_source,intake_channel)
            values(?,?,?,'Enquiry','META','WHATSAPP') returning id
            """,wid,service,contact);
    }
    private UUID route() {
        UUID lead=capture();
        router.intake(wid,lead,lead.toString());
        return lead;
    }
    private UUID owner(UUID lead) {
        return id("select (select membership_id from lead_assignment where lead_id=? and assignment_role='PRIMARY' and ended_at is null)",lead);
    }
    private String outcome(UUID lead) {
        return db.queryForObject("select outcome from routing_decision where lead_id=? order by occurred_at desc limit 1",String.class,lead);
    }
    private int count(String table) {
        return db.queryForObject("select count(*) from "+table+" where workspace_id=?",Integer.class,wid);
    }
    private long turns() {
        return db.queryForObject("select coalesce(sum(turns),0) from routing_rotation where workspace_id=?",Long.class,wid);
    }
    private Rule rule(String name,int priority,Strategy action,UUID rep,UUID group,Condition... conditions) {
        return new Rule(null,0,name,null,priority,true,false,Mode.ALL,List.of(conditions),action,group,rep,List.of(),fallback,
            null,null,null,null);
    }
    private Rule rotate() {
        return catalog.save(token,wid,rule("Renovation enquiries",1,Strategy.ROUND_ROBIN,null,team,
            new Condition("service",Operator.EQUALS,List.of(service.toString())),new Condition("city",Operator.EQUALS,List.of("Harare"))));
    }

    @Test void ninetyConcurrentIntakesAreFairAcrossInstancesAndReplaysAndRestart() throws Exception {
        rotate();
        var ids=new ArrayList<UUID>();
        try (var second=new SpringApplicationBuilder(LeadsRelayApplication.class).run(
                "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--logging.level.root=WARN",
                "--spring.datasource.url="+DB.getJdbcUrl(),"--spring.datasource.username="+DB.getUsername(),
                "--spring.datasource.password="+DB.getPassword(),"--app.webhook-worker-enabled=false",
                "--app.demo-seed-enabled=false","--app.outbound-dispatch-enabled=false");
             var executor=Executors.newFixedThreadPool(12)) {
            var other=second.getBean(RoutingService.class);
            var otherTx=second.getBean(TransactionTemplate.class);
            var otherDb=second.getBean(JdbcTemplate.class);
            List<Future<UUID>> created=new ArrayList<>();
            for (int i=0;i<90;i++) {
                boolean local=i%2==0;
                created.add(executor.submit(()->(local?tx:otherTx).execute(status->{
                    UUID lead=(local?db:otherDb).queryForObject("""
                        insert into lead(workspace_id,service_id,contact_id,title,intake_source,intake_channel)
                        values(?,?,?,'Concurrent enquiry','META','INSTAGRAM') returning id
                        """,UUID.class,wid,service,contact);
                    (local?router:other).intake(wid,lead,lead.toString());
                    return lead;
                })));
            }
            for (var future:created) ids.add(future.get(60,TimeUnit.SECONDS));
            List<Future<?>> replay=new ArrayList<>();
            for (UUID lead:ids) replay.add(executor.submit(()->other.intake(wid,lead,lead.toString())));
            for (var future:replay) future.get(60,TimeUnit.SECONDS);
        }
        assertThat(db.queryForList("""
            select count(*) from lead_assignment where workspace_id=? and ended_at is null group by membership_id
            """,Integer.class,wid)).containsExactly(30,30,30);
        assertThat(count("routing_decision")).isEqualTo(90);
        assertThat(turns()).isEqualTo(90);
        assertThat(owner(route())).isEqualTo(a);
        // A fresh application process reads the persisted cursor, even after a prior instance stopped.
        try (var fresh=new SpringApplicationBuilder(LeadsRelayApplication.class).run(
                "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--logging.level.root=WARN",
                "--spring.datasource.url="+DB.getJdbcUrl(),"--spring.datasource.username="+DB.getUsername(),
                "--spring.datasource.password="+DB.getPassword(),"--app.webhook-worker-enabled=false",
                "--app.demo-seed-enabled=false","--app.outbound-dispatch-enabled=false")) {
            UUID lead=capture();
            fresh.getBean(RoutingService.class).intake(wid,lead,lead.toString());
            assertThat(owner(lead)).isEqualTo(b);
        }
    }

    @Test void joiningLeavingPausingAndRestoringKeepStableRotationWithoutTouchingOldAssignments() {
        rotate();
        UUID first=route();
        assertThat(owner(first)).isEqualTo(a);
        db.update("update workspace_membership set routing_paused=true where id=?",b);
        assertThat(owner(route())).isEqualTo(c);
        assertThat(owner(route())).isEqualTo(a);
        db.update("update workspace_membership set unavailable_until=current_timestamp-interval '1 hour' where id=?",b);
        assertThat(owner(route())).isEqualTo(b);
        db.update("delete from team_member where membership_id=?",c);
        assertThat(owner(route())).isEqualTo(a);
        db.update("insert into team_member(workspace_id,team_id,membership_id) values(?,?,?)",wid,team,c);
        db.update("update workspace_membership set status='SUSPENDED' where id=?",b);
        assertThat(owner(route())).isEqualTo(c);
        db.update("update workspace_membership set routing_paused=true,unavailable_until=null where workspace_id=?",wid);
        UUID blocked=route();
        assertThat(outcome(blocked)).isEqualTo("FALLBACK");
        assertThat(id("select queue_team_id from lead where id=?",blocked)).isEqualTo(fallback);
        db.update("delete from team_member where team_id=?",team);
        assertThat(outcome(route())).isEqualTo("FALLBACK");
        assertThat(turns()).isEqualTo(6);
        assertThat(owner(first)).isEqualTo(a);
    }

    @Test void previewAndProductionShareFirstMatchNoFallThroughAndImmutableRevisions() {
        Rule first=catalog.save(token,wid,rule("First",1,Strategy.DIRECT,a,null));
        Rule second=catalog.save(token,wid,rule("Second",2,Strategy.DIRECT,b,null));
        db.update("update workspace_membership set routing_paused=true where id=?",a);
        var plan=router.preview(token,wid,Map.of(),null);
        assertThat(plan.matchedRule()).isEqualTo("First");
        assertThat(plan.eligible()).isEmpty();
        assertThat(plan.fallback()).isTrue();
        assertThat(plan.target()).isEqualTo("General enquiries");
        assertThat(plan.reason()).isEqualTo("Representative unavailable");
        assertThat(plan.evaluated()).hasSize(1);
        UUID lead=route();
        assertThat(owner(lead)).isNull();
        assertThat(outcome(lead)).isEqualTo("FALLBACK");
        db.update("update workspace_membership set status='SUSPENDED' where id=?",a);
        assertThat(router.preview(token,wid,Map.of(),null).reason()).isEqualTo("Representative suspended");
        var order=List.of(new Version(second.id(),1),new Version(first.id(),1));
        var ordered=catalog.reorder(token,wid,order);
        assertThatThrownBy(()->catalog.reorder(token,wid,order)).isInstanceOf(ApiException.class);
        assertThat(owner(route())).isEqualTo(b);
        catalog.save(token,wid,ordered.getFirst().deactivate(false));
        assertThat(outcome(route())).isEqualTo("FALLBACK");
        catalog.save(token,wid,ordered.getLast().deactivate(true));
        assertThat(catalog.versions(token,wid,first.id())).extracting(Rule::version).containsExactly(3L,2L,1L);
        assertThat(db.queryForObject("select summary from routing_decision where lead_id=?",String.class,lead)).contains("First rule v1");
        assertThat(owner(lead)).isNull();
    }

    @Test void unsavedPreviewWithCustomBudgetAndMissingCityIsReadOnly() {
        UUID field=id("insert into workspace_custom_field(workspace_id,label,field_type) values(?,'Estimated budget','NUMBER') returning id",wid);
        var budget=new Condition("custom:"+field,Operator.GT,List.of("50000"));
        var city=new Condition("city",Operator.EQUALS,List.of("Harare"));
        Rule draft=new Rule(null,0,"Senior enquiries",null,1,false,false,Mode.ANY,List.of(city,budget),
            Strategy.ROUND_ROBIN,null,null,List.of(a,b),fallback,null,null,null,null);
        var predicted=router.preview(token,wid,Map.of("custom:"+field,TextNode.valueOf("50001")),draft);
        assertThat(predicted.matchedRule()).isEqualTo("Senior enquiries");
        assertThat(predicted.evaluated().getFirst().conditions()).extracting(Check::matched).containsExactly(false,true);
        assertThat(predicted.eligible()).hasSize(2);
        assertThat(router.preview(token,wid,Map.of(),draft).reason()).isEqualTo("Missing routing information");
        for (String table:List.of("lead","lead_assignment","routing_rule","routing_rotation","routing_decision","in_app_reminder"))
            assertThat(count(table)).isZero();
        catalog.save(token,wid,rule("Budget",1,Strategy.DIRECT,c,null,budget));
        UUID actual=capture();
        db.update("insert into lead_custom_field_value values(?,?,?,'60000')",wid,actual,field);
        router.intake(wid,actual,"mapped-submission");
        assertThat(owner(actual)).isEqualTo(c);
    }

    @Test void manualOwnerWinsAndOnlyConfirmedVersionedRerouteCanReplaceIt() {
        catalog.save(token,wid,rule("Handover",1,Strategy.DIRECT,b,null));
        var input=new LeadService.Create(contact,null,service,"Manual",null,null,null,a);
        UUID lead=(UUID)leads.create(token,wid,input,"same-request").get("id");
        leads.create(token,wid,input,"same-request");
        assertThat(owner(lead)).isEqualTo(a);
        assertThat(outcome(lead)).isEqualTo("PRESERVED");
        assertThatThrownBy(()->router.reroute(token,wid,lead,0L,"",true)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->router.reroute(token,wid,lead,0L,"Coverage",false)).isInstanceOf(ApiException.class);
        router.reroute(token,wid,lead,0L,"Coverage",true);
        assertThatThrownBy(()->router.reroute(token,wid,lead,0L,"Coverage",true)).isInstanceOf(ApiException.class);
        assertThat(owner(lead)).isEqualTo(b);
        assertThat(db.queryForMap("select previous_owner_id,reroute_reason from routing_decision where lead_id=? and trigger_type='REROUTE'",lead))
            .containsEntry("previous_owner_id",a).containsEntry("reroute_reason","Coverage");
        assertThat(count("routing_decision")).isEqualTo(2);
    }

    @Test void queueMatchingClaimAndDefaultIntakeAreScoped() {
        db.update("update workspace set intake_team_id=? where id=?",fallback,wid);
        UUID unmatched=route();
        assertThat(id("select queue_team_id from lead where id=?",unmatched)).isEqualTo(fallback);
        assertThat(db.queryForObject("select unassigned_reason from lead where id=?",String.class,unmatched)).isEqualTo("No matching rule");
        catalog.save(token,wid,rule("Kitchen",1,Strategy.TEAM_QUEUE,null,team));
        UUID lead=route();
        assertThat(id("select queue_team_id from lead where id=?",lead)).isEqualTo(team);
        leads.claim(session(a),wid,lead,1);
        router.intake(wid,lead,"retry");
        assertThat(owner(lead)).isEqualTo(a);
        assertThat(count("routing_decision")).isEqualTo(2);
    }

    @Test void isolatedWorkspacesRejectForeignTargetsInputsVersionsAndUnauthorizedUsers() {
        var property=rotate();
        UUID school=workspace("Training provider");
        UUID trainer=member(school,"Trainer","SALES_REPRESENTATIVE");
        UUID admissions=id("insert into team(workspace_id,name) values(?,'Cloud admissions') returning id",school);
        UUID course=id("insert into workspace_service(workspace_id,name) values(?,'Cloud computing') returning id",school);
        var schoolToken=session(member(school,"School administrator","WORKSPACE_ADMIN"));
        var foreign=rule("Cross-workspace",2,Strategy.DIRECT,trainer,null);
        assertThatThrownBy(()->catalog.save(token,wid,foreign)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->router.preview(token,wid,Map.of(),foreign)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->router.preview(token,wid,Map.of("service",TextNode.valueOf(course.toString())),null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->router.preview(token,wid,Map.of("page",TextNode.valueOf("foreign")),null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->catalog.versions(schoolToken,school,property.id())).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->catalog.rules(token,school)).isInstanceOf(ApiException.class);
        String rep=session(a);
        assertThatThrownBy(()->catalog.save(rep,wid,property)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->router.preview(rep,wid,Map.of(),null)).isInstanceOf(ApiException.class);
        db.update("insert into team_member(workspace_id,team_id,membership_id) values(?,?,?)",school,admissions,trainer);
        catalog.save(schoolToken,school,new Rule(null,0,"Cloud applications",null,1,true,false,Mode.ALL,
            List.of(new Condition("service",Operator.EQUALS,List.of(course.toString()))),Strategy.TEAM_QUEUE,
            admissions,null,List.of(),null,null,null,null,null));
        assertThat(router.preview(schoolToken,school,Map.of("service",TextNode.valueOf(course.toString())),null).target())
            .isEqualTo("Cloud admissions");
        assertThat(owner(route())).isEqualTo(a);
    }

    @Test void failedWriteRetainsTheLeadAndRetriesWithoutConsumingATurn() {
        rotate();
        UUID failed=capture();
        db.execute("""
            create function reject_test_routing_assignment() returns trigger language plpgsql as $$
            begin if new.outcome='ASSIGNED' then raise exception 'test failure'; end if; return new; end $$
            """);
        db.execute("create trigger reject_test_routing before insert on routing_decision for each row execute function reject_test_routing_assignment()");
        try { router.intake(wid,failed,"retry-event"); }
        finally {
            db.execute("drop trigger reject_test_routing on routing_decision");
            db.execute("drop function reject_test_routing_assignment()");
        }
        assertThat(outcome(failed)).isEqualTo("FAILED");
        assertThat(turns()).isZero();
        assertThat(count("lead_assignment")).isZero();
        assertThat(count("in_app_reminder")).isZero();
        db.update("update routing_retry set due_at=clock_timestamp() where workspace_id=?",wid);
        assertThat(router.retryNext()).isTrue();
        assertThat(router.retryNext()).isFalse();
        assertThat(owner(failed)).isEqualTo(a);
        assertThat(turns()).isEqualTo(1);
        tx.executeWithoutResult(status->{route();status.setRollbackOnly();});
        assertThat(turns()).isEqualTo(1);
        assertThat(owner(route())).isEqualTo(b);
    }

    @Test void concurrentRuleEditsRejectTheStaleRevisionAndClaimRacesHaveOneWinner() throws Exception {
        Rule old=rotate();
        try (var pool=Executors.newFixedThreadPool(2)) {
            var gate=new CountDownLatch(1);
            Callable<Boolean> save=()->{
                gate.await();
                try { catalog.save(token,wid,old); return true; }
                catch (ApiException e) { assertThat(e.code()).isEqualTo("STALE_VERSION"); return false; }
            };
            var first=pool.submit(save); var second=pool.submit(save); gate.countDown();
            assertThat(List.of(first.get(),second.get())).containsExactlyInAnyOrder(true,false);
            UUID lead=capture();
            String claimant=session(b);
            var race=new CountDownLatch(1);
            var intake=pool.submit(()->{race.await();router.intake(wid,lead,"claim race");return true;});
            var claim=pool.submit(()->{race.await();try{leads.claim(claimant,wid,lead,0);return true;}catch(ApiException e){return false;}});
            race.countDown();
            intake.get();
            boolean claimed=claim.get();
            assertThat(owner(lead)).isEqualTo(claimed?b:a);
            assertThat(turns()).isEqualTo(claimed?0:1);
            assertThat(count("lead_assignment")).isOne();
        }
    }
}
