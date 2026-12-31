package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IamService {
    public static final String COOKIE = "LR_SESSION";
    private static final Set<String> ROLES = Set.of("WORKSPACE_ADMIN","SALES_MANAGER","SALES_REPRESENTATIVE","REPORTING_VIEWER");
    private static final Set<String> DELEGATIONS = Set.of("REPORT_WORKSPACE","VIEW_FINANCIALS","EXPORT_FINANCIALS","VIEW_LEADERBOARD","COMMISSION_ALL","COMMISSION_CONFIGURE","COMMISSION_APPROVE","COMMISSION_REJECT","COMMISSION_PAY","COMMISSION_ADJUST","COMMISSION_ATTRIBUTE","COMMISSION_EXPORT","MANAGE_REPORTS","REPORT_TEAM","COMMISSION_OWN","REPORT_OWN","COMMISSION_TEAM",
        "MANAGE_USERS","MANAGE_TEAMS","MANAGE_INVITATIONS","VIEW_AUDIT","VIEW_SALES_DATA","MANAGE_SALES","VIEW_REPORTS","EXPORT_DATA",
        "VIEW_SETTINGS","MANAGE_CONFIGURATION","MANAGE_FIELDS","MANAGE_PIPELINES","MANAGE_ROUTING",
        "PREVIEW_ROUTING","MANAGE_AVAILABILITY","REROUTE_LEADS","VIEW_ROUTING_HISTORY");
    private final List<WorkspaceEntitlements> entitlements;
    private final JdbcTemplate db; private final PasswordEncoder passwords; private final ObjectMapper json;
    @Value("${app.test-invite-token:false}") private boolean testInviteToken;
    private final SecureRandom random = new SecureRandom(); private final String bootstrapSecret; private final long sessionHours; private final long inviteHours;
    IamService(JdbcTemplate db, PasswordEncoder passwords, ObjectMapper json, List<WorkspaceEntitlements> entitlements,
        @Value("${app.bootstrap-secret}") String bootstrapSecret, @Value("${app.session-hours}") long sessionHours,
        @Value("${app.invitation-hours}") long inviteHours) {
        this.entitlements=List.copyOf(entitlements);
        this.db=db; this.passwords=passwords; this.json=json; this.bootstrapSecret=bootstrapSecret; this.sessionHours=sessionHours; this.inviteHours=inviteHours;
    }

    record Identity(UUID id, String email, String name) {}
    record Access(Identity user, UUID membershipId, UUID workspaceId, String role, Set<String> permissions) {}
    record Token(String value, OffsetDateTime expiresAt) {}

    @Transactional
    public Map<String,Object> bootstrap(String supplied, String workspaceName, String slug, String email, String name, String password) {
        if (bootstrapSecret.isBlank() || !MessageDigest.isEqual(bootstrapSecret.getBytes(StandardCharsets.UTF_8), Objects.toString(supplied,"").getBytes(StandardCharsets.UTF_8)))
            throw new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");
        email=normalizeEmail(email); slug=slug.trim().toLowerCase(Locale.ROOT);
        UUID uid, wid=UUID.randomUUID(), mid=UUID.randomUUID();
        try {
            var existing=db.query("select id,password_hash from app_user where email=? for update",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2)},email);
            if(existing.isEmpty()) { uid=UUID.randomUUID(); db.update("insert into app_user(id,email,display_name,password_hash,email_verified_at) values(?,?,?,?,current_timestamp)",uid,email,name.trim(),passwords.encode(password)); }
            else { uid=(UUID)existing.getFirst()[0]; if(!passwords.matches(password,(String)existing.getFirst()[1])) throw conflict("Existing identity credentials do not match"); }
            db.update("insert into workspace(id,name,slug) values(?,?,?)",wid,workspaceName.trim(),slug);
            db.update("insert into workspace_membership(id,workspace_id,user_id,role) values(?,?,?,'WORKSPACE_ADMIN')",mid,wid,uid);
            db.update("update workspace set owner_id=? where id=?",uid,wid);
            audit(wid,uid,"WORKSPACE_CREATED","workspace",wid,Map.of("name",workspaceName,"firstAdmin",email),null);
        } catch (DataIntegrityViolationException e) { throw conflict("Workspace slug or user email already exists"); }
        return Map.of("workspaceId",wid,"userId",uid,"membershipId",mid);
    }

    public Token login(String email, String password) {
        var users=db.query("select id,email,display_name,password_hash from app_user where email=? and suspended_at is null",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4)},normalizeEmail(email));
        if(users.isEmpty() || !passwords.matches(password,(String)users.getFirst()[3])) throw unauthenticated();
        UUID uid=(UUID)users.getFirst()[0]; return session(uid);
    }

    Token session(UUID uid) {
        db.update("update app_user set last_login_at=now() where id=?",uid);
        String raw=randomToken(); OffsetDateTime expiry=OffsetDateTime.now().plusHours(sessionHours);
        db.update("insert into user_session(user_id,token_hash,expires_at) values(?,?,?)",uid,hash(raw),expiry);
        return new Token(raw,expiry);
    }

    boolean pending(String email,String password) {
        return db.query("""
            select password_hash from registration where email=? and password_hash is not null
              and workspace_id is null and expires_at>now() order by created_at desc limit 1
            """,(r,n)->passwords.matches(password,r.getString(1)),normalizeEmail(email)).stream().findFirst().orElse(false);
    }

    public void logout(String raw) { if(raw!=null) db.update("update user_session set revoked_at=current_timestamp where token_hash=? and revoked_at is null",hash(raw)); }

    public Identity identity(String raw) {
        if(raw==null) throw unauthenticated();
        var result=db.query("select u.id,u.email,u.display_name from user_session s join app_user u on u.id=s.user_id where u.suspended_at is null and s.token_hash=? and s.revoked_at is null and s.expires_at>current_timestamp",
            (rs,n)->new Identity(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)),hash(raw));
        if(result.isEmpty()) throw unauthenticated();
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            db.update("update user_session set last_seen_at=current_timestamp where token_hash=?",hash(raw));
        return result.getFirst();
    }

    public Map<String,Object> me(String raw) {
        Identity u=identity(raw);
        var memberships=db.query("select m.workspace_id,w.name,w.slug,m.role::text,m.status::text,m.delegated_permissions,(select count(*) from manager_team mt join team t on t.workspace_id=mt.workspace_id and t.id=mt.team_id and t.archived_at is null where mt.manager_membership_id=m.id),w.timezone,w.commissions_enabled,w.show_own_commission,w.lifecycle,w.owner_id=m.user_id,w.onboarding_step,w.date_format,w.time_format,w.launched_at is not null and (not exists(select from invitation i where i.workspace_id=w.id) or not exists(select from channel_health c where c.workspace_id=w.id and health='CONNECTED')) from workspace_membership m join workspace w on w.id=m.workspace_id where m.user_id=? order by w.name",
            (rs,n)->{var row=new LinkedHashMap<>(Map.<String,Object>of("workspaceId",rs.getObject(1,UUID.class),"workspaceName",rs.getString(2),"slug",rs.getString(3),"role",rs.getString(4),"status",rs.getString(5),"permissions",effective(rs.getString(4),array(rs.getArray(6))),"managedTeamCount",rs.getInt(7),"timezone",rs.getString(8),"commissionsEnabled",rs.getBoolean(9),"showOwnCommission",rs.getBoolean(10)));
                row.put("lifecycle",rs.getString(11));
                row.put("owner",rs.getBoolean(12));
                row.put("step",rs.getInt(13));
                row.put("dateFormat",rs.getString(14));
                row.put("timeFormat",rs.getString(15));
                row.put("gettingStarted",rs.getBoolean(16));
                if("ACTIVE".equals(rs.getString(5)) && ("ACTIVE".equals(rs.getString(11)) ||
                    ("ONBOARDING".equals(rs.getString(11)) && rs.getBoolean(12)))) {
                    for(var policy:entitlements) row.put("billing",policy.summary(rs.getObject(1,UUID.class)));
                }
                return row;
            },u.id());
        UUID active=db.queryForObject("select active_workspace_id from user_session where token_hash=?",UUID.class,hash(raw));
        var platform=db.queryForMap("""
            select exists(select from platform_admin where user_id=s.user_id) as entitled,
              coalesce(platform_mfa_at>now()-interval '30 minutes',false) as unlocked
            from user_session s where token_hash=?
            """,hash(raw));
        return Map.of("platform",platform,"user",Map.of("id",u.id(),"email",u.email(),"displayName",u.name()),"activeWorkspaceId",active==null?"":active,"memberships",memberships);
    }

    public void switchWorkspace(String raw, UUID wid) { Identity u=identity(raw); membershipAccess(u,wid,null); db.update("update user_session set active_workspace_id=? where token_hash=?",wid,hash(raw)); }

    Access billingAccess(String raw,UUID wid,boolean admin) {
        var a=membershipAccess(identity(raw),wid,null);
        if(admin && !"WORKSPACE_ADMIN".equals(a.role())) throw forbidden();
        if(!db.queryForObject("""
            select lifecycle='ACTIVE' or (lifecycle='ONBOARDING' and owner_id=?) from workspace where id=?
            """,Boolean.class,a.user.id(),wid)) throw forbidden();
        return a;
    }
    void feature(UUID wid,String...keys) {
        for(var policy:entitlements) policy.require(wid,keys);
    }
    boolean enabled(UUID wid,String key) {
        try { feature(wid,key); return true; }
        catch(ApiException e) { if(e.status()!=HttpStatus.PAYMENT_REQUIRED) throw e; return false; }
    }
    Access require(String raw, UUID wid, String permission) { return requireActive(identity(raw),wid,permission); }
    UUID requireAdmin(String raw, UUID wid) {
        var actor = requireSetup(raw, wid, null);
        if (!"WORKSPACE_ADMIN".equals(actor.role()))
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Workspace administrator access is required.");
        return actor.user().id();
    }
    Access requireMembership(UUID wid, UUID membershipId, String permission) {
        var rows=db.query("select m.user_id,u.email,u.display_name,m.role::text,m.delegated_permissions from workspace_membership m join app_user u on u.id=m.user_id where u.suspended_at is null and exists(select from workspace where id=m.workspace_id and lifecycle='ACTIVE') and m.workspace_id=? and m.id=? and m.status='ACTIVE'",
            (rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),array(rs.getArray(5))},wid,membershipId);
        if(rows.isEmpty()) throw hidden(); Object[] r=rows.getFirst(); Set<String> p=effective((String)r[3],(Set<String>)r[4]);
        if(permission!=null && !p.contains(permission)) throw forbidden();
        entitlements.forEach(policy->policy.check(wid,(UUID)r[0],permission));
        return new Access(new Identity((UUID)r[0],(String)r[1],(String)r[2]),membershipId,wid,(String)r[3],p);
    }
    private Access requireActive(Identity u, UUID wid, String permission) {
        Access a=membershipAccess(u,wid,permission);
        if(!db.queryForObject("select lifecycle='ACTIVE' from workspace where id=?",Boolean.class,wid))
            throw new ApiException(HttpStatus.LOCKED,"WORKSPACE_INACTIVE","This workspace is currently unavailable.");
        entitlements.forEach(policy->policy.check(wid,u.id(),permission));
        return a;
    }

    Access requireSetup(String raw,UUID wid,String permission) {
        Access a=membershipAccess(identity(raw),wid,permission);
        var states=db.queryForList("""
            select lifecycle from workspace where id=? and
              (lifecycle='ACTIVE' or (lifecycle='ONBOARDING' and owner_id=? and ?='WORKSPACE_ADMIN'))
            """,String.class,wid,a.user.id(),a.role);
        if(states.isEmpty()) throw forbidden();
        entitlements.forEach(policy->policy.check(wid,a.user.id(),permission));
        return a;
    }

    private Access membershipAccess(Identity u, UUID wid, String permission) {
        var rows=db.query("select id,role::text,delegated_permissions from workspace_membership where workspace_id=? and user_id=? and status='ACTIVE'",
            (rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2),array(rs.getArray(3))},wid,u.id());
        if(rows.isEmpty()) throw hidden(); Object[] r=rows.getFirst(); Set<String> p=effective((String)r[1],(Set<String>)r[2]);
        if(permission!=null && !p.contains(permission)) throw forbidden(); return new Access(u,(UUID)r[0],wid,(String)r[1],p);
    }

    @Transactional public Map<String,Object> createTeam(String raw,UUID wid,String name) {
        Access a=require(raw,wid,"MANAGE_TEAMS"); UUID id=UUID.randomUUID();
        try { db.update("insert into team(id,workspace_id,name) values(?,?,?)",id,wid,name.trim()); }
        catch(DataIntegrityViolationException e){throw conflict("An active team with that name already exists");}
        audit(wid,a.user.id(),"TEAM_CREATED","team",id,Map.of("name",name),null); return Map.of("id",id,"name",name);
    }
    @Transactional public void renameTeam(String raw,UUID wid,UUID id,String name) { Access a=require(raw,wid,"MANAGE_TEAMS"); int n=db.update("update team set name=?,updated_at=current_timestamp where workspace_id=? and id=? and archived_at is null",name.trim(),wid,id); if(n==0)throw hidden(); audit(wid,a.user.id(),"TEAM_RENAMED","team",id,Map.of("name",name),null); }
    @Transactional public void archiveTeam(String raw,UUID wid,UUID id,String reason) { Access a=require(raw,wid,"MANAGE_TEAMS");
        lockWorkspace(wid);
        if(Boolean.TRUE.equals(db.queryForObject("""
            select exists(select from workspace where id=? and ? in (intake_team_id,fallback_team_id))
                or exists(select from service_team where workspace_id=? and team_id=?)
                or exists(select from escalation_policy where workspace_id=? and team_id=? and enabled)
            """,Boolean.class,wid,id,wid,id,wid,id)))
            throw conflict("Remove this team from default queues, service eligibility and escalation policies before archiving.");
        int n=db.update("update team set archived_at=current_timestamp,updated_at=current_timestamp where workspace_id=? and id=? and archived_at is null",wid,id); if(n==0)throw hidden(); db.update("update lead set queue_team_id=null,unassigned_reason='Queue team was archived',updated_at=current_timestamp,version=version+1 where workspace_id=? and queue_team_id=? and unassigned_since is not null",wid,id); audit(wid,a.user.id(),"TEAM_ARCHIVED","team",id,Map.of("archived",true),reason); }
    public List<Map<String,Object>> teams(String raw,UUID wid) {
        Access actor=require(raw,wid,"MANAGE_TEAMS");
        boolean roster=actor.permissions.contains("MANAGE_USERS");
        return db.query("""
            select id,name,archived_at,
              array(select tm.membership_id from team_member tm where tm.workspace_id=t.workspace_id and tm.team_id=t.id),
              array(select mt.manager_membership_id from manager_team mt where mt.workspace_id=t.workspace_id and mt.team_id=t.id)
            from team t where workspace_id=? order by archived_at nulls first,name
            """,(rs,n)->{
                var m=new LinkedHashMap<String,Object>();
                m.put("id",rs.getObject(1,UUID.class));
                m.put("name",rs.getString(2));
                m.put("archivedAt",rs.getObject(3));
                if(roster) {
                    m.put("memberIds",rs.getArray(4).getArray());
                    m.put("managerIds",rs.getArray(5).getArray());
                }
                return m;
            },wid);
    }

    @Transactional public void removeTeamMember(String raw,UUID wid,UUID team,UUID member,boolean manager) {
        Access a=require(raw,wid,"MANAGE_TEAMS");
        lockWorkspace(wid);
        String sql=manager
            ? "delete from manager_team where workspace_id=? and team_id=? and manager_membership_id=?"
            : "delete from team_member where workspace_id=? and team_id=? and membership_id=?";
        if(db.update(sql,wid,team,member)!=1) throw hidden();
        audit(wid,a.user.id(),manager?"MANAGER_TEAM_REMOVED":"TEAM_MEMBER_REMOVED",
            manager?"manager_team":"team_member",team,Map.of("membershipId",member),null);
    }

    @Transactional public void assignTeam(String raw,UUID wid,UUID team,UUID membership,boolean manager) { Access a=require(raw,wid,"MANAGE_TEAMS"); if(db.queryForObject("select count(*) from team where workspace_id=? and id=? and archived_at is null",Integer.class,wid,team)!=1)throw hidden(); String table=manager?"manager_team":"team_member"; String role=db.query("select role::text from workspace_membership where workspace_id=? and id=? and status='ACTIVE'",(rs,n)->rs.getString(1),wid,membership).stream().findFirst().orElseThrow(this::hidden);if(manager&&!role.equals("SALES_MANAGER"))throw bad("Managed teams require an active sales manager"); try{db.update("insert into "+table+"(workspace_id,team_id,"+(manager?"manager_membership_id":"membership_id")+") values(?,?,?) on conflict do nothing",wid,team,membership);}catch(DataIntegrityViolationException e){throw hidden();} audit(wid,a.user.id(),manager?"MANAGER_TEAM_ASSIGNED":"TEAM_MEMBER_ASSIGNED",manager?"manager_team":"team_member",team,Map.of("membershipId",membership),null); }

    @Transactional public Map<String,Object> invite(String raw,UUID wid,String email,String role,Set<String> permissions,List<UUID> teams) {
        Access a=requireSetup(raw,wid,"MANAGE_INVITATIONS"); validateGrant(a,role,permissions); validateTeams(wid,teams);
        lockWorkspace(wid);
        requireSetup(raw,wid,"MANAGE_INVITATIONS");
        if(db.queryForObject("""
            select exists(select from invitation where workspace_id=? and email=? and revoked_at is null
              and accepted_at is null and expires_at>now())
            """,Boolean.class,wid,normalizeEmail(email))) throw conflict("An invitation is already pending. Resend it instead.");
        UUID id=UUID.randomUUID(); String token=randomToken();
        OffsetDateTime expiry=OffsetDateTime.now().plusHours(db.queryForObject("select coalesce(invite_hours,?) from platform_policy",Long.class,inviteHours));
        db.update("insert into invitation(id,workspace_id,email,role,delegated_permissions,token_hash,expires_at,created_by) values(?,?,?,?::workspace_role,?,?,?,?)",id,wid,normalizeEmail(email),role,permissions.toArray(String[]::new),hash(token),expiry,a.user.id());
        for(UUID t:teams)db.update("insert into invitation_team(workspace_id,invitation_id,team_id) values(?,?,?)",wid,id,t);
        audit(wid,a.user.id(),"INVITATION_ISSUED","invitation",id,Map.of("email",normalizeEmail(email),"role",role,"teamIds",teams),null);
        db.update("insert into notification(kind,invitation_id,workspace_id) values('INVITE',?,?)",id,wid);
        if(testInviteToken) return Map.of("id",id,"token",token,"expiresAt",expiry,"delivery","test");
        return Map.of("id",id,"expiresAt",expiry,"delivery","queued");
    }
    @Transactional public Map<String,Object> resend(String raw,UUID wid,UUID oldId) {
        Access a=requireSetup(raw,wid,"MANAGE_INVITATIONS"); lockWorkspace(wid); var old=db.query("select email,role::text,delegated_permissions,full_name from invitation where workspace_id=? and id=? and accepted_at is null and revoked_at is null for update",(rs,n)->new Object[]{rs.getString(1),rs.getString(2),array(rs.getArray(3)),rs.getString(4)},wid,oldId);if(old.isEmpty())throw hidden();
        List<UUID> teams=db.query("select team_id from invitation_team where invitation_id=?",(rs,n)->rs.getObject(1,UUID.class),oldId); Object[] o=old.getFirst(); db.update("update invitation set revoked_at=now() where id=?",oldId); Map<String,Object> fresh=invite(raw,wid,(String)o[0],(String)o[1],(Set<String>)o[2],teams); UUID nid=(UUID)fresh.get("id"); db.update("update invitation set full_name=? where id=?",o[3],nid); db.update("update invitation set revoked_at=current_timestamp,replaced_by=? where id=?",nid,oldId); audit(wid,a.user.id(),"INVITATION_RESENT","invitation",oldId,Map.of("replacementId",nid),null); return fresh;
    }
    @Transactional public void revokeInvite(String raw,UUID wid,UUID id,String reason){Access a=requireSetup(raw,wid,"MANAGE_INVITATIONS");if(db.update("update invitation set revoked_at=current_timestamp where workspace_id=? and id=? and accepted_at is null and revoked_at is null",wid,id)==0)throw hidden();audit(wid,a.user.id(),"INVITATION_REVOKED","invitation",id,Map.of(),reason);}

    @Transactional(isolation=Isolation.SERIALIZABLE) public Map<String,Object> accept(String raw,String token) {
        return acceptIdentity(identity(raw),token);
    }

    Map<String,Object> acceptIdentity(Identity u,String token) {
        var rows=db.query("select id,workspace_id,email,role::text,delegated_permissions from invitation where token_hash=? and accepted_at is null and revoked_at is null and expires_at>current_timestamp for update",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getString(4),array(rs.getArray(5))},hash(token)); if(rows.isEmpty())throw new ApiException(HttpStatus.GONE,"INVITATION_INVALID","Invitation is expired, revoked, used or invalid");
        Object[] i=rows.getFirst(); if(!u.email().equals(i[2]))throw forbidden(); UUID iid=(UUID)i[0],wid=(UUID)i[1]; UUID mid=UUID.randomUUID();
        if(!db.queryForObject("select lifecycle in ('ACTIVE','ONBOARDING') from workspace where id=? for share",Boolean.class,wid)) throw forbidden();
        db.update("update app_user set email_verified_at=coalesce(email_verified_at,now()) where id=?",u.id());
        feature(wid);
        db.update("update invitation set accepted_at=current_timestamp where id=?",iid);
        try{db.update("insert into workspace_membership(id,workspace_id,user_id,role,delegated_permissions) values(?,?,?,?::workspace_role,?)",mid,wid,u.id(),i[3],((Set<String>)i[4]).toArray(String[]::new));}catch(DataIntegrityViolationException e){throw conflict("A membership already exists");}
        if("SALES_MANAGER".equals(i[3])) db.update("insert into manager_team(workspace_id,team_id,manager_membership_id) select workspace_id,team_id,? from invitation_team where invitation_id=?",mid,iid);
        db.update("insert into team_member(workspace_id,team_id,membership_id) select workspace_id,team_id,? from invitation_team where invitation_id=?",mid,iid); audit(wid,u.id(),"MEMBERSHIP_ACTIVATED","membership",mid,Map.of("role",i[3],"invitationId",iid),null); return Map.of("workspaceId",wid,"membershipId",mid);
    }

    @Transactional(isolation=Isolation.SERIALIZABLE) public void membershipState(String raw,UUID wid,UUID mid,boolean suspend,String reason) { Access a=require(raw,wid,"MANAGE_USERS"); lockWorkspace(wid); var row=membership(wid,mid); if(suspend && row.role.equals("WORKSPACE_ADMIN"))ensureAnotherAdmin(wid,mid); String status=suspend?"SUSPENDED":"ACTIVE"; db.update("update workspace_membership set status=?::membership_status,suspended_at="+(suspend?"current_timestamp":"null")+",suspended_by=?,updated_at=current_timestamp where workspace_id=? and id=?",status,suspend?a.user.id():null,wid,mid); if(suspend){revokeSalesAssignments(wid,mid,a,"Membership suspended");flagTasksForReassignment(wid,mid);} audit(wid,a.user.id(),suspend?"MEMBERSHIP_SUSPENDED":"MEMBERSHIP_REACTIVATED","membership",mid,Map.of("status",status),reason); }
    @Transactional(isolation=Isolation.SERIALIZABLE) public void changeRole(String raw,UUID wid,UUID mid,String role,Set<String> permissions,String reason){Access a=require(raw,wid,"MANAGE_USERS");validateGrant(a,role,permissions);lockWorkspace(wid);var old=membership(wid,mid);if(old.role.equals("WORKSPACE_ADMIN")&&!role.equals("WORKSPACE_ADMIN"))ensureAnotherAdmin(wid,mid);db.update("update workspace_membership set role=?::workspace_role,delegated_permissions=?,updated_at=current_timestamp where workspace_id=? and id=?",role,permissions.toArray(String[]::new),wid,mid);if(!Set.of("SALES_MANAGER","SALES_REPRESENTATIVE").contains(role)){revokeSalesAssignments(wid,mid,a,"Role no longer permits sales assignment");flagTasksForReassignment(wid,mid);}audit(wid,a.user.id(),"MEMBERSHIP_ROLE_CHANGED","membership",mid,Map.of("from",old.role,"to",role,"permissions",permissions),reason);}
    record Membership(String role,String status){}
    private Membership membership(UUID w,UUID m){return db.query("select role::text,status::text from workspace_membership where workspace_id=? and id=?",(rs,n)->new Membership(rs.getString(1),rs.getString(2)),w,m).stream().findFirst().orElseThrow(this::hidden);}
    private void lockWorkspace(UUID w){db.queryForObject("select id from workspace where id=? for update",UUID.class,w);}
    private void ensureAnotherAdmin(UUID w,UUID m){Integer n=db.queryForObject("select count(*) from workspace_membership where workspace_id=? and id<>? and role='WORKSPACE_ADMIN' and status='ACTIVE'",Integer.class,w,m);if(n==null||n==0)throw conflict("A workspace must retain an active administrator");}

    private void revokeSalesAssignments(UUID wid,UUID membership,Access actor,String cause){
        var ended=db.query("update lead_assignment set ended_at=current_timestamp,ended_by=?,reason=? where workspace_id=? and membership_id=? and ended_at is null returning lead_id,assignment_role::text",(rs,n)->new Object[]{rs.getObject(1,UUID.class),rs.getString(2)},actor.user.id(),cause,wid,membership);
        for(Object[] assignment:ended){UUID lead=(UUID)assignment[0];String role=(String)assignment[1];if(role.equals("PRIMARY")){int changed=db.update("update lead set unassigned_since=current_timestamp,unassigned_reason=?,updated_at=current_timestamp,version=version+1 where workspace_id=? and id=? and not exists(select 1 from lead_assignment current_owner where current_owner.workspace_id=lead.workspace_id and current_owner.lead_id=lead.id and current_owner.assignment_role='PRIMARY' and current_owner.ended_at is null)",cause,wid,lead);if(changed>0){db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details) values(?,?,'OWNER_UNASSIGNED',?,?,jsonb_build_object('previousOwnerMembershipId',?,'reason',?))",wid,lead,actor.user.id(),actor.user.name(),membership,cause);audit(wid,actor.user.id(),"OWNER_UNASSIGNED","lead_assignment",lead,Map.of("previousOwnerMembershipId",membership),cause);}}else{db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details) values(?,?,'COLLABORATOR_REMOVED',?,?,jsonb_build_object('membershipId',?,'reason',?))",wid,lead,actor.user.id(),actor.user.name(),membership,cause);audit(wid,actor.user.id(),"COLLABORATOR_REMOVED","lead_assignment",lead,Map.of("membershipId",membership),cause);}}
    }

    private void flagTasksForReassignment(UUID wid,UUID membership){db.update("update follow_up_task set needs_reassignment=true,version=version+1,updated_at=current_timestamp where workspace_id=? and assignee_membership_id=? and status='OPEN'",wid,membership);db.update("update in_app_reminder r set invalidated_at=current_timestamp from follow_up_task t where r.task_id=t.id and t.workspace_id=? and t.assignee_membership_id=? and r.invalidated_at is null",wid,membership);}

    public List<Map<String,Object>> members(String raw,UUID wid){require(raw,wid,"MANAGE_USERS");return db.query("select m.id,u.id,u.email,u.display_name,m.role::text,m.status::text,m.delegated_permissions from workspace_membership m join app_user u on u.id=m.user_id where m.workspace_id=? order by u.display_name",(rs,n)->Map.<String,Object>of("membershipId",rs.getObject(1,UUID.class),"userId",rs.getObject(2,UUID.class),"email",rs.getString(3),"displayName",rs.getString(4),"role",rs.getString(5),"status",rs.getString(6),"permissions",effective(rs.getString(5),array(rs.getArray(7)))),wid);}
    public List<Map<String,Object>> audit(String raw,UUID wid,int limit,int offset){require(raw,wid,"VIEW_AUDIT");return db.query("select id,actor_user_id,occurred_at,action,entity_type,entity_id,changed_fields,reason from audit_event where workspace_id=? order by occurred_at desc,id desc limit ? offset ?",(rs,n)->{var m=new LinkedHashMap<String,Object>();m.put("id",rs.getObject(1));m.put("actorUserId",rs.getObject(2));m.put("occurredAt",rs.getObject(3));m.put("action",rs.getString(4));m.put("entityType",rs.getString(5));m.put("entityId",rs.getObject(6));m.put("changedFields",rs.getString(7));m.put("reason",rs.getString(8));return m;},wid,Math.min(Math.max(limit,1),100),Math.max(offset,0));}

    private void validateGrant(Access a,String role,Set<String> perms){if(!ROLES.contains(role)||!DELEGATIONS.containsAll(perms))throw bad("Unknown role or permission");if(!a.role.equals("WORKSPACE_ADMIN")){if(role.equals("WORKSPACE_ADMIN")||!a.permissions.containsAll(perms))throw forbidden();}}
    private void validateTeams(UUID wid,List<UUID> ids){for(UUID id:ids)if(db.queryForObject("select count(*) from team where workspace_id=? and id=? and archived_at is null",Integer.class,wid,id)!=1)throw hidden();}
    private Set<String> effective(String role, Set<String> delegated) {
        Set<String> p = new TreeSet<>(delegated);
        switch (role) {
            case "WORKSPACE_ADMIN" -> p.addAll(Set.of("REPORT_WORKSPACE","VIEW_FINANCIALS","EXPORT_FINANCIALS","EXPORT_DATA","VIEW_REPORTS","VIEW_LEADERBOARD","COMMISSION_ALL","COMMISSION_CONFIGURE","COMMISSION_APPROVE","COMMISSION_REJECT","COMMISSION_PAY","COMMISSION_ADJUST","COMMISSION_ATTRIBUTE","COMMISSION_EXPORT","MANAGE_REPORTS",
                "MANAGE_USERS","MANAGE_TEAMS","MANAGE_INVITATIONS","VIEW_AUDIT",
                "VIEW_SETTINGS","MANAGE_CONFIGURATION","MANAGE_FIELDS","MANAGE_PIPELINES","MANAGE_ROUTING",
                "PREVIEW_ROUTING","MANAGE_AVAILABILITY","REROUTE_LEADS","VIEW_ROUTING_HISTORY"));
            case "SALES_MANAGER" -> p.addAll(Set.of("REPORT_TEAM","VIEW_LEADERBOARD","COMMISSION_OWN","VIEW_SALES_DATA","MANAGE_SALES","VIEW_REPORTS","VIEW_SETTINGS",
                "MANAGE_AVAILABILITY","REROUTE_LEADS","VIEW_ROUTING_HISTORY"));
            case "SALES_REPRESENTATIVE" -> p.addAll(Set.of("REPORT_OWN","COMMISSION_OWN","VIEW_SALES_DATA","VIEW_ROUTING_HISTORY"));
            case "REPORTING_VIEWER" -> p.addAll(Set.of("VIEW_REPORTS","REPORT_WORKSPACE"));
        }
        if (!Collections.disjoint(p,Set.of("MANAGE_CONFIGURATION","MANAGE_FIELDS","MANAGE_PIPELINES",
                "MANAGE_ROUTING","PREVIEW_ROUTING","MANAGE_AVAILABILITY"))) p.add("VIEW_SETTINGS");
        return p;
    }
    private Set<String> array(java.sql.Array a)throws java.sql.SQLException{return a==null?Set.of():new TreeSet<>(Arrays.asList((String[])a.getArray()));}
    void audit(UUID w,UUID actor,String action,String type,UUID entity,Object fields,String reason){try{db.update("insert into audit_event(workspace_id,actor_user_id,action,entity_type,entity_id,changed_fields,reason) values(?,?,?,?,?,?::jsonb,?)",w,actor,action,type,entity,json.writeValueAsString(fields),reason);}catch(JsonProcessingException e){throw new IllegalStateException(e);}}
    private String normalizeEmail(String e){return Objects.toString(e,"").trim().toLowerCase(Locale.ROOT);}
    String randomToken(){byte[] b=new byte[32];random.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    String hash(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private ApiException unauthenticated(){return new ApiException(HttpStatus.UNAUTHORIZED,"UNAUTHENTICATED","Authentication required");}
    private ApiException forbidden(){return new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Insufficient permission");}
    private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
    private ApiException conflict(String m){return new ApiException(HttpStatus.CONFLICT,"CONFLICT",m);}
    private ApiException bad(String m){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",m);}
}
