package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WorkspaceSettings {
    private static final Set<String> CHANNELS=Set.of("WHATSAPP","INSTAGRAM","FACEBOOK_MESSENGER","FACEBOOK_LEAD_ADS");
    private final IamService iam;
    private final JdbcTemplate db;
    private final ConfigHistory history;

    WorkspaceSettings(IamService iam, JdbcTemplate db, ConfigHistory history) {
        this.iam=iam;
        this.db=db;
        this.history=history;
    }

    record Policy(@NotNull UUID id, @NotNull @Pattern(regexp="UNASSIGNED|FIRST_RESPONSE") String kind,
                  @Min(1) @Max(525600) int minutes, @NotNull @Pattern(regexp="OWNER|MANAGERS|MEMBER") String recipient,
                  UUID teamId, UUID memberId, boolean enabled) {}
    record General(@NotBlank @Size(max=200) String name, @NotBlank String timezone, @NotBlank String currency,
                   @NotNull UUID defaultPipelineId, UUID intakeTeamId, UUID fallbackTeamId,
                   @NotNull Boolean automaticRouting, @NotNull Boolean manualClaiming,
                   @NotNull @Pattern(regexp="KEEP_CLOSED|REVIEW|REOPEN") String reopenPolicy,
                   @NotNull Set<@NotNull String> enabledChannels, @NotNull Long version,
                   @NotNull @Size(max=100) List<@NotNull @Valid Policy> reminders) {}
    record Availability(@NotNull UUID id, @NotNull Boolean paused, Instant until,
                        @Size(max=500) String reason, @NotNull Long version) {}

    private Map<String,Object> current(UUID wid) {
        var result=db.queryForMap("""
            select name,timezone,currency,default_pipeline_id "defaultPipelineId",intake_team_id "intakeTeamId",
                fallback_team_id "fallbackTeamId",automatic_routing "automaticRouting",manual_claiming "manualClaiming",
                reopen_policy "reopenPolicy",array_to_string(enabled_channels,',') "enabledChannels",settings_version version
            from workspace where id=?
            """,wid);
        String channels=result.get("enabledChannels").toString();
        result.put("enabledChannels",channels.isEmpty()?List.of():List.of(channels.split(",")));
        result.put("reminders",db.query("""
            select id,kind,minutes,recipient,team_id,member_id,enabled from escalation_policy
            where workspace_id=? order by minutes,id
            """,(r,n)->new Policy(r.getObject(1,UUID.class),r.getString(2),r.getInt(3),r.getString(4),
                r.getObject(5,UUID.class),r.getObject(6,UUID.class),r.getBoolean(7)),wid));
        return result;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> get(String token, UUID wid) {
        var a=iam.require(token,wid,"VIEW_SETTINGS");
        var result=current(wid);
        result.put("teams",db.queryForList("select id,name from team where workspace_id=? and archived_at is null order by lower(name)",wid));
        result.put("services",db.queryForList("select id,name from workspace_service where workspace_id=? and active order by lower(name)",wid));
        result.put("pipelines",db.queryForList("select id,name from sales_pipeline where workspace_id=? and not archived order by lower(name)",wid));
        result.put("timezones",new TreeSet<>(ZoneId.getAvailableZoneIds()));
        result.put("members",members(a));
        return result;
    }

    private List<Map<String,Object>> members(IamService.Access a) {
        boolean admin="WORKSPACE_ADMIN".equals(a.role());
        boolean listAll=admin || !Collections.disjoint(a.permissions(),Set.of("MANAGE_CONFIGURATION","MANAGE_ROUTING","PREVIEW_ROUTING"));
        boolean manage=a.permissions().contains("MANAGE_AVAILABILITY");
        return db.query("""
            select m.id,u.display_name,m.role::text,m.status::text,m.routing_paused,m.unavailable_until,
                m.routing_pause_reason,m.availability_version,? or exists(
                    select from manager_team mt join team_member tm using(workspace_id,team_id)
                    join team t on t.workspace_id=tm.workspace_id and t.id=tm.team_id
                    where t.archived_at is null and mt.workspace_id=m.workspace_id
                    and mt.manager_membership_id=? and tm.membership_id=m.id) as in_scope
            from workspace_membership m join app_user u on u.id=m.user_id
            where m.workspace_id=? and m.role in ('SALES_MANAGER','SALES_REPRESENTATIVE')
            order by lower(u.display_name),m.id
            """,(r,n)->{
                boolean allowed=manage && r.getBoolean(9);
                if(!allowed && !listAll) return null;
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("id",r.getObject(1));
                row.put("name",r.getString(2));
                row.put("role",r.getString(3));
                row.put("status",r.getString(4));
                row.put("paused",r.getBoolean(5));
                row.put("until",r.getObject(6,OffsetDateTime.class));
                row.put("reason",allowed?r.getString(7):null);
                row.put("version",r.getLong(8));
                row.put("canManage",allowed);
                return row;
            },admin,a.membershipId(),a.workspaceId()).stream().filter(Objects::nonNull).toList();
    }

    @Transactional
    public Map<String,Object> availability(String token, UUID wid, Availability input) {
        var a=iam.require(token,wid,"MANAGE_AVAILABILITY");
        lock(wid);
        var prior=members(a).stream().filter(m->m.get("id").equals(input.id()) && Boolean.TRUE.equals(m.get("canManage")))
            .findFirst().orElseThrow(WorkspaceSettings::hidden);
        if(input.paused() && input.until()!=null && !input.until().isAfter(Instant.now()))
            throw bad("Select a future time or leave the end of the pause open.");
        var until=input.paused() && input.until()!=null?input.until().atOffset(ZoneOffset.UTC):null;
        check(db.update("""
            update workspace_membership set routing_paused=?,unavailable_until=?,routing_pause_reason=?,
                availability_version=availability_version+1 where workspace_id=? and id=? and availability_version=?
            """,input.paused(),until,input.paused()?LeadService.blank(input.reason()):null,wid,input.id(),input.version()));
        // Absence reasons are visible only to the manager and are never copied into the audit log.
        prior.remove("reason");
        var after=new LinkedHashMap<>(prior);
        after.put("paused",input.paused());
        after.put("until",until);
        after.put("version",input.version()+1);
        history.record(wid,a.user().id(),"availability",input.id(),input.version()+1,prior,after);
        return get(token,wid);
    }

    @Transactional
    public Map<String,Object> save(String token, UUID wid, General input) {
        var a=iam.require(token,wid,"MANAGE_CONFIGURATION");
        lock(wid);
        var before=current(wid);
        if(input.automaticRouting()&&!Boolean.TRUE.equals(before.get("automaticRouting"))) iam.feature(wid,"AUTOMATIC_ROUTING");
        if(!ZoneId.getAvailableZoneIds().contains(input.timezone())) throw bad("Choose a valid business timezone.");
        String currency=input.currency().trim().toUpperCase(Locale.ROOT);
        try { Currency.getInstance(currency); }
        catch(IllegalArgumentException ex) { throw bad("Choose a valid three-letter currency code."); }
        if(!CHANNELS.containsAll(input.enabledChannels())) throw bad("Unknown communication channel.");
        requirePipeline(wid,input.defaultPipelineId());
        Set<UUID> teams=new HashSet<>();
        teams.add(input.intakeTeamId());
        teams.add(input.fallbackTeamId());
        Set<UUID> policies=new HashSet<>(), recipients=new HashSet<>();
        for(var p:input.reminders()) {
            if(!policies.add(p.id())) throw bad("Repeated reminder policy.");
            if("OWNER".equals(p.recipient()) && "UNASSIGNED".equals(p.kind()))
                throw bad("An unassigned lead has no owner. Select a manager or representative.");
            if("MEMBER".equals(p.recipient()) != (p.memberId()!=null)) throw bad("Choose the recipient.");
            teams.add(p.teamId());
            recipients.add(p.memberId());
        }
        teams.remove(null);
        recipients.remove(null);
        validateRoster(wid,teams,recipients);
        check(db.update("""
            update workspace set name=?,timezone=?,currency=?,default_pipeline_id=?,intake_team_id=?,fallback_team_id=?,
                automatic_routing=?,manual_claiming=?,reopen_policy=?,enabled_channels=?,settings_version=settings_version+1
            where id=? and settings_version=?
            """,input.name().trim(),input.timezone(),currency,input.defaultPipelineId(),input.intakeTeamId(),input.fallbackTeamId(),
            input.automaticRouting(),input.manualClaiming(),input.reopenPolicy(),input.enabledChannels().toArray(String[]::new),wid,input.version()));
        // A policy keeps its generation when an unrelated setting changes.
        db.update("delete from escalation_policy where workspace_id=? and not (id=any(?))",wid,policies.toArray(UUID[]::new));
        for(var p:input.reminders()) db.update("""
            insert into escalation_policy as old(workspace_id,id,kind,minutes,recipient,team_id,member_id,enabled,revision)
            values(?,?,?,?,?,?,?,?,?) on conflict(workspace_id,id) do update set
                kind=excluded.kind,minutes=excluded.minutes,recipient=excluded.recipient,team_id=excluded.team_id,
                member_id=excluded.member_id,enabled=excluded.enabled,revision=excluded.revision
            where (old.kind,old.minutes,old.recipient,old.team_id,old.member_id,old.enabled) is distinct from
                  (excluded.kind,excluded.minutes,excluded.recipient,excluded.team_id,excluded.member_id,excluded.enabled)
            """,wid,p.id(),p.kind(),p.minutes(),p.recipient(),p.teamId(),p.memberId(),p.enabled(),input.version()+1);
        db.update("""
            update in_app_reminder r set invalidated_at=current_timestamp where workspace_id=? and invalidated_at is null
            and trigger in ('UNASSIGNED','FIRST_RESPONSE') and not exists (select from escalation_policy p
                where p.workspace_id=r.workspace_id and p.id::text=split_part(r.alert_key,':',1)
                and p.enabled and p.revision=r.schedule_version)
            """,wid);
        history.record(wid,a.user().id(),"workspace",wid,input.version()+1,before,current(wid));
        return get(token,wid);
    }

    void lock(UUID wid) {
        db.queryForObject("select id from workspace where id=? for update",UUID.class,wid);
    }

    void validateRoster(UUID wid, Set<UUID> teams, Set<UUID> members) {
        if(!teams.isEmpty() && teams.size()!=db.queryForObject("""
                select count(*) from team where workspace_id=? and id=any(?) and archived_at is null
                """,Integer.class,wid,teams.toArray(UUID[]::new))) throw bad("Choose active teams in this workspace.");
        if(!members.isEmpty() && members.size()!=db.queryForObject("""
                select count(*) from workspace_membership where workspace_id=? and id=any(?) and status='ACTIVE'
                and role in ('SALES_REPRESENTATIVE','SALES_MANAGER')
                """,Integer.class,wid,members.toArray(UUID[]::new))) throw bad("Choose active sales members in this workspace.");
    }

    void requirePipeline(UUID wid, UUID id) {
        if(id!=null && !db.queryForObject("""
            select exists(select from sales_pipeline where workspace_id=? and id=? and not archived)
            """,Boolean.class,wid,id)) throw bad("Choose an active pipeline in this workspace.");
    }
    static void check(int count) {
        if(count!=1) throw new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","This setting changed. Refresh before saving.");
    }
    static ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
    static ApiException bad(String reason){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",reason);}
}
