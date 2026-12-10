package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers @SpringBootTest(properties="app.reminder-delay-ms=3600000")
class WorkServiceIntegrationTests {
 @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
 @DynamicPropertySource static void props(DynamicPropertyRegistry r){r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);r.add("app.bootstrap-secret",()->"test-bootstrap");}
 @Autowired IamService iam; @Autowired LeadService leads; @Autowired WorkService work; @Autowired JdbcTemplate db;
 String adminToken; UUID workspace,service,lead; Rep owner,collaborator;
 @BeforeEach void setup(){String s=UUID.randomUUID().toString().substring(0,8),pw="correct horse battery staple";var boot=iam.bootstrap("test-bootstrap","Work "+s,"work-"+s,"admin-"+s+"@example.test","Admin",pw);workspace=(UUID)boot.get("workspaceId");adminToken=iam.login("admin-"+s+"@example.test",pw).value();db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",workspace);service=(UUID)leads.createService(adminToken,workspace,"Consulting").get("id");lead=(UUID)leads.create(adminToken,workspace,new LeadService.Create(null,new LeadService.ContactInput("Customer",null,"customer-"+s+"@example.test",null),service,"Phase 6 lead",null,null,null),null).get("id");owner=rep("owner");collaborator=rep("collaborator");var a=leads.assignOwner(adminToken,workspace,lead,owner.membership,0);leads.addCollaborator(adminToken,workspace,lead,collaborator.membership,(long)a.get("version"));}

 @Test void notesRemainInternalAttributedAndVisibleToSuccessors(){var note=work.addNote(owner.token,workspace,lead,"Customer prefers mornings");assertThat(note).containsEntry("authorLabel","owner").containsEntry("internal",true);assertThat(work.notes(collaborator.token,workspace,lead)).extracting(x->x.get("body")).containsExactly("Customer prefers mornings");assertThat(db.queryForObject("select count(*) from lead_activity where lead_id=? and event_type='INTERNAL_NOTE_ADDED'",Integer.class,lead)).isOne();assertThat(db.queryForObject("select count(*) from information_schema.tables where table_name='outbound_message'",Integer.class)).isZero();}

 @Test void reminderProcessingIsDeduplicatedAndRescheduleCompletionSuppressObsoleteTriggers(){LocalDateTime due=LocalDateTime.now(ZoneId.of("Africa/Johannesburg")).plusHours(2);var task=work.createTask(owner.token,workspace,lead,"Call customer","CALL","HIGH",due,owner.membership);UUID id=(UUID)task.get("id");assertThat(work.reminders(owner.token,workspace)).extracting(x->x.get("trigger")).containsExactly("ASSIGNED");work.process(workspace,Instant.now());work.process(workspace,Instant.now());assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and trigger='UPCOMING'",Integer.class,id)).isOne();var changed=work.updateTask(owner.token,workspace,lead,id,"Call customer","CALL","HIGH",due.plusDays(2),owner.membership,(long)task.get("version"));assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,id)).isZero();work.process(workspace,Instant.now());work.finish(owner.token,workspace,lead,id,(long)changed.get("version"),true);work.process(workspace,Instant.now().plus(Duration.ofDays(3)));assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,id)).isZero();assertThat(work.leadTasks(owner.token,workspace,lead).getFirst()).containsEntry("status","COMPLETED").containsKey("completedAt");}

 @Test void transferIsAtomicOnStaleTaskAndFlagsUnretainedAssignee(){LocalDateTime due=LocalDateTime.now().plusDays(1);var task=work.createTask(owner.token,workspace,lead,"Prepare quote","QUOTE","NORMAL",due,owner.membership);long leadVersion=(long)leads.detail(adminToken,workspace,lead).get("version");assertThatThrownBy(()->leads.transfer(adminToken,workspace,lead,collaborator.membership,"handover",false,leadVersion,List.of(new WorkService.TransferChange((UUID)task.get("id"),collaborator.membership,99)))).isInstanceOf(ApiException.class);assertThat(primary()).isEqualTo(owner.membership);var transferred=leads.transfer(adminToken,workspace,lead,collaborator.membership,"handover",false,leadVersion,List.of());assertThat(primary()).isEqualTo(collaborator.membership);assertThat(work.leadTasks(collaborator.token,workspace,lead).getFirst()).containsEntry("needsReassignment",true).containsEntry("assigneeMembershipId",owner.membership);assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,task.get("id"))).isZero();assertThatThrownBy(()->work.leadTasks(owner.token,workspace,lead)).isInstanceOf(ApiException.class);assertThat(transferred.get("version")).isEqualTo(leadVersion+1);}

 private Rep rep(String label){String s=label+UUID.randomUUID().toString().substring(0,5),pw="correct horse battery staple",email=s+"@example.test";var b=iam.bootstrap("test-bootstrap",s,s,email,label,pw);UUID member=UUID.randomUUID();db.update("insert into workspace_membership(id,workspace_id,user_id,role,delegated_permissions) values(?,?,?,'SALES_REPRESENTATIVE',array['VIEW_SALES_DATA'])",member,workspace,b.get("userId"));return new Rep(iam.login(email,pw).value(),member);}
 private UUID primary(){return db.queryForObject("select membership_id from lead_assignment where lead_id=? and assignment_role='PRIMARY' and ended_at is null",UUID.class,lead);}
 record Rep(String token,UUID membership){}
}
