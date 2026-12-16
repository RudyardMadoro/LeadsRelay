package com.leadsrelay.iam;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/workspaces/{wid}")
public class WorkController {
 private final WorkService work; WorkController(WorkService work){this.work=work;}
 record NoteInput(@NotBlank @Size(max=10000) String body){}
 record TaskInput(@NotBlank @Size(max=300) String title,@NotBlank @Size(max=100) String taskType,@NotBlank String priority,@NotNull LocalDateTime dueLocal,@NotNull UUID assigneeMembershipId){}
 record TaskUpdate(@NotBlank @Size(max=300) String title,@NotBlank @Size(max=100) String taskType,@NotBlank String priority,@NotNull LocalDateTime dueLocal,@NotNull UUID assigneeMembershipId,@NotNull @PositiveOrZero Long version){}
 record VersionInput(@NotNull @PositiveOrZero Long version){}
 @GetMapping("/leads/{lead}/notes") Object notes(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead){return work.notes(token(r),wid,lead);}
 @PostMapping("/leads/{lead}/notes") @ResponseStatus(HttpStatus.CREATED)
 Object addNote(HttpServletRequest r, @PathVariable UUID wid, @PathVariable UUID lead, @Valid @RequestBody NoteInput b,
                @RequestHeader(value="Idempotency-Key", required=false) UUID requestId) {
     return work.addNote(token(r), wid, lead, b.body, requestId);
 }
 @PutMapping("/leads/{lead}/notes/{id}") Object editNote(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@PathVariable UUID id,@Valid @RequestBody NoteInput b,@RequestParam long version){return work.editNote(token(r),wid,lead,id,b.body,version);}
 @DeleteMapping("/leads/{lead}/notes/{id}") Object redactNote(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@PathVariable UUID id,@RequestParam long version){return work.redactNote(token(r),wid,lead,id,version);}
 @GetMapping("/leads/{lead}/tasks") Object tasks(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead){return work.leadTasks(token(r),wid,lead);}
 @GetMapping("/leads/{lead}/task-assignees") Object assignees(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead){return work.assignees(token(r),wid,lead);}
 @PostMapping("/leads/{lead}/tasks") @ResponseStatus(HttpStatus.CREATED) Object createTask(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@Valid @RequestBody TaskInput b){return work.createTask(token(r),wid,lead,b.title,b.taskType,b.priority,b.dueLocal,b.assigneeMembershipId);}
 @PutMapping("/leads/{lead}/tasks/{id}") Object updateTask(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@PathVariable UUID id,@Valid @RequestBody TaskUpdate b){return work.updateTask(token(r),wid,lead,id,b.title,b.taskType,b.priority,b.dueLocal,b.assigneeMembershipId,b.version);}
 @PostMapping("/leads/{lead}/tasks/{id}/complete") Object complete(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@PathVariable UUID id,@Valid @RequestBody VersionInput b){return work.finish(token(r),wid,lead,id,b.version,true);}
 @PostMapping("/leads/{lead}/tasks/{id}/cancel") Object cancel(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID lead,@PathVariable UUID id,@Valid @RequestBody VersionInput b){return work.finish(token(r),wid,lead,id,b.version,false);}
 @GetMapping("/tasks/mine") Object mine(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="all") String state){return work.mine(token(r),wid,state);}
 @GetMapping("/reminders") Object reminders(HttpServletRequest r,@PathVariable UUID wid){return work.reminders(token(r),wid);}
 @PostMapping("/reminders/{id}/read") Object read(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){return work.readReminder(token(r),wid,id);}
 @PostMapping("/reminders/process") Object process(HttpServletRequest r,@PathVariable UUID wid){work.requireManager(token(r),wid);return Map.of("created",work.process(wid,Instant.now()));}
 private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
