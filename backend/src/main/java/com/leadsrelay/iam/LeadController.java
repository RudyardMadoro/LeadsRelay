package com.leadsrelay.iam;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}")
public class LeadController {
    private final LeadService leads;
    LeadController(LeadService leads){this.leads=leads;}
    record ServiceInput(@NotBlank @Size(max=200) String name){}
    record ContactInput(@NotBlank @Size(max=200) String displayName,@Size(max=200) String companyName,@Email @Size(max=320) String email,@Size(max=100) String phone,@Size(max=31) String instagramUsername){}
    record CreateLead(UUID contactId,@Valid ContactInput contact,@NotNull UUID serviceId,@NotBlank @Size(max=300) String title,@Size(max=10000) String summary,@Size(max=100) String marketingChannel,@Size(max=200) String campaign,@Valid MessagingConsentService.Evidence consent){}
    record StageInput(@NotBlank String stage,@Size(max=10000) String qualificationSummary,@NotNull @PositiveOrZero Long version){}
    record WinInput(@Size(max=10000) String qualificationSummary,@NotNull @PositiveOrZero Long version){}
    record ReasonInput(@NotBlank @Size(max=10000) String reason,@NotNull @PositiveOrZero Long version){}
    record AssignmentInput(@NotNull UUID membershipId,@NotNull @PositiveOrZero Long version){}
    record TaskTransfer(@NotNull UUID taskId,@NotNull UUID membershipId,@NotNull @PositiveOrZero Long version){}
    record TransferInput(@NotNull UUID membershipId,@NotBlank @Size(max=1000) String reason,boolean retainPreviousAsCollaborator,@NotNull @PositiveOrZero Long version,List<@Valid TaskTransfer> taskReassignments){}

    @GetMapping("/services") Object services(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="false")boolean includeInactive){return leads.services(token(r),wid,includeInactive);}
    @PostMapping("/services") @ResponseStatus(HttpStatus.CREATED) Object createService(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody ServiceInput b){return leads.createService(token(r),wid,b.name);}
    @DeleteMapping("/services/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void deactivate(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){leads.deactivateService(token(r),wid,id);}
    @GetMapping("/contacts") Object contacts(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="")String search){return leads.findContacts(token(r),wid,search);}
    @GetMapping("/contacts/duplicates") Object duplicates(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String email,@RequestParam(required=false)String phone){return leads.duplicates(token(r),wid,email,phone);}
    @GetMapping("/contacts/{id}/leads") Object related(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(required=false)UUID serviceId){return leads.related(token(r),wid,id,serviceId);}
    @PostMapping("/leads") @ResponseStatus(HttpStatus.CREATED) Object create(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody CreateLead b,@RequestHeader(value="Idempotency-Key",required=false)String key){var c=b.contact==null?null:new LeadService.ContactInput(b.contact.displayName,b.contact.companyName,b.contact.email,b.contact.phone,b.contact.instagramUsername);return leads.create(token(r),wid,new LeadService.Create(b.contactId,c,b.serviceId,b.title,b.summary,b.marketingChannel,b.campaign),key,b.consent);}
    @GetMapping("/leads/{id}") Object detail(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){return leads.detail(token(r),wid,id);}
    @GetMapping("/leads/{id}/activity") Object activity(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return leads.timeline(token(r),wid,id,page,size);}
    @GetMapping("/assignments/eligible") Object eligible(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)UUID leadId,@RequestParam(defaultValue="")String search){return leads.eligibleManaged(token(r),wid,leadId,search);}
    @GetMapping("/queues/unassigned") Object queue(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="")String search,@RequestParam(required=false)UUID serviceId,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return leads.unassigned(token(r),wid,search,serviceId,page,size);}
    @PostMapping("/leads/{id}/claim") Object claim(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody WinInput b){return leads.claim(token(r),wid,id,b.version);}
    @PostMapping("/leads/{id}/owner") Object assignOwner(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody AssignmentInput b){return leads.assignOwner(token(r),wid,id,b.membershipId,b.version);}
    @PostMapping("/leads/{id}/collaborators") Object addCollaborator(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody AssignmentInput b){return leads.addCollaborator(token(r),wid,id,b.membershipId,b.version);}
    @DeleteMapping("/leads/{id}/collaborators/{membershipId}") Object removeCollaborator(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@PathVariable UUID membershipId,@RequestParam long version){return leads.removeCollaborator(token(r),wid,id,membershipId,version);}
    @PostMapping("/leads/{id}/transfer") Object transfer(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody TransferInput b){var changes=Objects.requireNonNullElse(b.taskReassignments,List.<TaskTransfer>of()).stream().map(x->new WorkService.TransferChange(x.taskId,x.membershipId,x.version)).toList();return leads.transfer(token(r),wid,id,b.membershipId,b.reason,b.retainPreviousAsCollaborator,b.version,changes);}
    @PostMapping("/leads/{id}/stage") Object stage(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody StageInput b){return leads.moveAuthorized(token(r),wid,id,b.stage,b.qualificationSummary,b.version);}
    @PostMapping("/leads/{id}/won") Object won(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody WinInput b){return leads.winAuthorized(token(r),wid,id,b.qualificationSummary,b.version);}
    @PostMapping("/leads/{id}/lost") Object lost(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody ReasonInput b){return leads.loseAuthorized(token(r),wid,id,b.reason,b.version);}
    @PostMapping("/leads/{id}/reopen") Object reopen(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody ReasonInput b){return leads.reopenAuthorized(token(r),wid,id,b.reason,b.version);}
    @GetMapping("/pipeline") Object pipeline(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String search,@RequestParam(required=false)UUID serviceId,@RequestParam(required=false)String intakeSource,@RequestParam(required=false)String campaign){return leads.scopedPipeline(token(r),wid,search,serviceId,intakeSource,campaign);}
    @GetMapping("/leads") Object list(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String search,
        @RequestParam(required=false)UUID serviceId,@RequestParam(required=false)String intakeSource,@RequestParam(required=false)String campaign,
        @RequestParam(required=false)String status,@RequestParam(defaultValue="false")boolean assignedToMe,@RequestParam(defaultValue="0")int page,
        @RequestParam(defaultValue="25")int size,@RequestParam(required=false)String pageId,@RequestParam(required=false)String formId,
        @RequestParam(required=false)java.time.LocalDate submittedFrom,@RequestParam(required=false)java.time.LocalDate submittedTo) {
        return leads.scopedList(token(r),wid,search,serviceId,intakeSource,campaign,status,page,size,assignedToMe,pageId,formId,submittedFrom,submittedTo);
    }
    private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
