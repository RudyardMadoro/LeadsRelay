package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Computes one decision. Only live planning locks a pool, and only a committed assignment consumes a turn. */
@Component
class RoutingPlanner {
    private final JdbcTemplate db;
    RoutingPlanner(JdbcTemplate db) { this.db=db; }

    record Preview(List<Evaluation> evaluated,String matchedRule,Strategy strategy,List<String> eligible,
                   String target,boolean fallback,String reason,String explanation) {}
    record Plan(Rule rule,UUID owner,UUID team,String outcome,Preview preview) {}
    record Settings(boolean automatic,UUID intake,UUID fallback) {}
    private record Candidate(UUID id,String name,boolean suspended,boolean paused,boolean eligible) {}

    Settings settings(UUID wid) {
        return db.queryForObject("select automatic_routing,intake_team_id,fallback_team_id from workspace where id=?",
            (r,n)->new Settings(r.getBoolean(1),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),wid);
    }

    Plan decide(UUID wid,Settings settings,List<Rule> rules,Map<String,Value> values,boolean live) {
        Match match=first(rules,values::get);
        Rule rule=match.rule();
        if (rule==null) {
            boolean missing=match.evaluated().stream().flatMap(e->e.conditions().stream())
                .anyMatch(c->!c.matched() && !values.containsKey(c.field()));
            return queue(wid,match,settings.intake(),false,missing?"Missing routing information":"No matching rule",List.of());
        }
        if (rule.strategy()==Strategy.UNASSIGNED)
            return queue(wid,match,null,false,"Manual review required",List.of());
        if (rule.teamId()!=null && name(wid,rule.teamId())==null)
            return fallback(wid,match,settings,"Team unavailable");
        boolean rotate=rule.strategy()==Strategy.ROUND_ROBIN;
        UUID last=rotate?cursor(wid,rule.poolKey(),live):null;
        UUID service=values.containsKey("service")?UUID.fromString(values.get("service").items().getFirst()):null;
        List<Candidate> candidates=candidates(wid,rule,service,live);
        List<Candidate> eligible=candidates.stream().filter(c->c.eligible && !c.paused && !c.suspended).toList();
        List<String> names=eligible.stream().map(Candidate::name).toList();
        // A routing pause only affects new automatic assignments, never manual queue access.
        if (rule.strategy()==Strategy.TEAM_QUEUE && candidates.stream().anyMatch(Candidate::eligible))
            return queue(wid,match,rule.teamId(),false,"Team queue assignment",names);
        if (eligible.isEmpty()) {
            String reason="No eligible representative";
            if (rule.strategy()==Strategy.DIRECT && !candidates.isEmpty()) {
                Candidate target=candidates.getFirst();
                if (target.suspended) reason="Representative suspended";
                else if (target.paused) reason="Representative unavailable";
            }
            return fallback(wid,match,settings,reason);
        }
        // PostgreSQL orders UUIDs as unsigned bytes. Their canonical lower-case text has the same order.
        Candidate chosen=last==null?eligible.getFirst():eligible.stream()
            .filter(c->c.id.toString().compareTo(last.toString())>0).findFirst().orElse(eligible.getFirst());
        String strategy=rotate?"round-robin distribution":"direct assignment";
        String summary="Assigned to "+chosen.name+" through "+label(rule)+" using "+strategy+".";
        return new Plan(rule,chosen.id,rule.teamId(),"ASSIGNED",new Preview(match.evaluated(),rule.name(),rule.strategy(),
            names,chosen.name,false,"Matched rule",summary));
    }

    private List<Candidate> candidates(UUID wid,Rule rule,UUID service,boolean live) {
        String sql="""
            select m.id,u.display_name,m.status='SUSPENDED',
                   m.routing_paused and (m.unavailable_until is null or m.unavailable_until>statement_timestamp()),
                   u.suspended_at is null and m.status='ACTIVE' and m.role in ('SALES_REPRESENTATIVE','SALES_MANAGER')
                     and (cast(? as uuid) is null or sales_eligible(m.workspace_id,?,m.id))
            from workspace_membership m join app_user u on u.id=m.user_id
            where m.workspace_id=? and
            """;
        Object param;
        if (rule.teamId()!=null) {
            sql+="""
                exists(select 1 from team_member tm where tm.workspace_id=m.workspace_id
                  and tm.membership_id=m.id and tm.team_id=?)
                """;
            param=rule.teamId();
        } else {
            sql+="m.id=any(?)";
            param=rule.membershipId()==null?rule.pool().toArray(UUID[]::new):new UUID[]{rule.membershipId()};
        }
        return db.query(sql+" order by m.id"+(live?" for share of m":""),
            (r,n)->new Candidate(r.getObject(1,UUID.class),r.getString(2),r.getBoolean(3),r.getBoolean(4),r.getBoolean(5)),
            service,service,wid,param);
    }

    private Plan fallback(UUID wid,Match match,Settings settings,String reason) {
        UUID target=match.rule().fallbackTeamId();
        if (target==null || name(wid,target)==null) target=settings.fallback();
        return queue(wid,match,target,true,reason,List.of());
    }

    private Plan queue(UUID wid,Match match,UUID team,boolean fallback,String reason,List<String> eligible) {
        Rule rule=match.rule();
        String name=name(wid,team);
        if (name==null) { team=null; name="Workspace queue"; }
        String summary=(fallback?"Fallback to ":"Queued in ")+name+(rule==null?"":" through "+label(rule))+". "+reason+".";
        return new Plan(rule,null,team,fallback?"FALLBACK":"QUEUED",new Preview(match.evaluated(),
            rule==null?null:rule.name(),rule==null?Strategy.UNASSIGNED:rule.strategy(),eligible,name,fallback,reason,summary));
    }

    private String label(Rule rule) { return rule.name()+" rule v"+rule.version(); }
    private String name(UUID wid,UUID team) {
        if (team==null) return null;
        return db.query("select name from team where workspace_id=? and id=? and archived_at is null",
            (r,n)->r.getString(1),wid,team).stream().findFirst().orElse(null);
    }

    private UUID cursor(UUID wid,String pool,boolean live) {
        if (live) db.update("""
            insert into routing_rotation(workspace_id,pool_key) values(?,?) on conflict do nothing
            """,wid,pool);
        var rows=db.query("select last_member_id from routing_rotation where workspace_id=? and pool_key=?"
            +(live?" for update":""),(r,n)->r.getObject(1,UUID.class),wid,pool);
        return rows.isEmpty()?null:rows.getFirst();
    }

    void advance(UUID wid,Plan plan) {
        if (plan.owner()!=null && plan.rule().strategy()==Strategy.ROUND_ROBIN) {
            if (db.update("""
                update routing_rotation set last_member_id=?,turns=turns+1 where workspace_id=? and pool_key=?
                """,plan.owner(),wid,plan.rule().poolKey())!=1)
                throw new IllegalStateException("Missing rotation cursor");
        }
    }
}
