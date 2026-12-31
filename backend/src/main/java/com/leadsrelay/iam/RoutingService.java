package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingCatalog.hidden;
import static com.leadsrelay.iam.RoutingPlanner.*;
import static com.leadsrelay.iam.RoutingRules.*;
import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** One entry point after identity resolution, deduplication and field mapping. No connector dependencies. */
@Service
class RoutingService {
    private final JdbcTemplate db;
    private final RoutingCatalog catalog;
    private final RoutingPlanner planner;
    private final IamService iam;
    private final LeadAccessPolicy access;
    private final LeadService leads;
    private final TransactionTemplate nested;

    RoutingService(JdbcTemplate db,RoutingCatalog catalog,RoutingPlanner planner,IamService iam,
                   LeadAccessPolicy access,@Lazy LeadService leads,PlatformTransactionManager manager) {
        this.db=db;
        this.catalog=catalog;
        this.planner=planner;
        this.iam=iam;
        this.access=access;
        this.leads=leads;
        this.nested=new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    private record Lead(UUID wid,UUID id,long version,UUID previous,UUID team,boolean closed) {}
    private record Retry(UUID wid,UUID id,long version,String correlation,int attempts) {}

    private Lead lock(UUID wid,UUID id) {
        // Read the assignment in a separate statement after waiting on the lead lock. A claimant may just have committed.
        var row=db.query("""
            select version,queue_team_id,closed_at is not null from lead where workspace_id=? and id=? for update
            """,(r,n)->new Lead(wid,id,r.getLong(1),null,r.getObject(2,UUID.class),r.getBoolean(3)),wid,id)
            .stream().findFirst().orElseThrow(RoutingCatalog::hidden);
        UUID owner=db.query("""
            select membership_id from lead_assignment where workspace_id=? and lead_id=?
            and assignment_role='PRIMARY' and ended_at is null
            """,(r,n)->r.getObject(1,UUID.class),wid,id).stream().findFirst().orElse(null);
        return new Lead(wid,id,row.version,owner,row.team,row.closed);
    }

    @Transactional
    public void intake(UUID wid,UUID id,String correlation) {
        Lead lead=lock(wid,id);
        if (db.queryForObject("select exists(select 1 from routing_decision where workspace_id=? and lead_id=?)",
                Boolean.class,wid,id)) return;
        String key=correlation==null || correlation.isBlank()?id.toString():correlation;
        automatic(lead,key,0);
    }

    private void automatic(Lead lead,String correlation,int attempt) {
        String trigger=attempt==0?"INTAKE":"RETRY";
        if(!iam.enabled(lead.wid,"AUTOMATIC_ROUTING")) {
            record(lead,trigger,correlation,null,lead.previous,lead.team,"DISABLED","Subscription restriction",
                "Automatic routing unavailable",null,null,false);
            return;
        }
        Settings settings=planner.settings(lead.wid);
        if (!settings.automatic() || lead.previous!=null || lead.closed) {
            String outcome=!settings.automatic()?"DISABLED":"PRESERVED";
            String reason=!settings.automatic()?"Automatic routing disabled":lead.closed?"Closed lead":"Existing owner preserved";
            record(lead,trigger,correlation,null,lead.previous,lead.team,outcome,reason,reason,null,null,settings.automatic());
            return;
        }
        try {
            // A savepoint keeps an inbound capture intact even if assignment or a notification write fails.
            nested.executeWithoutResult(status->apply(lead,settings,trigger,correlation,null,null));
        } catch (RuntimeException failure) {
            String reason="Routing processing failure";
            db.update("""
                update lead set unassigned_reason=?,unassigned_since=coalesce(unassigned_since,clock_timestamp())
                where workspace_id=? and id=?
                """,reason,lead.wid,lead.id);
            record(lead,trigger,correlation,null,null,lead.team,"FAILED",reason,
                reason+(attempt<3?". Awaiting retry.":". Manual review required."),null,null,true);
            if (attempt<3) db.update("""
                insert into routing_retry(workspace_id,lead_id,lead_version,correlation,attempts,due_at)
                values(?,?,?,?,?,clock_timestamp()+? * interval '1 second')
                """,lead.wid,lead.id,lead.version,correlation,attempt,30*(1<<attempt));
        }
    }

    @Transactional
    public boolean retryNext() {
        var rows=db.query("""
            select q.workspace_id,q.lead_id,q.lead_version,q.correlation,q.attempts
            from routing_retry q join lead l on l.workspace_id=q.workspace_id and l.id=q.lead_id
            where exists(select from workspace where id=q.workspace_id and lifecycle='ACTIVE') and q.due_at<=statement_timestamp() order by q.due_at limit 1 for update of l,q skip locked
            """,(r,n)->new Retry(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getLong(3),r.getString(4),r.getInt(5)));
        if (rows.isEmpty()) return false;
        Retry retry=rows.getFirst();
        Lead lead=lock(retry.wid,retry.id);
        db.update("delete from routing_retry where workspace_id=? and lead_id=?",lead.wid,lead.id);
        if (lead.version==retry.version && lead.previous==null && !lead.closed)
            automatic(lead,retry.correlation,retry.attempts+1);
        return true;
    }

    @Transactional(readOnly=true)
    public Preview preview(String token,UUID wid,Map<String,JsonNode> input,Rule draft) {
        iam.require(token,wid,"PREVIEW_ROUTING");
        var fields=catalog.catalog(wid);
        var sample=catalog.sample(wid,fields,input);
        var rules=catalog.previewRules(wid,draft,fields);
        return planner.decide(wid,planner.settings(wid),rules,sample,false).preview();
    }

    @Transactional
    public Preview reroute(String token,UUID wid,UUID id,Long version,String reason,boolean confirmed) {
        var actor=iam.require(token,wid,"REROUTE_LEADS");
        if (!actor.permissions().containsAll(Set.of("MANAGE_SALES","VIEW_SALES_DATA")) || !access.canAccessLead(actor,id))
            throw hidden();
        if (!confirmed || version==null || reason==null || reason.isBlank() || reason.length()>1000 || reason.indexOf(0)>=0)
            throw invalid("Confirm the reroute and give a reason of up to 1,000 characters.");
        Lead lead=lock(wid,id);
        if (!access.canAccessLead(actor,id)) throw hidden();
        if (lead.version!=version) throw new ApiException(CONFLICT,"STALE_VERSION","This lead changed. Reload and confirm again.");
        if (lead.closed) throw invalid("Reopen this lead before rerouting it.");
        Settings settings=planner.settings(wid);
        if (!settings.automatic()) throw invalid("Enable automatic routing before rerouting a lead.");
        Preview preview=apply(lead,settings,"REROUTE",UUID.randomUUID().toString(),actor,reason.strip());
        // A scoped manager may execute a handover without a grant to inspect the whole routing pool.
        return new Preview(List.of(),preview.matchedRule(),preview.strategy(),List.of(),preview.target(),
            preview.fallback(),preview.reason(),preview.explanation());
    }

    private Preview apply(Lead lead,Settings settings,String trigger,String correlation,IamService.Access actor,String why) {
        UUID wid=lead.wid;
        Plan plan=planner.decide(wid,settings,catalog.load(wid,true),catalog.values(wid,lead.id),true);
        UUID target=plan.owner();
        UUID team=plan.team();
        if (actor!=null && !"WORKSPACE_ADMIN".equals(actor.role())) team=managedTeam(actor,team,target);
        Preview p=plan.preview();
        boolean same=target!=null && target.equals(lead.previous);
        String outcome=same?"UNCHANGED":plan.outcome();
        String summary=same?"Existing owner "+p.target()+" retained. "+p.explanation():p.explanation();
        db.update("""
            update lead set queue_team_id=?,unassigned_reason=?,
                unassigned_since=case when ? then coalesce(unassigned_since,clock_timestamp()) end,
                updated_at=clock_timestamp(),version=version+1 where workspace_id=? and id=?
            """,team,target==null?p.reason():null,target==null,wid,lead.id);
        if (!Objects.equals(target,lead.previous))
            leads.applyRouting(wid,lead.id,target,lead.previous,why==null?summary:why,actor);
        record(lead,trigger,correlation,plan.rule(),target,team,outcome,p.reason(),summary,actor,why,true);
        if (!same) planner.advance(wid,plan);
        return p;
    }

    private UUID managedTeam(IamService.Access actor,UUID team,UUID owner) {
        if (team==null && owner==null) throw hidden();
        return db.query("""
            select mt.team_id from manager_team mt join team t on t.workspace_id=mt.workspace_id and t.id=mt.team_id
            where mt.workspace_id=? and mt.manager_membership_id=? and t.archived_at is null
              and (cast(? as uuid) is null or mt.team_id=?)
              and (cast(? as uuid) is null or exists(select 1 from team_member tm where tm.workspace_id=mt.workspace_id
                  and tm.team_id=mt.team_id and tm.membership_id=?))
            order by mt.team_id limit 1
            """,(r,n)->r.getObject(1,UUID.class),actor.workspaceId(),actor.membershipId(),team,team,owner,owner)
            .stream().findFirst().orElseThrow(RoutingCatalog::hidden);
    }

    private void record(Lead lead,String trigger,String correlation,Rule rule,UUID owner,UUID team,String outcome,
                        String reason,String summary,IamService.Access actor,String why,boolean timeline) {
        UUID user=actor==null?null:actor.user().id();
        db.update("""
            insert into routing_decision(workspace_id,lead_id,trigger_type,correlation,rule_id,rule_version,strategy,
                membership_id,queue_team_id,previous_owner_id,outcome,reason,summary,actor_id,reroute_reason)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,lead.wid,lead.id,trigger,correlation,rule==null?null:rule.id(),rule==null?null:rule.version(),
            rule==null?null:rule.strategy().name(),owner,team,lead.previous,outcome,reason,summary,user,why);
        if (timeline) db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details,occurred_at)
            values(?,?,'ROUTING_DECISION',?,?,?::jsonb,clock_timestamp())
            """,lead.wid,lead.id,user,actor==null?"Automatic routing":actor.user().name(),
            catalog.encode(Map.of("summary",summary,"reason",why==null?reason:why,"outcome",outcome,"trigger",trigger)));
    }

    List<Map<String,Object>> history(String token,UUID wid) {
        var actor=iam.require(token,wid,"VIEW_ROUTING_HISTORY");
        if (!actor.permissions().contains("VIEW_SALES_DATA")) throw hidden();
        return db.queryForList("""
            select l.id "leadId",l.title,r.summary,r.occurred_at "occurredAt",r.outcome,r.reason,r.reroute_reason "rerouteReason"
            from routing_decision r join lead l on r.workspace_id=l.workspace_id and r.lead_id=l.id
            where r.workspace_id=? and r.outcome<>'DISABLED' and
            """+access.leadPredicate(actor,"l")+" order by r.occurred_at desc limit 100",wid);
    }
}
