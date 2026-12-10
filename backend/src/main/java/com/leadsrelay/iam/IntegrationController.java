package com.leadsrelay.iam;
import jakarta.servlet.http.*;import jakarta.validation.Valid;import jakarta.validation.constraints.*;import java.util.*;import org.springframework.http.*;import org.springframework.web.bind.annotation.*;
@RestController public class IntegrationController{
 private final IntegrationService service;IntegrationController(IntegrationService service){this.service=service;}
 record Link(@NotNull UUID leadId,@NotBlank @Size(max=1000)String reason){}record Replay(@NotBlank @Size(max=1000)String reason){}record Connection(@NotBlank String appEnvironment,@NotBlank String assetId,@NotBlank String name){}
 @PostMapping(value="/api/webhooks/fixture/{environment}",consumes=MediaType.APPLICATION_JSON_VALUE) ResponseEntity<?> fixture(@PathVariable String environment,@RequestHeader(value="X-Fixture-Signature",required=false)String signature,@RequestBody byte[] body){return ResponseEntity.accepted().body(service.receiveFixture(environment,signature,body));}
 @GetMapping("/api/workspaces/{wid}/inbox")Object inbox(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="TEAM")String view,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="25")int size){return service.inbox(token(r),wid,view,page,size);}
 @GetMapping("/api/workspaces/{wid}/inbox/{id}")Object thread(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestParam(defaultValue="0")int page,@RequestParam(defaultValue="50")int size){return service.thread(token(r),wid,id,page,size);}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/read")@ResponseStatus(HttpStatus.NO_CONTENT)void read(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){service.read(token(r),wid,id);}
 @PostMapping("/api/workspaces/{wid}/inbox/{id}/link")@ResponseStatus(HttpStatus.NO_CONTENT)void link(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody Link b){service.link(token(r),wid,id,b.leadId,b.reason);}
 @GetMapping("/api/workspaces/{wid}/integrations/health")Object health(HttpServletRequest r,@PathVariable UUID wid){return service.health(token(r),wid);}
 @GetMapping("/api/workspaces/{wid}/integrations/failures")Object failures(HttpServletRequest r,@PathVariable UUID wid){return service.failures(token(r),wid);}
 @PostMapping("/api/workspaces/{wid}/integrations/failures/{id}/replay")@ResponseStatus(HttpStatus.NO_CONTENT)void replay(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody Replay b){service.replay(token(r),wid,id,b.reason);}
 @PostMapping("/api/workspaces/{wid}/integrations/fixture")Object connect(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody Connection b){return service.createFixtureConnection(token(r),wid,b.appEnvironment,b.assetId,b.name);}
 private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
