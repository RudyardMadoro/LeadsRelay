package com.leadsrelay.iam;
import jakarta.servlet.http.*;import jakarta.validation.Valid;import jakarta.validation.constraints.*;import java.util.*;import org.springframework.http.*;import org.springframework.web.bind.annotation.*;
@RestController public class IntegrationController{
 private final IntegrationService service;IntegrationController(IntegrationService service){this.service=service;}
 record Link(@NotNull UUID leadId,@NotBlank @Size(max=1000)String reason,UUID expectedLeadId,boolean expectUnlinked){}record Replay(@NotBlank @Size(max=1000)String reason){}record Connection(@NotBlank String appEnvironment,@NotBlank String assetId,@NotBlank String name){}
 record WhatsAppConnection(@NotBlank String wabaId,@NotBlank String phoneNumberId,@NotBlank String environment,@NotBlank String accessToken,boolean productionApproved){}
 record WhatsAppReconnect(@NotBlank String accessToken,boolean productionApproved){}
 record ReviewResolution(@NotBlank String action,UUID leadId,UUID contactId,UUID serviceId,@Size(max=300)String title,@NotBlank @Size(max=1000)String reason,@PositiveOrZero long version){}
 record Reply(@Size(max=120)String requestId,@NotBlank String kind,@Size(max=4096)String text,@Size(max=512)String templateName,@Size(max=50)String language,Map<String,String> parameters,@Size(max=64)String templateVersion,UUID replyToMessageId){}
 record MessagingPreference(@NotBlank String preference,@NotBlank String scope,@NotBlank @Size(max=1000)String reason,String source,java.time.Instant evidenceAt){}
 @PostMapping(value="/api/webhooks/fixture/{environment}",consumes=MediaType.APPLICATION_JSON_VALUE) ResponseEntity<?> fixture(@PathVariable String environment,@RequestHeader(value="X-Fixture-Signature",required=false)String signature,@RequestBody byte[] body){return ResponseEntity.accepted().body(service.receiveFixture(environment,signature,body));}
 @GetMapping(value="/api/webhooks/meta/whatsapp",produces=MediaType.TEXT_PLAIN_VALUE)String verifyWhatsApp(@RequestParam(name="hub.mode",required=false)String mode,@RequestParam(name="hub.challenge",required=false)String challenge,@RequestParam(name="hub.verify_token",required=false)String verifyToken){return service.verifyWhatsAppCallback(mode,challenge,verifyToken);}
 @PostMapping(value="/api/webhooks/meta/whatsapp",consumes=MediaType.APPLICATION_JSON_VALUE)ResponseEntity<?> whatsApp(@RequestHeader(value="X-Hub-Signature-256",required=false)String signature,@RequestBody byte[] body){return ResponseEntity.ok(service.receiveWhatsApp(signature,body));}
 @GetMapping("/api/workspaces/{wid}/inbox")Object inbox(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="TEAM")String view,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size,@RequestParam(required=false) UUID leadId,
     @RequestParam(required=false) String channel,@RequestParam(required=false) UUID connectionId,
     @RequestParam(required=false) String search,@RequestParam(required=false) UUID contactId){
     return service.inbox(token(r),wid,view,page,size,leadId,channel,connectionId,search,contactId);
 }
 @GetMapping("/api/workspaces/{wid}/inbox/unread") Object unread(HttpServletRequest r,@PathVariable UUID wid){
     return service.unread(token(r),wid);
 }
 @GetMapping("/api/workspaces/{wid}/inbox/{id}/avatar") ResponseEntity<byte[]> avatar(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){
     return service.avatar(token(r),wid,id);
 }
 @GetMapping("/api/workspaces/{wid}/inbox/{id}")Object thread(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="50")int size){return service.thread(token(r),wid,id,page,size);}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/read")@ResponseStatus(HttpStatus.NO_CONTENT)void read(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){service.read(token(r),wid,id);}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/link")@ResponseStatus(HttpStatus.NO_CONTENT)void link(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody Link b){service.link(token(r),wid,id,b.leadId,b.reason,b.expectedLeadId,b.expectUnlinked);}
 @GetMapping("/api/workspaces/{wid}/inbox/{id}/reply-eligibility")Object replyEligibility(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(defaultValue="false")boolean refreshTemplates){return service.replyEligibility(token(r),wid,id,refreshTemplates);}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/replies")Object reply(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false)String requestId,@Valid @RequestBody Reply b){String stable=requestId==null?b.requestId:requestId;return service.queueReply(token(r),wid,id,new WhatsAppOutboundService.Reply(stable,b.kind,b.text,b.templateName,b.language,b.parameters,b.templateVersion,b.replyToMessageId));}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/messaging-preferences")Object preference(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody MessagingPreference b){return service.recordMessagingPreference(token(r),wid,id,b.preference,b.scope,b.reason,b.source,b.evidenceAt);}
 @GetMapping("/api/workspaces/{wid}/integrations/health")Object health(HttpServletRequest r,@PathVariable UUID wid){return service.health(token(r),wid);}
 @GetMapping("/api/workspaces/{wid}/integrations/failures")Object failures(HttpServletRequest r,@PathVariable UUID wid){return service.failures(token(r),wid);}
 @PostMapping("/api/workspaces/{wid}/integrations/failures/{id}/replay")@ResponseStatus(HttpStatus.NO_CONTENT)void replay(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody Replay b){service.replay(token(r),wid,id,b.reason);}
 @PostMapping("/api/workspaces/{wid}/integrations/fixture")Object connect(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody Connection b){return service.createFixtureConnection(token(r),wid,b.appEnvironment,b.assetId,b.name);}
 @PostMapping("/api/workspaces/{wid}/integrations/whatsapp")Object connectWhatsApp(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody WhatsAppConnection b){return service.connectWhatsApp(token(r),wid,b.wabaId,b.phoneNumberId,b.environment,b.accessToken,b.productionApproved);}
 @PostMapping("/api/workspaces/{wid}/integrations/whatsapp/{id}/reconnect")Object reconnectWhatsApp(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody WhatsAppReconnect b){return service.reconnectWhatsApp(token(r),wid,id,b.accessToken,b.productionApproved);}
 @GetMapping("/api/workspaces/{wid}/integrations/reviews")Object reviews(HttpServletRequest r,@PathVariable UUID wid){return service.reviews(token(r),wid);}
 @PostMapping("/api/workspaces/{wid}/integrations/reviews/{id}/resolve")Object resolveReview(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody ReviewResolution b){return service.resolveReview(token(r),wid,id,b.action,b.leadId,b.contactId,b.serviceId,b.title,b.reason,b.version);}
 @GetMapping("/api/workspaces/{wid}/attachments/{id}")ResponseEntity<byte[]> attachment(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){return service.attachment(token(r),wid,id);}
 private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
