package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkService {
 private final JdbcTemplate db; private final IamService iam; private final ObjectMapper json; private final LeadAccessPolicy accessPolicy;
 WorkService(JdbcTemplate db,IamService iam,ObjectMapper json,LeadAccessPolicy accessPolicy){this.db=db;this.iam=iam;this.json=json;this.accessPolicy=accessPolicy;}
 void requireManager(String token,UUID wid){iam.require(token,wid,"MANAGE_SALES");}
 private IamService.Access access(String token,UUID wid,UUID lead){var a=iam.require(token,wid,"VIEW_SALES_DATA");if(!visible(a,lead))throw hidden();return a;}
 private boolean visible(IamService.Access a,UUID lead){return accessPolicy.canAccessLead(a,lead);}
 private boolean eligible(UUID wid,UUID lead,UUID member){return db.queryForObject("select count(*) from workspace_membership m where m.workspace_id=? and m.id=? and m.status='ACTIVE' and exists(select 1 from lead_assignment a where a.workspace_id=m.workspace_id and a.lead_id=? and a.membership_id=m.id and a.ended_at is null)",Integer.class,wid,member,lead)>0;}
 private ZoneId zone(UUID wid){String z=db.queryForObject("select timezone from workspace where id=?",String.class,wid);try{return ZoneId.of(z);}catch(Exception e){throw bad("The workspace timezone is invalid");}}
 private Instant due(UUID wid,LocalDateTime local){return local.atZone(zone(wid)).toInstant();}

 private static final String NOTE_CHANGE_ALLOWED = "redacted_at is null and (author_user_id=? or ?)";
 private static final Set<String> NOTE_WRITERS = Set.of("WORKSPACE_ADMIN","SALES_MANAGER","SALES_REPRESENTATIVE");

 private IamService.Access noteWriter(String token, UUID wid, UUID lead) {
     var actor = access(token, wid, lead);
     if (!NOTE_WRITERS.contains(actor.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You cannot change internal notes");
     return actor;
 }

 public List<Map<String,Object>> notes(String token, UUID wid, UUID lead) {
     return readNotes(token, wid, lead, null);
 }

 private Map<String,Object> oneNote(String token, UUID wid, UUID lead, UUID id) {
     return readNotes(token, wid, lead, id).stream().findFirst().orElseThrow(this::hidden);
 }

 private List<Map<String,Object>> readNotes(String token, UUID wid, UUID lead, UUID id) {
     var actor = access(token, wid, lead);
     return db.query("select id,author_label,body,created_at,edited_at,redacted_at,version," + NOTE_CHANGE_ALLOWED
             + " as can_change from internal_note where workspace_id=? and lead_id=? and (?::uuid is null or id=?)"
             + " order by created_at desc,id desc",
         (r,n) -> map("id",r.getObject("id"),"authorLabel",r.getString("author_label"),
             "body",Objects.toString(r.getString("body"),""),"createdAt",r.getObject("created_at"),
             "editedAt",r.getObject("edited_at"),"redactedAt",r.getObject("redacted_at"),
             "version",r.getLong("version"),"internal",true,"canChange",NOTE_WRITERS.contains(actor.role()) && r.getBoolean("can_change")),
         actor.user().id(),actor.permissions().contains("MANAGE_SALES"),wid,lead,id,id);
 }

 @Transactional public Map<String,Object> addNote(String token, UUID wid, UUID lead, String body) {
     return addNote(token, wid, lead, body, null);
 }

 @Transactional public Map<String,Object> addNote(String token, UUID wid, UUID lead, String body, UUID requestId) {
     var actor = noteWriter(token, wid, lead);
     // Scope retries to the authenticated author and lead. The primary key serializes concurrent retries.
     UUID id = requestId == null ? UUID.randomUUID() : UUID.nameUUIDFromBytes(
         (wid + ":" + lead + ":" + actor.user().id() + ":" + requestId).getBytes(StandardCharsets.UTF_8));
     String text = body.trim();
     int created = db.update("insert into internal_note(id,workspace_id,lead_id,author_user_id,author_label,body)"
             + " values(?,?,?,?,?,?) on conflict(id) do nothing",
         id,wid,lead,actor.user().id(),actor.user().name(),text);
     var note = oneNote(token,wid,lead,id);
     if (created == 1) {
         event(wid,lead,"INTERNAL_NOTE_ADDED",actor,Map.of("noteId",id,"internal",true));
         iam.audit(wid,actor.user().id(),"INTERNAL_NOTE_ADDED","internal_note",id,Map.of("leadId",lead),null);
     } else if (!text.equals(note.get("body"))) {
         throw new ApiException(HttpStatus.CONFLICT,"NOTE_CHANGED","This note has already been saved and differs from your draft. Refresh notes to review it.");
     }
     return note;
 }

 @Transactional public Map<String,Object> editNote(String token, UUID wid, UUID lead, UUID id, String body, long version) {
     var actor = noteWriter(token, wid, lead);
     int n = db.update("update internal_note set body=?,edited_at=current_timestamp,version=version+1"
             + " where workspace_id=? and lead_id=? and id=? and version=? and " + NOTE_CHANGE_ALLOWED,
         body.trim(),wid,lead,id,version,actor.user().id(),actor.permissions().contains("MANAGE_SALES"));
     if (n == 0) throw conflict();
     event(wid,lead,"INTERNAL_NOTE_EDITED",actor,Map.of("noteId",id,"internal",true));
     iam.audit(wid,actor.user().id(),"INTERNAL_NOTE_EDITED","internal_note",id,Map.of("leadId",lead),null);
     return oneNote(token,wid,lead,id);
 }

 @Transactional public Map<String,Object> redactNote(String token, UUID wid, UUID lead, UUID id, long version) {
     var actor = noteWriter(token, wid, lead);
     int n = db.update("update internal_note set body=null,redacted_at=current_timestamp,redacted_by=?,version=version+1"
             + " where workspace_id=? and lead_id=? and id=? and version=? and " + NOTE_CHANGE_ALLOWED,
         actor.user().id(),wid,lead,id,version,actor.user().id(),actor.permissions().contains("MANAGE_SALES"));
     if (n == 0) throw conflict();
     event(wid,lead,"INTERNAL_NOTE_REDACTED",actor,Map.of("noteId",id,"internal",true));
     iam.audit(wid,actor.user().id(),"INTERNAL_NOTE_REDACTED","internal_note",id,Map.of("leadId",lead),null);
     return oneNote(token,wid,lead,id);
 }

 public List<Map<String,Object>> leadTasks(String token,UUID wid,UUID lead){access(token,wid,lead);return taskQuery("where t.workspace_id=? and t.lead_id=? order by case t.status when 'OPEN' then 0 else 1 end,t.due_at,t.id",wid,lead);}
 public List<Map<String,Object>> assignees(String token,UUID wid,UUID lead){access(token,wid,lead);return db.query("select m.id,u.display_name from lead_assignment a join workspace_membership m on m.id=a.membership_id and m.workspace_id=a.workspace_id join app_user u on u.id=m.user_id where a.workspace_id=? and a.lead_id=? and a.ended_at is null and m.status='ACTIVE' order by lower(u.display_name)",(r,n)->Map.of("membershipId",r.getObject(1),"displayName",r.getString(2)),wid,lead);}
 public List<Map<String,Object>> mine(String token,UUID wid,String state){var a=iam.require(token,wid,"VIEW_SALES_DATA");String extra=switch(state.toLowerCase()){case "open"->" and t.status='OPEN'";case "history"->" and t.status<>'OPEN'";default->"";};return taskQuery("where t.workspace_id=? and t.assignee_membership_id=?"+extra+" order by case t.status when 'OPEN' then 0 else 1 end,t.due_at,t.id",wid,a.membershipId()).stream().filter(x->visible(a,(UUID)x.get("leadId"))).toList();}
 @Transactional public Map<String,Object> createTask(String token,UUID wid,UUID lead,String title,String type,String priority,LocalDateTime dueLocal,UUID assignee){var a=access(token,wid,lead);ensureEligible(wid,lead,assignee);String p=priority(priority);UUID id=UUID.randomUUID();db.update("insert into follow_up_task(id,workspace_id,lead_id,title,task_type,priority,due_at,assignee_membership_id,created_by) values(?,?,?,?,?,?::follow_up_priority,?,?,?)",id,wid,lead,title.trim(),type.trim(),p,java.sql.Timestamp.from(due(wid,dueLocal)),assignee,a.user().id());history(wid,id,null,assignee,a.user().id());event(wid,lead,"TASK_CREATED",a,Map.of("taskId",id,"assigneeMembershipId",assignee,"title",title.trim()));assignmentReminder(wid,id);return task(wid,id);}
 @Transactional public Map<String,Object> updateTask(String token,UUID wid,UUID lead,UUID id,String title,String type,String priority,LocalDateTime dueLocal,UUID assignee,long version){var a=access(token,wid,lead);ensureEligible(wid,lead,assignee);var old=raw(wid,lead,id);if(!old.status.equals("OPEN"))throw bad("Only open tasks can be changed");Instant next=due(wid,dueLocal);boolean reassigned=!old.assignee.equals(assignee),rescheduled=!old.due.equals(next);int n=db.update("update follow_up_task set title=?,task_type=?,priority=?::follow_up_priority,due_at=?,assignee_membership_id=?,assignment_version=assignment_version+?,schedule_version=schedule_version+?,needs_reassignment=false,updated_at=current_timestamp,version=version+1 where workspace_id=? and lead_id=? and id=? and status='OPEN' and version=?",title.trim(),type.trim(),priority(priority),java.sql.Timestamp.from(next),assignee,reassigned?1:0,rescheduled?1:0,wid,lead,id,version);if(n==0)throw conflict();if(reassigned){history(wid,id,old.assignee,assignee,a.user().id());event(wid,lead,"TASK_REASSIGNED",a,Map.of("taskId",id,"previousAssigneeMembershipId",old.assignee,"newAssigneeMembershipId",assignee));invalidate(id);assignmentReminder(wid,id);}else if(rescheduled){event(wid,lead,"TASK_RESCHEDULED",a,Map.of("taskId",id,"previousDueAt",old.due,"newDueAt",next));invalidateSchedule(id);}else event(wid,lead,"TASK_UPDATED",a,Map.of("taskId",id));return task(wid,id);}
 @Transactional public Map<String,Object> finish(String token,UUID wid,UUID lead,UUID id,long version,boolean complete){var a=access(token,wid,lead);String status=complete?"COMPLETED":"CANCELLED",event=complete?"TASK_COMPLETED":"TASK_CANCELLED",by=complete?"completed_by":"cancelled_by",at=complete?"completed_at":"cancelled_at";int n=db.update("update follow_up_task set status=?::follow_up_status,"+by+"=?,"+at+"=current_timestamp,updated_at=current_timestamp,version=version+1 where workspace_id=? and lead_id=? and id=? and status='OPEN' and version=?",status,a.user().id(),wid,lead,id,version);if(n==0)throw conflict();invalidate(id);event(wid,lead,event,a,Map.of("taskId",id));return task(wid,id);}

 // Re-check access and the underlying state on every read, including between scheduler ticks.
 private String reminderSource(IamService.Access actor) {
     return """
         from in_app_reminder r left join follow_up_task t on t.workspace_id=r.workspace_id and t.id=r.task_id
         join lead l on l.workspace_id=r.workspace_id and l.id=coalesce(t.lead_id,r.lead_id)
         where r.workspace_id=? and r.recipient_membership_id=? and r.invalidated_at is null
         and (r.task_id is not null or (l.closed_at is null
             and (r.trigger='LEAD_ASSIGNED' or exists(
                 select from escalation_policy p join workspace_membership m on m.workspace_id=p.workspace_id
                   and m.id=r.recipient_membership_id and m.status='ACTIVE'
                 where p.workspace_id=r.workspace_id and p.enabled and p.revision=r.schedule_version
                   and p.id::text=split_part(r.alert_key,':',1) and (p.team_id is null or p.team_id=l.queue_team_id)
                   and (p.kind<>'UNASSIGNED' or extract(epoch from l.unassigned_since)::text=split_part(r.alert_key,':',3))
                   and case p.recipient
                       when 'MEMBER' then m.id=p.member_id
                       when 'OWNER' then exists(select from lead_assignment a where a.workspace_id=l.workspace_id
                         and a.lead_id=l.id and a.membership_id=m.id and a.assignment_role='PRIMARY' and a.ended_at is null)
                       else m.role='WORKSPACE_ADMIN' or (m.role='SALES_MANAGER' and exists(
                          select from manager_team mt join team t on t.id=mt.team_id and t.workspace_id=mt.workspace_id
                          where mt.workspace_id=m.workspace_id and mt.manager_membership_id=m.id
                            and mt.team_id=l.queue_team_id and t.archived_at is null))
                   end))
             and (r.trigger<>'FIRST_RESPONSE' or not exists(
                select from outbound_send o where o.workspace_id=l.workspace_id and o.lead_id=l.id
                  and o.provider_accepted_at >= coalesce((select min(msg.received_at) from conversation_message msg
                      where msg.workspace_id=l.workspace_id and msg.lead_id=l.id and msg.direction='INBOUND'),l.created_at)))
             and (r.trigger<>'LEAD_ASSIGNED' or exists(
                select from lead_assignment a where a.workspace_id=l.workspace_id and a.lead_id=l.id
                  and a.membership_id=r.recipient_membership_id and a.assignment_role='PRIMARY'
                  and a.ended_at is null and a.id::text=r.alert_key))))
         and
         """+accessPolicy.leadPredicate(actor,"l");
 }

 public List<Map<String,Object>> reminders(String token,UUID wid) {
     var a=iam.require(token,wid,"VIEW_SALES_DATA");
     return db.query("""
         select r.id,r.task_id,r.trigger::text,r.created_at,r.read_at,l.id,coalesce(t.title,l.title)
         """+reminderSource(a)+" order by r.created_at desc",
         (r,n)->map("id",r.getObject(1),"taskId",r.getObject(2),"trigger",r.getString(3),"createdAt",r.getObject(4),
             "readAt",r.getObject(5),"leadId",r.getObject(6),"title",r.getString(7)),wid,a.membershipId());
 }

 @Transactional public Map<String,Object> readReminder(String token,UUID wid,UUID id) {
     var a=iam.require(token,wid,"VIEW_SALES_DATA");
     var lead=db.query("select l.id "+reminderSource(a)+" and r.id=?",(r,n)->r.getObject(1,UUID.class),
         wid,a.membershipId(),id).stream().findFirst().orElseThrow(this::hidden);
     db.update("update in_app_reminder set read_at=coalesce(read_at,current_timestamp) where workspace_id=? and id=?",wid,id);
     return Map.of("id",id,"read",true,"leadId",lead);
 }

 void notifyOwner(UUID wid,UUID lead,UUID member) {
     db.update("""
         insert into in_app_reminder(workspace_id,lead_id,recipient_membership_id,trigger,assignment_version,schedule_version,alert_key)
         select workspace_id,lead_id,membership_id,'LEAD_ASSIGNED',1,1,id::text from lead_assignment where workspace_id=?
             and lead_id=? and membership_id=? and assignment_role='PRIMARY' and ended_at is null on conflict do nothing
         """,wid,lead,member);
 }

 private int escalate(UUID wid, Instant now) {
     // Each policy revision and unassigned interval is independent. The unique key arbitrates racing workers.
     return db.update("""
         with due as (
             select l.workspace_id,l.id,l.queue_team_id,a.membership_id owner,p.id policy,p.kind,p.recipient,p.member_id,
                 p.revision,case when p.kind='UNASSIGNED' then extract(epoch from l.unassigned_since)::text else 'first' end episode
             from escalation_policy p join lead l on l.workspace_id=p.workspace_id and l.closed_at is null
             left join lead_assignment a on a.workspace_id=l.workspace_id and a.lead_id=l.id
                 and a.assignment_role='PRIMARY' and a.ended_at is null
             where p.workspace_id=? and p.enabled and (p.team_id is null or p.team_id=l.queue_team_id)
                 and case when p.kind='UNASSIGNED' then l.unassigned_since else coalesce(
                     (select min(m.received_at) from conversation_message m where m.workspace_id=l.workspace_id
                      and m.lead_id=l.id and m.direction='INBOUND'),l.created_at) end <= ?::timestamptz - p.minutes * interval '1 minute'
                 and (p.kind='UNASSIGNED' or not exists(select from outbound_send o where o.workspace_id=l.workspace_id
                     and o.lead_id=l.id and o.provider_accepted_at >= coalesce((select min(msg.received_at) from conversation_message msg
                      where msg.workspace_id=l.workspace_id and msg.lead_id=l.id and msg.direction='INBOUND'),l.created_at)))
         )
         insert into in_app_reminder(workspace_id,lead_id,recipient_membership_id,trigger,assignment_version,schedule_version,alert_key)
         select d.workspace_id,d.id,m.id,d.kind::reminder_trigger,1,d.revision,
             concat(d.policy,':',d.revision,':',d.episode)
         from due d join workspace_membership m on m.workspace_id=d.workspace_id and m.status='ACTIVE' and
             (case d.recipient when 'OWNER' then m.id=d.owner when 'MEMBER' then m.id=d.member_id
              else (m.role='WORKSPACE_ADMIN' and 'VIEW_SALES_DATA'=any(m.delegated_permissions))
                    or (m.role='SALES_MANAGER' and exists(select from manager_team mt join team t
                      on t.id=mt.team_id and t.workspace_id=mt.workspace_id where mt.workspace_id=m.workspace_id
                      and mt.manager_membership_id=m.id and mt.team_id=d.queue_team_id and t.archived_at is null)) end)
         on conflict do nothing
         """,wid,java.sql.Timestamp.from(now));
 }

 @Transactional public int process(UUID wid,Instant now){if(!iam.enabled(wid,"REMINDERS"))return 0;if(!db.queryForObject("select lifecycle='ACTIVE' from workspace where id=? for share",Boolean.class,wid))return 0;var tasks=db.query("select id,due_at from follow_up_task where workspace_id=? and status='OPEN' and needs_reassignment=false and due_at<=?",(r,n)->new Object[]{r.getObject(1,UUID.class),r.getTimestamp(2).toInstant()},wid,java.sql.Timestamp.from(now.plus(Duration.ofHours(24))));int created=escalate(wid,now);for(var row:tasks){UUID id=(UUID)row[0];if(currentEligible(id)){Instant d=(Instant)row[1];created+=remind(id,d.isAfter(now)?"UPCOMING":"OVERDUE");}}return created;}

 record TransferChange(UUID taskId,UUID membershipId,long version){}
 void validateTransfer(UUID wid,UUID lead,UUID next,UUID previous,boolean retain,List<TransferChange> changes){Set<UUID> selected=new HashSet<>();for(var c:changes){if(!selected.add(c.taskId))throw bad("A task can only be selected once");var row=raw(wid,lead,c.taskId);if(!row.status.equals("OPEN")||row.version!=c.version)throw staleTransfer();if(!futureEligible(wid,lead,c.membershipId,next,previous,retain))throw bad("A selected task assignee will not have lead access after transfer");}}
 void applyTransfer(UUID wid,UUID lead,UUID next,UUID previous,boolean retain,List<TransferChange> changes,IamService.Access actor){Set<UUID> selected=new HashSet<>();for(var c:changes){selected.add(c.taskId);var old=raw(wid,lead,c.taskId);db.update("update follow_up_task set assignee_membership_id=?,assignment_version=assignment_version+1,needs_reassignment=false,version=version+1,updated_at=current_timestamp where id=?",c.membershipId,c.taskId);history(wid,c.taskId,old.assignee,c.membershipId,actor.user().id());invalidate(c.taskId);assignmentReminder(wid,c.taskId);event(wid,lead,"TASK_REASSIGNED",actor,Map.of("taskId",c.taskId,"previousAssigneeMembershipId",old.assignee,"newAssigneeMembershipId",c.membershipId));}for(var t:db.query("select id,assignee_membership_id from follow_up_task where workspace_id=? and lead_id=? and status='OPEN'",(r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},wid,lead)){if(!selected.contains(t[0])&&!futureEligible(wid,lead,t[1],next,previous,retain)){db.update("update follow_up_task set needs_reassignment=true,version=version+1,updated_at=current_timestamp where id=?",t[0]);invalidate(t[0]);}}}
 private boolean futureEligible(UUID wid,UUID lead,UUID member,UUID next,UUID previous,boolean retain){if(!active(wid,member))return false;if(member.equals(next)||retain&&member.equals(previous))return true;return db.queryForObject("select count(*) from lead_assignment where workspace_id=? and lead_id=? and membership_id=? and assignment_role='COLLABORATOR' and ended_at is null",Integer.class,wid,lead,member)>0;}

 private List<Map<String,Object>> taskQuery(String where,Object...args){return db.query("select t.id,t.lead_id,t.title,t.task_type,t.priority::text,t.due_at,t.assignee_membership_id,u.display_name,t.status::text,t.needs_reassignment,t.completed_at,cu.display_name,t.cancelled_at,t.version,(t.status='OPEN' and t.due_at<current_timestamp) overdue,t.assignment_version,t.schedule_version,w.timezone from follow_up_task t join workspace w on w.id=t.workspace_id join workspace_membership m on m.id=t.assignee_membership_id and m.workspace_id=t.workspace_id join app_user u on u.id=m.user_id left join app_user cu on cu.id=t.completed_by "+where,(r,n)->map("id",r.getObject(1),"leadId",r.getObject(2),"title",r.getString(3),"taskType",r.getString(4),"priority",r.getString(5),"dueAt",r.getObject(6),"assigneeMembershipId",r.getObject(7),"assigneeLabel",r.getString(8),"status",r.getString(9),"needsReassignment",r.getBoolean(10),"completedAt",r.getObject(11),"completedByLabel",Objects.toString(r.getString(12),""),"cancelledAt",r.getObject(13),"version",r.getLong(14),"overdue",r.getBoolean(15),"assignmentVersion",r.getLong(16),"scheduleVersion",r.getLong(17),"workspaceTimezone",r.getString(18)),args);}
 private Map<String,Object> task(UUID wid,UUID id){return taskQuery("where t.workspace_id=? and t.id=?",wid,id).getFirst();}
 private record Raw(UUID assignee,Instant due,String status,long version){}
 private Raw raw(UUID wid,UUID lead,UUID id){return db.query("select assignee_membership_id,due_at,status::text,version from follow_up_task where workspace_id=? and lead_id=? and id=?",(r,n)->new Raw(r.getObject(1,UUID.class),r.getTimestamp(2).toInstant(),r.getString(3),r.getLong(4)),wid,lead,id).stream().findFirst().orElseThrow(this::hidden);}
 private void ensureEligible(UUID wid,UUID lead,UUID member){if(!eligible(wid,lead,member))throw bad("The assignee must be an active workspace member with access to this lead");}
 private boolean active(UUID wid,UUID member){return db.queryForObject("select count(*) from workspace_membership where workspace_id=? and id=? and status='ACTIVE'",Integer.class,wid,member)>0;}
 private boolean currentEligible(UUID task){return db.queryForObject("select count(*) from follow_up_task t join workspace_membership m on m.id=t.assignee_membership_id and m.workspace_id=t.workspace_id where t.id=? and t.status='OPEN' and not t.needs_reassignment and m.status='ACTIVE' and exists(select 1 from lead_assignment a where a.workspace_id=t.workspace_id and a.lead_id=t.lead_id and a.membership_id=m.id and a.ended_at is null)",Integer.class,task)>0;}
 private int remind(UUID id,String trigger){return db.update("insert into in_app_reminder(workspace_id,task_id,recipient_membership_id,trigger,assignment_version,schedule_version) select workspace_id,id,assignee_membership_id,?::reminder_trigger,assignment_version,schedule_version from follow_up_task where id=? and status='OPEN' and needs_reassignment=false on conflict do nothing",trigger,id);}
 UUID websiteTask(UUID wid,UUID lead,UUID assignee,OffsetDateTime due,String title){
     ensureEligible(wid,lead,assignee);
     UUID id=UUID.randomUUID();
     db.update("""
         insert into follow_up_task(id,workspace_id,lead_id,title,task_type,due_at,assignee_membership_id,website_generated)
         values(?,?,?,?,'Follow up',?,?,true)
         """,id,wid,lead,title,due,assignee);
     db.update("""
         insert into task_assignment_history(workspace_id,task_id,new_assignee_membership_id,website_generated)
         values(?,?,?,true)
         """,wid,id,assignee);
     db.update("""
         insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details)
         values(?,?,'TASK_CREATED','Website',jsonb_build_object('taskId',?::uuid,'title',?::text))
         """,wid,lead,id,title);
     assignmentReminder(wid,id);
     return id;
 }
 private void assignmentReminder(UUID wid,UUID id){if(currentEligible(id))remind(id,"ASSIGNED");}
 private void invalidate(UUID id){db.update("update in_app_reminder set invalidated_at=current_timestamp where task_id=? and invalidated_at is null",id);}
 private void invalidateSchedule(UUID id){db.update("update in_app_reminder set invalidated_at=current_timestamp where task_id=? and trigger in ('UPCOMING','OVERDUE') and invalidated_at is null",id);}
 private void history(UUID wid,UUID task,UUID previous,UUID next,UUID actor){db.update("insert into task_assignment_history(workspace_id,task_id,previous_assignee_membership_id,new_assignee_membership_id,actor_user_id) values(?,?,?,?,?)",wid,task,previous,next,actor);}
 private String priority(String p){try{return Enum.valueOf(Priority.class,p.toUpperCase()).name();}catch(Exception e){throw bad("Choose LOW, NORMAL, HIGH or URGENT priority");}}
 private enum Priority{LOW,NORMAL,HIGH,URGENT}
 private void event(UUID wid,UUID lead,String type,IamService.Access a,Object details){try{db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details) values(?,?,?::lead_activity_type,?,?,?::jsonb)",wid,lead,type,a.user().id(),a.user().name(),json.writeValueAsString(details));}catch(Exception e){throw new IllegalStateException(e);}}
 private static Map<String,Object> map(Object...v){var m=new LinkedHashMap<String,Object>();for(int i=0;i<v.length;i+=2)m.put((String)v[i],v[i+1]);return m;}
 private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}private static ApiException bad(String s){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",s);}private static ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","This item changed. Refresh and retry.");}private static ApiException staleTransfer(){return new ApiException(HttpStatus.CONFLICT,"STALE_TASK","A selected task changed since the transfer dialog was opened. Refresh and retry.");}
}
