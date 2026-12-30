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
    record ContactInput(@NotBlank @Size(max=200) String displayName,@Size(max=200) String companyName,@Email @Size(max=320) String email,@Size(max=100) String phone,@Size(max=31) String instagramUsername,
            @Size(max=200) String city,@Size(max=200) String region,@Size(max=200) String country){}
    record CreateLead(UUID contactId,@Valid ContactInput contact,@NotNull UUID serviceId,@NotBlank @Size(max=300) String title,@Size(max=10000) String summary,@Size(max=100) String marketingChannel,@Size(max=200) String campaign,@Valid MessagingConsentService.Evidence consent,
            UUID ownerMembershipId,UUID pipelineId,@Size(max=500) Map<UUID,Object> customValues){}
    record FieldInput(@NotNull @PositiveOrZero Long version,@NotNull @Size(max=500) Map<UUID,Object> customValues){}
    record StageInput(@NotBlank String stage,@Size(max=10000) String qualificationSummary,@NotNull @PositiveOrZero Long version){}
    record WinInput(@Size(max=10000) String qualificationSummary,@NotNull @PositiveOrZero Long version,CommissionPlan.Closing sale){}
    record ReasonInput(@NotBlank @Size(max=10000) String reason,@NotNull @PositiveOrZero Long version,@Size(max=10000) String qualificationSummary){}
    record AssignmentInput(@NotNull UUID membershipId,@NotNull @PositiveOrZero Long version){}
    record TaskTransfer(@NotNull UUID taskId,@NotNull UUID membershipId,@NotNull @PositiveOrZero Long version){}
    record TransferInput(@NotNull UUID membershipId,@NotBlank @Size(max=1000) String reason,boolean retainPreviousAsCollaborator,@NotNull @PositiveOrZero Long version,List<@Valid TaskTransfer> taskReassignments){}

    @GetMapping("/services") Object services(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="false")boolean includeInactive){return leads.services(token(r),wid,includeInactive);}
    @PostMapping("/services") @ResponseStatus(HttpStatus.CREATED) Object createService(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody ServiceInput b){return leads.createService(token(r),wid,b.name);}
    @DeleteMapping("/services/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void deactivate(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){leads.deactivateService(token(r),wid,id);}
    @GetMapping("/contacts") Object contacts(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="")String search){return leads.findContacts(token(r),wid,search);}
    @GetMapping("/contacts/duplicates") Object duplicates(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String email,@RequestParam(required=false)String phone){return leads.duplicates(token(r),wid,email,phone);}
    @GetMapping("/contacts/{id}/leads") Object related(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(required=false)UUID serviceId){return leads.related(token(r),wid,id,serviceId);}
    @PostMapping("/leads") @ResponseStatus(HttpStatus.CREATED) Object create(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody CreateLead b,@RequestHeader(value="Idempotency-Key",required=false)String key){var c=b.contact==null?null:new LeadService.ContactInput(b.contact.displayName,b.contact.companyName,b.contact.email,b.contact.phone,b.contact.instagramUsername,b.contact.city,b.contact.region,b.contact.country);return leads.create(token(r),wid,new LeadService.Create(b.contactId,c,b.serviceId,b.title,b.summary,b.marketingChannel,b.campaign,b.ownerMembershipId,b.pipelineId,b.customValues),key,b.consent);}
    @PostMapping("/leads/{id}/fields") Object fields(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,
            @Valid @RequestBody FieldInput input) {
        return leads.editFields(token(r),wid,id,input.version(),input.customValues());
    }
    @GetMapping("/leads/{id}") Object detail(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){return leads.detail(token(r),wid,id);}
    @GetMapping("/leads/{id}/activity") Object activity(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return leads.timeline(token(r),wid,id,page,size);}
    @GetMapping("/assignments/eligible") Object eligible(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)UUID leadId,
        @RequestParam(defaultValue="")String search,@RequestParam(required=false)UUID serviceId){
        return leads.eligibleManaged(token(r),wid,leadId,search,serviceId);
    }
    @GetMapping("/queues/unassigned")
    Object queue(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="")String search,
                 @RequestParam(required=false)UUID serviceId,@RequestParam(defaultValue="0")int page,
                 @RequestParam(defaultValue="25")int size,@RequestParam(required=false)UUID teamId,
                 @RequestParam(required=false)String channel,@RequestParam(required=false)String reason,
                 @RequestParam(defaultValue="0")int waitingMinutes,@RequestParam(defaultValue="false")boolean workspaceQueue) {
        return leads.unassigned(token(r),wid,search,serviceId,page,size,teamId,channel,reason,waitingMinutes,workspaceQueue);
    }
    @PostMapping("/leads/{id}/claim") Object claim(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody WinInput b){return leads.claim(token(r),wid,id,b.version);}
    @PostMapping("/leads/{id}/owner") Object assignOwner(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody AssignmentInput b){return leads.assignOwner(token(r),wid,id,b.membershipId,b.version);}
    @PostMapping("/leads/{id}/collaborators") Object addCollaborator(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody AssignmentInput b){return leads.addCollaborator(token(r),wid,id,b.membershipId,b.version);}
    @DeleteMapping("/leads/{id}/collaborators/{membershipId}") Object removeCollaborator(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@PathVariable UUID membershipId,@RequestParam long version){return leads.removeCollaborator(token(r),wid,id,membershipId,version);}
    @PostMapping("/leads/{id}/transfer") Object transfer(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody TransferInput b){var changes=Objects.requireNonNullElse(b.taskReassignments,List.<TaskTransfer>of()).stream().map(x->new WorkService.TransferChange(x.taskId,x.membershipId,x.version)).toList();return leads.transfer(token(r),wid,id,b.membershipId,b.reason,b.retainPreviousAsCollaborator,b.version,changes);}
    @PostMapping("/leads/{id}/stage") Object stage(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody StageInput b){return leads.moveAuthorized(token(r),wid,id,b.stage,b.qualificationSummary,b.version);}
    @PostMapping("/leads/{id}/won") Object won(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody WinInput b){return leads.closeSale(token(r),wid,id,b.qualificationSummary,b.version,b.sale);}
    @PostMapping("/leads/{id}/lost") Object lost(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody ReasonInput b){return leads.lose(token(r),wid,id,b.reason,b.version,b.qualificationSummary);}
    @PostMapping("/leads/{id}/reopen") Object reopen(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody ReasonInput b){return leads.reopen(token(r),wid,id,b.reason,b.version,b.qualificationSummary);}
    @GetMapping("/pipeline") Object pipeline(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String search,@RequestParam(required=false)UUID serviceId,@RequestParam(required=false)String intakeSource,@RequestParam(required=false)String campaign,
            @RequestParam(required=false) UUID pipelineId,@RequestParam(required=false) UUID stageId,
            @RequestParam(required=false) UUID customFieldId,@RequestParam(required=false) String customValue) {
        return leads.scopedPipeline(token(r),wid,search,serviceId,intakeSource,campaign,
            new LeadService.LeadFilter(pipelineId,stageId,customFieldId,customValue));
    }
    @GetMapping("/leads") Object list(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(required=false)String search,
        @RequestParam(required=false)UUID serviceId,@RequestParam(required=false)String intakeSource,@RequestParam(required=false)String campaign,
        @RequestParam(required=false)String status,@RequestParam(defaultValue="false")boolean assignedToMe,@RequestParam(defaultValue="0")int page,
        @RequestParam(defaultValue="25")int size,@RequestParam(required=false)String pageId,@RequestParam(required=false)String formId,
        @RequestParam(required=false)java.time.LocalDate submittedFrom,@RequestParam(required=false)java.time.LocalDate submittedTo,
        @RequestParam(required=false) UUID pipelineId,@RequestParam(required=false) UUID stageId,
        @RequestParam(required=false) UUID customFieldId,@RequestParam(required=false) String customValue) {
        return leads.scopedList(token(r),wid,search,serviceId,intakeSource,campaign,status,page,size,assignedToMe,pageId,formId,submittedFrom,submittedTo,
            new LeadService.LeadFilter(pipelineId,stageId,customFieldId,customValue));
    }
    private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
