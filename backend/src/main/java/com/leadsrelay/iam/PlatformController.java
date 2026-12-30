package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform")
class PlatformController {
    private final JdbcTemplate db;
    private final PlatformSecurity security;
    private final PlatformDirectory directory;
    private final PlatformEvents events;
    private final RegistrationController registration;
    @Value("${app.invitation-hours}") int hours;

    PlatformController(JdbcTemplate db,PlatformSecurity security,PlatformDirectory directory,PlatformEvents events,RegistrationController registration) {
        this.db=db; this.security=security; this.directory=directory; this.events=events; this.registration=registration;
    }
    record Challenge(@NotBlank @Size(max=200) String password,@NotNull @Pattern(regexp="[0-9]{6}") String code) {}
    record Action(@NotBlank String action,@NotBlank @Size(max=1000) String reason,@NotNull Long version) {}
    record Settings(@NotNull Boolean enabled,@NotNull Boolean manual,
        @Min(5) @Max(1440) int verify_minutes,@Min(1) @Max(720) int invite_hours,
        @Min(5) @Max(500) int rate,@Email @NotBlank @Size(max=320) String support,@NotNull Long version) {}

    @PostMapping("/authenticate")
    void unlock(@CookieValue(name=IamService.COOKIE,required=false) String raw,@Valid @RequestBody Challenge challenge) {
        security.unlock(raw,challenge.password,challenge.code);
    }
    @GetMapping("/{section}")
    Object list(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable String section,@RequestParam Map<String,String> filters) {
        security.require(raw,false);
        return switch(section) {
            case "overview" -> directory.overview(filters);
            case "settings" -> policy();
            default -> directory.list(section,filters);
        };
    }
    @GetMapping("/businesses/{id}")
    Object business(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable UUID id) {
        UUID actor=security.require(raw,false);
        var data=directory.details(id);
        events.record(actor,null,id,"BUSINESS_VIEWED",null,null,null);
        return data;
    }
    @GetMapping("/users/{id}")
    Object user(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable UUID id) {
        UUID actor=security.require(raw,false);
        events.record(actor,null,id,"USER_VIEWED",null,null,null);
        return Map.of("memberships",db.queryForList("""
            select w.name business,w.lifecycle,m.role::text,m.status::text membership from workspace_membership m
            join workspace w on m.workspace_id=w.id where m.user_id=? order by w.name
            """,id));
    }

    private Map<String,Object> policy() {
        return db.queryForMap("select enabled,manual,verify_minutes,coalesce(invite_hours,?) invite_hours,rate,support,version from platform_policy",hours);
    }
    private static ApiException stale() {
        return new ApiException(HttpStatus.CONFLICT,"STALE","This action is unavailable or the record changed. Reload before retrying.");
    }
    @PutMapping("/settings") @Transactional
    public void settings(@CookieValue(name=IamService.COOKIE,required=false) String raw,@Valid @RequestBody Settings input) {
        UUID actor=security.require(raw,true);
        var before=policy();
        if(db.update("""
            update platform_policy set enabled=?,manual=?,verify_minutes=?,invite_hours=?,rate=?,support=?,version=version+1,
              updated_at=now() where id=1 and version=?
            """,input.enabled,input.manual,input.verify_minutes,input.invite_hours,input.rate,input.support,input.version)!=1) throw stale();
        events.record(actor,null,null,"POLICY_UPDATED",before.toString(),policy().toString(),null);
    }
    @PostMapping("/registrations/{id}/resend") @Transactional
    public void resend(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable UUID id) {
        UUID actor=security.require(raw,true);
        events.limit("admin-resend:"+actor,30);
        registration.queue(id,actor);
    }
    static String transition(String state,String action) {
        return switch(state+"/"+action) {
            case "PENDING_APPROVAL/APPROVE","DEACTIVATED/REACTIVATE","SUSPENDED/REACTIVATE" -> "ACTIVE";
            case "ACTIVE/SUSPEND" -> "SUSPENDED";
            case "ACTIVE/DEACTIVATE" -> "DEACTIVATED";
            default -> throw stale();
        };
    }

    @PostMapping("/businesses/{id}") @Transactional
    public void change(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable UUID id,@Valid @RequestBody Action input) {
        UUID actor=security.require(raw,true);
        var rows=db.queryForList("select lifecycle from workspace where id=? and lifecycle_version=? for update",String.class,id,input.version);
        if(rows.isEmpty()) throw stale();
        String old=rows.getFirst(),next=transition(old,input.action);
        if(old.equals("PENDING_APPROVAL") && !db.queryForObject("""
            select exists(select from workspace w join workspace_membership m on w.id=m.workspace_id and m.user_id=w.owner_id
              join app_user u on u.id=m.user_id where w.id=? and w.launched_at is not null and m.status='ACTIVE'
              and m.role='WORKSPACE_ADMIN' and u.email_verified_at is not null and u.suspended_at is null)
            """,Boolean.class,id)) throw stale();
        db.update("""
            update workspace set lifecycle=?,lifecycle_version=lifecycle_version+1,lifecycle_at=now(),
              activated_at=case when lifecycle='PENDING_APPROVAL' then now() else activated_at end where id=?
            """,next,id);
        if(!old.equals("PENDING_APPROVAL")) {
            db.update("""
                with stopped as (
                  update outbound_send set state='BLOCKED',failure_code='WORKSPACE_INACTIVE',
                    failure_reason='Review before sending a new message',review_required=true,version=version+1,updated_at=now()
                  where workspace_id=? and state in ('QUEUED','RETRY_SCHEDULED') returning id
                ) update conversation_message set delivery_state='BLOCKED' where outbound_send_id in (select id from stopped)
                """,id);
            if(!next.equals("ACTIVE")) db.update("update invitation set revoked_at=now() where workspace_id=? and accepted_at is null and revoked_at is null",id);
        }
        String notification=old.equals("PENDING_APPROVAL")?"APPROVED":next;
        events.record(actor,id,id,"BUSINESS_"+input.action,old,next,input.reason);
        db.update("insert into notification(kind,workspace_id) values(?,?)",notification,id);
    }

    @PostMapping("/users/{id}") @Transactional
    public void account(@CookieValue(name=IamService.COOKIE,required=false) String raw,@PathVariable UUID id,@Valid @RequestBody Action input) {
        UUID actor=security.require(raw,true);
        boolean suspend=input.action.equals("SUSPEND");
        if(id.equals(actor) || !(suspend || input.action.equals("REACTIVATE"))) throw stale();
        if(db.update("""
            update app_user set suspended_at=case when ? then now() else null end,account_version=account_version+1
            where id=? and account_version=? and (suspended_at is null)=?
            and not exists(select from platform_admin where user_id=?)
            """,suspend,id,input.version,suspend,id)!=1) throw stale();
        db.update("update user_session set revoked_at=now() where user_id=? and revoked_at is null",id);
        events.record(actor,null,id,"ACCOUNT_"+input.action,suspend?"ACTIVE":"SUSPENDED",suspend?"SUSPENDED":"ACTIVE",input.reason);
    }
}
