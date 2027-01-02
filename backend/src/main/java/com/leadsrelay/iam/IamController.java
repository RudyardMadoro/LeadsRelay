package com.leadsrelay.iam;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class IamController {
    private final PlatformEvents events;
    private final IamService iam;
    private final boolean secureCookie;
    IamController(PlatformEvents events,IamService iam,@Value("${server.servlet.session.cookie.secure:false}") boolean secureCookie){this.events=events;this.iam=iam;this.secureCookie=secureCookie;}

    record Bootstrap(@NotBlank String workspaceName,@Pattern(regexp="[a-z0-9-]{2,100}") String slug,@Email String email,@NotBlank String displayName,@Size(min=12,max=200) String password){}
    record Login(@Email String email,@NotBlank String password){}
    record WorkspaceChoice(@NotNull UUID workspaceId){}
    record TeamInput(@NotBlank @Size(max=200) String name){}
    record Reason(@Size(max=1000) String reason){}
    record Assignment(@NotNull UUID membershipId,boolean manager){}
    record Invite(@NotBlank @Email @Size(max=320) String email,@NotBlank String role,Set<String> permissions,List<UUID> teamIds){Invite{permissions=permissions==null?Set.of():Set.copyOf(permissions);teamIds=teamIds==null?List.of():List.copyOf(teamIds);}}
    record Accept(@NotBlank String token){}
    record RoleChange(@NotBlank String role,Set<String> permissions,@Size(max=1000) String reason){RoleChange{permissions=permissions==null?Set.of():Set.copyOf(permissions);}}

    @PostMapping("/bootstrap") @ResponseStatus(HttpStatus.CREATED)
    Object bootstrap(@RequestHeader(value="X-Bootstrap-Secret",required=false)String secret,@Valid @RequestBody Bootstrap b){return iam.bootstrap(secret,b.workspaceName,b.slug,b.email,b.displayName,b.password);}
    @PostMapping("/auth/login") Object login(HttpServletRequest request,@Valid @RequestBody Login l,HttpServletResponse response){
        events.limit("login:"+request.getRemoteAddr(),100);
        try { return session(iam.login(l.email,l.password),response); }
        catch(ApiException failure) {
            if(iam.pending(l.email,l.password)) return Map.of("pending",true);
            throw failure;
        }
    }
    Object session(IamService.Token t,HttpServletResponse response){var c=new Cookie(IamService.COOKIE,t.value());c.setHttpOnly(true);c.setSecure(secureCookie);c.setPath("/");c.setMaxAge((int)Duration.between(java.time.OffsetDateTime.now(),t.expiresAt()).toSeconds());c.setAttribute("SameSite","Lax");response.addCookie(c);return Map.of("expiresAt",t.expiresAt());}
    @PostMapping("/auth/logout") @ResponseStatus(HttpStatus.NO_CONTENT) void logout(HttpServletRequest request,HttpServletResponse response){iam.logout(token(request));var c=new Cookie(IamService.COOKIE,"");c.setHttpOnly(true);c.setPath("/");c.setMaxAge(0);response.addCookie(c);}
    @GetMapping("/auth/me") Object me(HttpServletRequest r) {
        try { return iam.me(token(r)); }
        catch(ApiException e) {
            if(e.status()==HttpStatus.UNAUTHORIZED && "true".equals(r.getParameter("optional"))) return null;
            throw e;
        }
    }
    @PostMapping("/auth/workspace") @ResponseStatus(HttpStatus.NO_CONTENT) void workspace(HttpServletRequest r,@Valid @RequestBody WorkspaceChoice c){iam.switchWorkspace(token(r),c.workspaceId);}

    @GetMapping("/workspaces/{wid}/members") Object members(HttpServletRequest r,@PathVariable UUID wid){return iam.members(token(r),wid);}
    @PatchMapping("/workspaces/{wid}/members/{mid}/suspend") @ResponseStatus(HttpStatus.NO_CONTENT) void suspend(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID mid,@RequestBody(required=false) Reason reason){iam.membershipState(token(r),wid,mid,true,reason==null?null:reason.reason);}
    @PatchMapping("/workspaces/{wid}/members/{mid}/reactivate") @ResponseStatus(HttpStatus.NO_CONTENT) void reactivate(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID mid,@RequestBody(required=false) Reason reason){iam.membershipState(token(r),wid,mid,false,reason==null?null:reason.reason);}
    @PatchMapping("/workspaces/{wid}/members/{mid}/role") @ResponseStatus(HttpStatus.NO_CONTENT) void role(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID mid,@Valid @RequestBody RoleChange b){iam.changeRole(token(r),wid,mid,b.role,b.permissions,b.reason);}

    @GetMapping("/workspaces/{wid}/teams") Object teams(HttpServletRequest r,@PathVariable UUID wid){return iam.teams(token(r),wid);}
    @PostMapping("/workspaces/{wid}/teams") @ResponseStatus(HttpStatus.CREATED) Object createTeam(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody TeamInput b){return iam.createTeam(token(r),wid,b.name);}
    @PatchMapping("/workspaces/{wid}/teams/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void renameTeam(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody TeamInput b){iam.renameTeam(token(r),wid,id,b.name);}
    @DeleteMapping("/workspaces/{wid}/teams/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void archiveTeam(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestBody(required=false) Reason b){iam.archiveTeam(token(r),wid,id,b==null?null:b.reason);}
    @DeleteMapping("/workspaces/{wid}/teams/{id}/assignments/{member}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeTeamMember(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,
                          @PathVariable UUID member,@RequestParam(defaultValue="false") boolean manager) {
        iam.removeTeamMember(token(r),wid,id,member,manager);
    }
    @PostMapping("/workspaces/{wid}/teams/{id}/assignments") @ResponseStatus(HttpStatus.NO_CONTENT) void assignTeam(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@Valid @RequestBody Assignment b){iam.assignTeam(token(r),wid,id,b.membershipId,b.manager);}

    @PostMapping("/workspaces/{wid}/invitations") @ResponseStatus(HttpStatus.CREATED) Object invite(HttpServletRequest r,@PathVariable UUID wid,@Valid @RequestBody Invite b){return iam.invite(token(r),wid,b.email,b.role,b.permissions,b.teamIds);}
    @PostMapping("/workspaces/{wid}/invitations/{id}/resend") Object resend(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id){return iam.resend(token(r),wid,id);}
    @DeleteMapping("/workspaces/{wid}/invitations/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void revoke(HttpServletRequest r,@PathVariable UUID wid,@PathVariable UUID id,@RequestBody(required=false) Reason b){iam.revokeInvite(token(r),wid,id,b==null?null:b.reason);}
    @PostMapping("/invitations/accept") Object accept(HttpServletRequest r,@Valid @RequestBody Accept b){return iam.accept(token(r),b.token);}
    @GetMapping("/workspaces/{wid}/audit") Object audit(HttpServletRequest r,@PathVariable UUID wid,@RequestParam(defaultValue="50")int limit,@RequestParam(defaultValue="0")int offset){return iam.audit(token(r),wid,limit,offset);}

    private String token(HttpServletRequest r){if(r.getCookies()!=null)for(Cookie c:r.getCookies())if(IamService.COOKIE.equals(c.getName()))return c.getValue();return null;}
}
