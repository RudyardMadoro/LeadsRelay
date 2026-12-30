package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@Testcontainers @SpringBootTest(properties={"app.demo-seed-enabled=true","app.outbound-dispatch-enabled=false"})
class ReportingIntegrationTests {
 @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
 @DynamicPropertySource static void props(DynamicPropertyRegistry r){
    r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);
    r.add("spring.datasource.password",DB::getPassword);
 }
 @Autowired org.springframework.test.web.servlet.MockMvc http;
 @Autowired LeadService leads;
 @Autowired ReportingSettings config;
 @Autowired CommissionLedger ledger;
 @Autowired IamService iam;
 @Autowired ReportService reports;
 @Autowired JdbcTemplate db;
 String admin,rep;
 UUID wid;
 LinkedMultiValueMap<String,String> filters=new LinkedMultiValueMap<>();
 @BeforeEach void setup(){
    wid=db.queryForObject("select id from workspace where slug='leadsrelay-demo'",UUID.class);
    admin=iam.login(DemoDataSeeder.ADMIN_EMAIL,"LeadsRelayDemo!2026").value();
    rep=iam.login(DemoDataSeeder.REP_A_EMAIL,"LeadsRelayDemo!2026").value();
    db.update("update workspace set commissions_enabled=true where id=?",wid);
    filters.set("period","custom");filters.set("from","2000-01-01");filters.set("to","2099-12-31");
 }
 @Test void allDefinitionsRunAgainstMigratedDemo(){
    for(String name:"overview leads channels campaigns pipeline volume conversions outcomes losses services teams assignments contacts stage-ageing age-summary age-bands stage-history progression visits tasks task-trend task-groups response-times response-trend handovers handover-groups sales leaderboard commissions commission-groups".split(" ")){
        System.out.println("Verifying "+name);
        assertThat(reports.report(admin,wid,name,filters)).containsKeys("basis","summary");
    }
 }
 @Test void lockedSaleVersionAndPaidReversal() throws Exception {
    UUID service=(UUID)leads.createService(admin,wid,"Commission scenario").get("id");
    UUID owner=iam.require(rep,wid,null).membershipId();
    UUID other=iam.require(iam.login(DemoDataSeeder.REP_B_EMAIL,"LeadsRelayDemo!2026").value(),wid,null).membershipId();
    var input=new CommissionPlan(null,0,"Trial",null,true,LocalDate.now().minusDays(1),null,"EUR","FIXED","OWNER","MONTH",true,"REVERSE",
        null,null,Set.of(service),null,java.math.BigDecimal.TEN,null,null);
    UUID plan=config.publish(admin,wid,input);
    UUID lead=(UUID)leads.create(rep,wid,new LeadService.Create(null,new LeadService.ContactInput("Test",null,"test@demo.local",null),
            service,"Close me",null,null,null),null).get("id");
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
        java.util.concurrent.Callable<Boolean> win=()->{
            try{leads.closeSale(admin,wid,lead,"Confirmed",0,null);return true;}catch(ApiException ex){return false;}
        };
        var first=pool.submit(win);var second=pool.submit(win);
        assertThat(List.of(first.get(),second.get())).containsExactlyInAnyOrder(true,false);
    }
    UUID entry=db.queryForObject("select id from commission_entry where plan_id=?",UUID.class,plan);
    assertThat(db.queryForObject("select rep_id from commission_entry where id=?",UUID.class,entry)).isEqualTo(owner);
    leads.transfer(admin,wid,lead,other,"New territory",false,1);
    assertThat(db.queryForObject("select credit from report_lead where id=?",UUID.class,lead)).isEqualTo(owner);
    var approval=new CommissionLedger.Action(List.of(entry),"APPROVED",null,null,null,null,null);
    assertThatThrownBy(()->ledger.act(rep,wid,approval)).isInstanceOf(ApiException.class);
    ledger.act(admin,wid,approval);
    assertThatThrownBy(()->ledger.act(admin,wid,approval)).isInstanceOf(ApiException.class);
    ledger.act(admin,wid,new CommissionLedger.Action(List.of(entry),"PAID",null,"ref",LocalDate.now(),null,null));
    leads.reopen(admin,wid,lead,"Renewed",2);
    assertThat(db.queryForObject("select sum(amount) from commission_entry where plan_id=?",Integer.class,plan)).isZero();
    assertThat(db.queryForObject("select status from commission_entry where id=?",String.class,entry)).isEqualTo("PAID");
    leads.win(admin,wid,lead,"Confirmed again",3);
    assertThat(db.queryForObject("select sum(amount) from commission_entry where plan_id=?",Integer.class,plan)).isEqualTo(10);
 }
 @Test void cohortsDrillsAndConversationGrain(){
    var overview=reports.report(admin,wid,"overview",filters);
    var totals=(Map<?,?>)overview.get("summary");
    assertThat(totals.get("total")).isEqualTo(reports.report(admin,wid,"leads",filters).get("total"));
    filters.set("metric","won");
    assertThat(totals.get("won")).isEqualTo(reports.report(admin,wid,"leads",filters).get("total"));
    filters.remove("metric");
    filters.set("channel","WHATSAPP");
    assertThat(reports.report(admin,wid,"leads",filters).get("total")).isEqualTo(2L);
    filters.remove("channel");
    var responses=(Map<?,?>)reports.report(admin,wid,"response-times",filters).get("summary");
    assertThat(responses.get("conversations")).isEqualTo(3L);
    assertThat(responses.get("unanswered")).isEqualTo(1L);
    assertThat(responses.get("median_seconds").toString()).isEqualTo("1800.0");
    filters.set("metric","overdue");
    assertThat(reports.report(admin,wid,"tasks",filters).get("total")).isEqualTo(1L);
    filters.clear();filters.set("period","custom");filters.set("from","2000-01-01");filters.set("to","2000-01-01");
    var empty=(Map<?,?>)reports.report(admin,wid,"overview",filters).get("summary");
    assertThat(empty.get("conversion_pct")).isNull();
 }
 @Test void managedTeamsAndHandoverEvents(){
    String manager=iam.login(DemoDataSeeder.MANAGER_EMAIL,"LeadsRelayDemo!2026").value();
    filters.set("kind","Transfer");
    assertThat((Long)reports.report(admin,wid,"handovers",filters).get("total")).isGreaterThanOrEqualTo(3L);
    assertThat(reports.report(manager,wid,"handovers",filters).get("total")).isEqualTo(0L);
    filters.clear();
    filters.set("team",db.queryForObject("select id from team where workspace_id=? and name='Regional sales'",UUID.class,wid).toString());
    assertThat(reports.report(manager,wid,"leads",filters).get("total")).isEqualTo(0L);
    assertThat(reports.options(manager,wid,"team","Regional")).isEmpty();
 }
 @Test void stageReentryAndDuplicateThreads(){
    var service=(UUID)leads.createService(admin,wid,"Re-entry scenario").get("id");
    UUID lead=(UUID)leads.create(rep,wid,new LeadService.Create(null,new LeadService.ContactInput("Test 2",null,"reenter@demo.local",null),
        service,"Test re-entry",null,null,null),null).get("id");
    leads.move(admin,wid,lead,"CONTACTED",null,0);
    leads.move(admin,wid,lead,"NEW",null,1);
    leads.move(admin,wid,lead,"CONTACTED",null,2);
    filters.set("service",service.toString());
    assertThat(reports.report(admin,wid,"visits",filters).get("total")).isEqualTo(3L);
    assertThat(db.queryForObject("select entered=(select max(occurred_at) from lead_activity where lead_id=?) from report_lead where id=?",Boolean.class,lead,lead)).isTrue();
    db.update("""
       insert into conversation_message(workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,content_type,
        provider_occurred_at,received_at,lead_id) select workspace_id,id,connection_id,'WHATSAPP_CLOUD','scenario-'||id,'INBOUND','TEXT',now(),now(),?
       from conversation where workspace_id=?
       """,lead,wid);
    assertThat(reports.report(admin,wid,"response-times",filters).get("total")).isEqualTo(3L);
    assertThat(reports.report(admin,wid,"leads",filters).get("total")).isEqualTo(1L);
    db.update("delete from conversation_message where workspace_id=? and lead_id=?",wid,lead);
 }
 @Test void demoPlanAndPerformanceQueries(){
    var result=reports.report(admin,wid,"sales",filters);
    assertThat(result.get("rows").toString()).contains("USD");
    filters.set("group","period");
    assertThat(reports.report(admin,wid,"commission-groups",filters).get("rows").toString()).contains("USD");
    var plan=db.queryForList("explain (analyze,buffers) select channel,count(*),avg(response_seconds) from report_lead where workspace_id=? group by channel",String.class,wid);
    System.out.println("Demo acquisition plan "+plan.getLast());
 }
 private UUID prospect(UUID service,String name){
    return (UUID)leads.create(rep,wid,new LeadService.Create(null,new LeadService.ContactInput(name,null,name+"@demo.local",null),
         service,name,null,null,null),null).get("id");
 }
 private CommissionPlan fixed(UUID id,int version,UUID service,String attribution,boolean active,String amount){
    return new CommissionPlan(id,version,"Scenario",null,active,LocalDate.now().minusDays(1),null,"USD","FIXED",attribution,"MONTH",true,"REVERSE",
        null,null,Set.of(service),null,new java.math.BigDecimal(amount),null,null);
 }
 @Test void versionedPlansOverlapAndInactivePlansAreSafe(){
    UUID service=(UUID)leads.createService(admin,wid,"Eligibility scenario").get("id");
    UUID plan=config.publish(admin,wid,fixed(null,0,service,"OWNER",true,"25"));
    UUID first=prospect(service,"first");
    leads.win(admin,wid,first,"Confirmed",0);
    config.publish(admin,wid,fixed(plan,1,service,"OWNER",true,"30"));
    assertThatThrownBy(()->config.publish(admin,wid,fixed(plan,1,service,"OWNER",true,"31"))).isInstanceOf(ApiException.class);
    UUID second=prospect(service,"second");
    UUID overlap=config.publish(admin,wid,fixed(null,0,service,"OWNER",true,"50"));
    assertThatThrownBy(()->leads.win(admin,wid,second,"Confirmed",0)).hasMessageContaining("Several plans");
    assertThat(db.queryForObject("select count(*) from sale_event where lead_id=?",Integer.class,second)).isZero();
    config.publish(admin,wid,fixed(overlap,1,service,"OWNER",false,"50"));
    leads.win(admin,wid,second,"Confirmed",0);
    assertThat(db.queryForList("select amount from commission_entry where plan_id=? order by plan_version",Integer.class,plan)).containsExactly(25,30);
    var ids=db.queryForList("select id from commission_entry where plan_id=? order by plan_version",UUID.class,plan);
    ledger.act(admin,wid,new CommissionLedger.Action(ids,"APPROVED",null,null,null,null,null));
    var adjust=new CommissionLedger.Action(List.of(ids.getFirst()),"ADJUST","Correction",null,null,java.math.BigDecimal.ONE,UUID.randomUUID());
    ledger.act(admin,wid,adjust);ledger.act(admin,wid,adjust);
    UUID child=db.queryForObject("select id from commission_entry where parent_id=?",UUID.class,ids.getFirst());
    assertThatThrownBy(()->ledger.act(admin,wid,new CommissionLedger.Action(List.of(child),"REJECTED"," ",null,null,null,null))).isInstanceOf(ApiException.class);
    ledger.act(admin,wid,new CommissionLedger.Action(List.of(child),"REJECTED","Duplicate request",null,null,null,null));
    leads.reopen(admin,wid,first,"Change",1);
    assertThat(db.queryForObject("select status from commission_entry where id=?",String.class,ids.getFirst())).isEqualTo("REVERSED");
 }
 @Test void sharedAwardNeedsPermissionAndReason(){
    UUID service=(UUID)leads.createService(admin,wid,"Shared scenario").get("id");
    UUID plan=config.publish(admin,wid,fixed(null,0,service,"SHARED",true,"100.01"));
    UUID lead=prospect(service,"shared");
    UUID one=iam.require(rep,wid,null).membershipId();
    UUID two=iam.require(iam.login(DemoDataSeeder.REP_B_EMAIL,"LeadsRelayDemo!2026").value(),wid,null).membershipId();
    var shares=List.of(new CommissionPlan.Share(one,java.math.BigDecimal.valueOf(70)),new CommissionPlan.Share(two,java.math.BigDecimal.valueOf(30)));
    var sale=new CommissionPlan.Closing(null,null,null,shares,"Joint sale",null,null);
    assertThatThrownBy(()->leads.closeSale(rep,wid,lead,"Done",0,sale)).isInstanceOf(ApiException.class);
    assertThatThrownBy(()->leads.closeSale(admin,wid,lead,"Done",0,new CommissionPlan.Closing(null,null,null,shares,null,null,null))).isInstanceOf(ApiException.class);
    leads.closeSale(admin,wid,lead,"Done",0,sale);
    assertThat(db.queryForObject("select sum(amount) from commission_entry where plan_id=?",java.math.BigDecimal.class,plan)).isEqualByComparingTo("100.01");
    filters.add("plan",plan.toString());
    assertThat(reports.report(rep,wid,"commissions",filters).get("total")).isEqualTo(1L);
    filters.add("rep",two.toString());
    assertThat(reports.report(rep,wid,"commissions",filters).get("total")).isEqualTo(0L);
    try{
      db.update("update workspace_membership set delegated_permissions=array['COMMISSION_ALL','COMMISSION_APPROVE'] where id=?",one);
      UUID mine=db.queryForObject("select id from commission_entry where plan_id=? and rep_id=?",UUID.class,plan,one);
      assertThatThrownBy(()->ledger.act(rep,wid,new CommissionLedger.Action(List.of(mine),"APPROVED",null,null,null,null,null))).isInstanceOf(ApiException.class);
    } finally {db.update("update workspace_membership set delegated_permissions='{}' where id=?",one);}
 }
 @Test void settingsAndFailedSends(){
    var old=config.settings(wid);
    var updated=config.save(admin,wid,new ReportingSettings.Settings(old.version(),15,48,List.of(6,24,48),1,false,true,false));
    try{
      assertThatThrownBy(()->reports.report(rep,wid,"commissions",filters)).isInstanceOf(ApiException.class);
      assertThatThrownBy(()->config.save(rep,wid,updated)).isInstanceOf(ApiException.class);
      assertThatThrownBy(()->config.save(admin,wid,old)).isInstanceOf(ApiException.class);
      db.update("update outbound_send set state='FAILED' where workspace_id=? and kind='FREE_FORM'",wid);
      var responses=(Map<?,?>)reports.report(admin,wid,"response-times",filters).get("summary");
      assertThat(responses.get("unanswered")).isEqualTo(2L);
      assertThat(responses.get("breaches")).isEqualTo(3L);
    }finally{
      db.update("update outbound_send set state='DELIVERED' where workspace_id=? and kind='FREE_FORM'",wid);
      config.save(admin,wid,new ReportingSettings.Settings(updated.version(),old.sla(),old.stale(),old.bands(),old.minimum(),old.leaderboard(),old.enabled(),old.own()));
    }
 }
 @Test void cookieRoutesKeepFiltersAndIsoDates() throws Exception {
    var cookie=new jakarta.servlet.http.Cookie(IamService.COOKIE,admin);
    String url="/api/workspaces/"+wid+"/reports/channels";
    var query=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url).cookie(cookie)
        .param("period","custom").param("from","2000-01-01").param("to","2099-12-31").param("channel","WHATSAPP","INSTAGRAM");
    var response=http.perform(query).andReturn().getResponse();
    assertThat(response.getStatus()).isEqualTo(200);
    var tree=new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsString());
    assertThat(tree.at("/summary/total").asInt()).isEqualTo(2);
    assertThat(tree.at("/period/zone").asText()).isEqualTo("Africa/Johannesburg");
    assertThat(tree.at("/period/end").asText()).isEqualTo("2100-01-01");
    var denied=http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url+"/csv")
        .cookie(new jakarta.servlet.http.Cookie(IamService.COOKIE,rep))).andReturn().getResponse();
    assertThat(denied.getStatus()).isEqualTo(403);
 }
 @Test void isolation() {
    assertThatThrownBy(()->reports.report(rep,UUID.randomUUID(),"leads",filters)).isInstanceOf(ApiException.class);
    assertThatThrownBy(()->reports.export(rep,wid,"sales",filters,new MockHttpServletResponse())).isInstanceOf(ApiException.class);
    assertThat(reports.report(rep,wid,"leads",filters).get("columns").toString()).doesNotContain("deal");
    filters.set("rep",UUID.randomUUID().toString());
    assertThat(reports.report(rep,wid,"sales",filters).get("rows").toString()).isEqualTo("[]");
    filters.set("sort","fake");
    assertThatThrownBy(()->reports.report(admin,wid,"sales",filters)).isInstanceOf(ApiException.class);
 }
 @Test void csvAndBoundaries() throws Exception {
    assertThat(ReportService.csv(" =test,\n\"")).startsWith("\"' =test,").endsWith("\"\"\"");
    var range=ReportPeriod.of(Map.of("period","today"),ZoneId.of("America/New_York"),LocalDate.of(2025,3,9));
    assertThat(Duration.between(range.at(range.start()),range.at(range.end())).toHours()).isEqualTo(23);
    filters.set("size","1");
    var response=new MockHttpServletResponse();
    reports.export(admin,wid,"leads",filters,response);
    assertThat(response.getContentAsString().lines().count()).isGreaterThan(2);
    assertThat(db.queryForObject("select count(*) from report_export where status='COMPLETED' and records>1",Integer.class)).isPositive();
 }
}
