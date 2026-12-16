package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers @AutoConfigureMockMvc
@SpringBootTest(properties={"app.reminder-delay-ms=3600000","app.outbound-dispatch-enabled=false"})
class WorkServiceIntegrationTests {
 @Container static final PostgreSQLContainer<?> DB=new PostgreSQLContainer<>("postgres:17.7-alpine");
 @DynamicPropertySource static void props(DynamicPropertyRegistry r){r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);r.add("app.bootstrap-secret",()->"test-bootstrap");}
 @Autowired IamService iam; @Autowired LeadService leads; @Autowired WorkService work; @Autowired JdbcTemplate db;
 @Autowired MockMvc http;
 @Autowired ObjectMapper json;
 static final String NOTES = "/api/workspaces/{wid}/leads/{lead}/notes";
 String adminToken; UUID workspace,service,lead; Rep owner,collaborator;
 @BeforeEach void setup(){String s=UUID.randomUUID().toString().substring(0,8),pw="correct horse battery staple";var boot=iam.bootstrap("test-bootstrap","Work "+s,"work-"+s,"admin-"+s+"@example.test","Admin",pw);workspace=(UUID)boot.get("workspaceId");adminToken=iam.login("admin-"+s+"@example.test",pw).value();db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA','MANAGE_SALES'] where workspace_id=?",workspace);service=(UUID)leads.createService(adminToken,workspace,"Consulting").get("id");lead=(UUID)leads.create(adminToken,workspace,new LeadService.Create(null,new LeadService.ContactInput("Customer",null,"customer-"+s+"@example.test",null),service,"Phase 6 lead",null,null,null),null).get("id");owner=rep("owner");collaborator=rep("collaborator");var a=leads.assignOwner(adminToken,workspace,lead,owner.membership,0);leads.addCollaborator(adminToken,workspace,lead,collaborator.membership,(long)a.get("version"));}

 @Test void noteRetriesPersistOneInternalNoteAndOneAuditEntryWhileDispatchIsPaused() throws Exception {
     String body = "Customer prefers mornings.\nCall on Tuesday.";
     Cookie session = new Cookie(IamService.COOKIE,owner.token);
     UUID key = UUID.randomUUID();
     byte[] payload = json.writeValueAsBytes(Map.of("body", body, "authorLabel", "Spoofed name"));
     for (int i = 0; i < 2; i++) {
         http.perform(post(NOTES,workspace,lead).cookie(session).header("Idempotency-Key",key)
                 .contentType(MediaType.APPLICATION_JSON).content(payload))
             .andExpect(status().isCreated()).andExpect(jsonPath("$.body").value(body))
             .andExpect(jsonPath("$.authorLabel").value("owner")).andExpect(jsonPath("$.createdAt").exists())
             .andExpect(jsonPath("$.internal").value(true)).andExpect(jsonPath("$.canChange").value(true));
     }
     http.perform(post(NOTES,workspace,lead).cookie(session).header("Idempotency-Key",key)
             .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Another note\"}"))
         .andExpect(status().isConflict());
     http.perform(get(NOTES,workspace,lead).cookie(new Cookie(IamService.COOKIE,collaborator.token)))
         .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
         .andExpect(jsonPath("$[0].body").value(body)).andExpect(jsonPath("$[0].canChange").value(false))
         .andExpect(jsonPath("$[0].authorUserId").doesNotExist());

     assertThat(db.queryForObject("select count(*) from lead_activity where lead_id=? and event_type='INTERNAL_NOTE_ADDED'",
         Integer.class,lead)).isOne();
     assertThat(db.queryForObject("select count(*) from audit_event where workspace_id=? and action='INTERNAL_NOTE_ADDED'",
         Integer.class,workspace)).isOne();
     assertThat(db.queryForObject("select count(*) from outbound_send where workspace_id=?",Integer.class,workspace)).isZero();
     assertThat(db.queryForObject("select count(*) from conversation_message where workspace_id=?",Integer.class,workspace)).isZero();
 }

 @Test void noteValidationRejectsEmptyBlankAndTooLongInput() throws Exception {
     for (String body : List.of("", " \r\n\t ", "x".repeat(10001))) {
         http.perform(post(NOTES,workspace,lead).cookie(new Cookie(IamService.COOKIE,owner.token))
                 .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("body",body))))
             .andExpect(status().isBadRequest());
     }
     assertThat(work.notes(owner.token,workspace,lead)).isEmpty();
 }

 @Test void noteCreationReturnsTheInsertedRowEvenWhenAnotherNoteSortsFirst() {
     UUID key = UUID.randomUUID();
     var other = work.addNote(collaborator.token,workspace,lead,"Different author",key);
     db.update("update internal_note set created_at=current_timestamp + interval '1 minute' where id=?",other.get("id"));
     var note = work.addNote(owner.token,workspace,lead,"My own note",key);
     assertThat(note).containsEntry("body","My own note").containsEntry("canChange",true);
     assertThat(work.notes(owner.token,workspace,lead)).extracting(item -> item.get("body"))
         .containsExactly("Different author","My own note");
     UUID id = (UUID)note.get("id");
     assertThatThrownBy(() -> work.editNote(collaborator.token,workspace,lead,id,"Overwrite",0)).isInstanceOf(ApiException.class);
     assertThat(work.redactNote(owner.token,workspace,lead,id,0)).containsEntry("body","").containsEntry("canChange",false);
     assertThatThrownBy(() -> work.addNote(owner.token,workspace,lead,"My own note",key))
         .isInstanceOf(ApiException.class).extracting("code").isEqualTo("NOTE_CHANGED");
 }

 @Test void handoverRetainsNotesAndRevokesTheFormerOwnersReadAndWriteAccess() throws Exception {
     UUID key = UUID.randomUUID();
     var note = work.addNote(owner.token,workspace,lead,"Private context",key);
     long version = (long)leads.detail(adminToken,workspace,lead).get("version");
     leads.transfer(adminToken,workspace,lead,collaborator.membership,"Handover",false,version,List.of());
     assertThat(work.notes(collaborator.token,workspace,lead).getFirst())
         .containsEntry("id",note.get("id")).containsEntry("authorLabel","owner").containsEntry("canChange",false);
     Cookie former = new Cookie(IamService.COOKIE,owner.token);
     http.perform(get(NOTES,workspace,lead).cookie(former)).andExpect(status().isNotFound());
     http.perform(post(NOTES,workspace,lead).cookie(former).header("Idempotency-Key",key)
             .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Private context\"}"))
         .andExpect(status().isNotFound());
 }

 @Test void aLeadIdFromAnotherWorkspaceCannotBeUsedForNotes() throws Exception {
     work.addNote(owner.token,workspace,lead,"Secret");
     // The rep also has an admin membership in the workspace created by rep().
     UUID other = db.queryForObject("select workspace_id from workspace_membership where user_id=? and workspace_id<>?",
         UUID.class,iam.identity(owner.token).id(),workspace);
     db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA'] where workspace_id=?",other);
     Cookie session = new Cookie(IamService.COOKIE,owner.token);
     http.perform(get(NOTES,other,lead).cookie(session)).andExpect(status().isNotFound());
     http.perform(post(NOTES,other,lead).cookie(session).contentType(MediaType.APPLICATION_JSON)
             .content("{\"body\":\"Wrong tenant\"}"))
         .andExpect(status().isNotFound());
     assertThat(work.notes(owner.token,workspace,lead)).hasSize(1);
 }

 @Test void reportingRoleCannotMutateNotesEvenWithRetainedLeadAccess() throws Exception {
     var note = work.addNote(owner.token,workspace,lead,"Original");
     UUID id = (UUID)note.get("id");
     // Preserve the assignment and delegated read permission to exercise the write check independently.
     db.update("update workspace_membership set role='REPORTING_VIEWER' where id=?",owner.membership);
     assertThat(work.notes(owner.token,workspace,lead).getFirst()).containsEntry("canChange",false);
     http.perform(post(NOTES,workspace,lead).cookie(new Cookie(IamService.COOKIE,owner.token))
             .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Not allowed\"}"))
         .andExpect(status().isForbidden());
     assertThatThrownBy(() -> work.editNote(owner.token,workspace,lead,id,"Not allowed",0)).isInstanceOf(ApiException.class);
     assertThatThrownBy(() -> work.redactNote(owner.token,workspace,lead,id,0)).isInstanceOf(ApiException.class);
     assertThat(work.notes(adminToken,workspace,lead)).extracting(item -> item.get("body")).containsExactly("Original");
 }

 @Test void reminderProcessingIsDeduplicatedAndRescheduleCompletionSuppressObsoleteTriggers(){LocalDateTime due=LocalDateTime.now(ZoneId.of("Africa/Johannesburg")).plusHours(2);var task=work.createTask(owner.token,workspace,lead,"Call customer","CALL","HIGH",due,owner.membership);UUID id=(UUID)task.get("id");assertThat(work.reminders(owner.token,workspace)).extracting(x->x.get("trigger")).containsExactly("ASSIGNED");work.process(workspace,Instant.now());work.process(workspace,Instant.now());assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and trigger='UPCOMING'",Integer.class,id)).isOne();var changed=work.updateTask(owner.token,workspace,lead,id,"Call customer","CALL","HIGH",due.plusDays(2),owner.membership,(long)task.get("version"));assertThat(work.reminders(owner.token,workspace)).extracting(x->x.get("trigger")).containsExactly("ASSIGNED");assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and trigger='UPCOMING' and invalidated_at is not null",Integer.class,id)).isOne();work.process(workspace,Instant.now());work.finish(owner.token,workspace,lead,id,(long)changed.get("version"),true);work.process(workspace,Instant.now().plus(Duration.ofDays(3)));assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,id)).isZero();assertThat(work.leadTasks(owner.token,workspace,lead).getFirst()).containsEntry("status","COMPLETED").containsKey("completedAt");}

 @Test void transferIsAtomicOnStaleTaskAndFlagsUnretainedAssignee(){LocalDateTime due=LocalDateTime.now().plusDays(1);var task=work.createTask(owner.token,workspace,lead,"Prepare quote","QUOTE","NORMAL",due,owner.membership);long leadVersion=(long)leads.detail(adminToken,workspace,lead).get("version");assertThatThrownBy(()->leads.transfer(adminToken,workspace,lead,collaborator.membership,"handover",false,leadVersion,List.of(new WorkService.TransferChange((UUID)task.get("id"),collaborator.membership,99)))).isInstanceOf(ApiException.class);assertThat(primary()).isEqualTo(owner.membership);var transferred=leads.transfer(adminToken,workspace,lead,collaborator.membership,"handover",false,leadVersion,List.of());assertThat(primary()).isEqualTo(collaborator.membership);assertThat(work.leadTasks(collaborator.token,workspace,lead).getFirst()).containsEntry("needsReassignment",true).containsEntry("assigneeMembershipId",owner.membership);assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,task.get("id"))).isZero();assertThatThrownBy(()->work.leadTasks(owner.token,workspace,lead)).isInstanceOf(ApiException.class);assertThat(transferred.get("version")).isEqualTo(leadVersion+1);}

 @Test void builtInManagerPermissionCanGovernAnotherAuthorsNote() {
     var note = work.addNote(owner.token,workspace,lead,"Original note");
     db.update("update workspace_membership set role='SALES_MANAGER' where id=?",collaborator.membership);
     assertThat(work.notes(collaborator.token,workspace,lead).getFirst()).containsEntry("canChange",true);
     var edited = work.editNote(collaborator.token,workspace,lead,(UUID)note.get("id"),"Governed note",(long)note.get("version"));
     assertThat(edited).containsEntry("body","Governed note");
 }

 @Test void workspaceAdminNeedsSalesDataPermissionButNotSalesManagementToAddNotes() throws Exception {
     db.update("update workspace_membership set delegated_permissions=array['VIEW_SALES_DATA'] where workspace_id=? and role='WORKSPACE_ADMIN'",workspace);
     Cookie session = new Cookie(IamService.COOKIE,adminToken);
     http.perform(post(NOTES,workspace,lead).cookie(session).contentType(MediaType.APPLICATION_JSON)
             .content("{\"body\":\"Sales context\"}"))
         .andExpect(status().isCreated()).andExpect(jsonPath("$.authorLabel").value("Admin"));
     db.update("update workspace_membership set delegated_permissions='{}' where workspace_id=? and role='WORKSPACE_ADMIN'",workspace);
     http.perform(get(NOTES,workspace,lead).cookie(session)).andExpect(status().isForbidden());
     http.perform(post(NOTES,workspace,lead).cookie(session).contentType(MediaType.APPLICATION_JSON)
             .content("{\"body\":\"Permission expired\"}"))
         .andExpect(status().isForbidden());
 }

 @Test void suspendingPrimaryOwnerQueuesLeadRevokesGrantAndFlagsOpenWork(){work.addNote(owner.token,workspace,lead,"Retained handover context");var moved=leads.moveAuthorized(owner.token,workspace,lead,"CONTACTED",null,(long)leads.detail(owner.token,workspace,lead).get("version"));var task=work.createTask(owner.token,workspace,lead,"Outstanding follow-up","CALL","HIGH",LocalDateTime.now(ZoneId.of("Africa/Johannesburg")).plusHours(2),owner.membership);iam.membershipState(adminToken,workspace,owner.membership,true,"Leave");assertThat(db.queryForObject("select count(*) from lead_assignment where lead_id=? and membership_id=? and ended_at is null",Integer.class,lead,owner.membership)).isZero();assertThat(db.queryForObject("select count(*) from lead_assignment where lead_id=? and assignment_role='PRIMARY' and ended_at is null",Integer.class,lead)).isZero();assertThat(db.queryForObject("select unassigned_since is not null from lead where id=?",Boolean.class,lead)).isTrue();assertThat(db.queryForObject("select needs_reassignment from follow_up_task where id=?",Boolean.class,task.get("id"))).isTrue();assertThat(db.queryForObject("select count(*) from in_app_reminder where task_id=? and invalidated_at is null",Integer.class,task.get("id"))).isZero();assertThatThrownBy(()->leads.detail(owner.token,workspace,lead)).isInstanceOf(ApiException.class);assertThat(leads.detail(collaborator.token,workspace,lead)).containsEntry("status",moved.get("status"));assertThat(work.notes(collaborator.token,workspace,lead)).extracting(x->x.get("body")).contains("Retained handover context");assertThat(db.queryForObject("select count(*) from lead_activity where lead_id=? and event_type='OWNER_UNASSIGNED'",Integer.class,lead)).isOne();}

 @Test void changingOwnerToNonSalesRoleRevokesAssignmentAndFlagsTask(){var task=work.createTask(owner.token,workspace,lead,"Role-change follow-up","CALL","NORMAL",LocalDateTime.now(ZoneId.of("Africa/Johannesburg")).plusDays(1),owner.membership);iam.changeRole(adminToken,workspace,owner.membership,"REPORTING_VIEWER",Set.of(),"Moved to reporting");assertThat(db.queryForObject("select count(*) from lead_assignment where lead_id=? and membership_id=? and ended_at is null",Integer.class,lead,owner.membership)).isZero();assertThat(db.queryForObject("select unassigned_since is not null from lead where id=?",Boolean.class,lead)).isTrue();assertThat(db.queryForObject("select needs_reassignment from follow_up_task where id=?",Boolean.class,task.get("id"))).isTrue();assertThatThrownBy(()->leads.detail(owner.token,workspace,lead)).isInstanceOf(ApiException.class);}

 private Rep rep(String label){String s=label+UUID.randomUUID().toString().substring(0,5),pw="correct horse battery staple",email=s+"@example.test";var b=iam.bootstrap("test-bootstrap",s,s,email,label,pw);UUID member=UUID.randomUUID();db.update("insert into workspace_membership(id,workspace_id,user_id,role,delegated_permissions) values(?,?,?,'SALES_REPRESENTATIVE',array['VIEW_SALES_DATA'])",member,workspace,b.get("userId"));return new Rep(iam.login(email,pw).value(),member);}
 private UUID primary(){return db.queryForObject("select membership_id from lead_assignment where lead_id=? and assignment_role='PRIMARY' and ended_at is null",UUID.class,lead);}
 record Rep(String token,UUID membership){}
}
