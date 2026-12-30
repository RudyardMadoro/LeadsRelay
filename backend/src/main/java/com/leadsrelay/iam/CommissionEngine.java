package com.leadsrelay.iam;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.leadsrelay.iam.CommissionPlan.*;
import static com.leadsrelay.iam.LeadFields.*;

@Service
class CommissionEngine {
    private final JdbcTemplate db;
    private final ReportingSettings config;
    private final CommissionLedger ledger;
    CommissionEngine(JdbcTemplate db,ReportingSettings config,CommissionLedger ledger){
        this.db=db;this.config=config;this.ledger=ledger;
    }
    private record Sale(UUID workspace,UUID lead,UUID owner,UUID original,UUID service,UUID pipeline,
                        UUID team,LocalDate date,boolean enabled) {}
    private record Match(CommissionPlan plan,List<Share> shares,UUID anchor) {}
    private record Candidate(UUID id,Set<UUID> teams) {}
    private Map<UUID,Candidate> candidates(Sale sale,Set<UUID> members){
        var candidates=new HashMap<UUID,Candidate>();
        db.query("""
            select m.id,array(select tm.team_id from team_member tm join team t on t.id=tm.team_id and t.workspace_id=tm.workspace_id
                where tm.workspace_id=m.workspace_id and tm.membership_id=m.id and t.archived_at is null)
            from workspace_membership m where m.workspace_id=? and m.id=any(?) and sales_eligible(m.workspace_id,?,m.id)
            """,(org.springframework.jdbc.core.RowCallbackHandler)r->{
                UUID id=r.getObject(1,UUID.class);
                candidates.put(id,new Candidate(id,Set.of((UUID[])r.getArray(2).getArray())));
            },sale.workspace,members.toArray(UUID[]::new),sale.service);
        return candidates;
    }
    private boolean eligible(Map<UUID,Candidate> people,CommissionPlan plan,UUID id){
        var candidate=people.get(id);
        return candidate!=null&&(plan.reps().isEmpty()||plan.reps().contains(id))&&
            (plan.teams().isEmpty()||!Collections.disjoint(plan.teams(),candidate.teams()));
    }
    private boolean configRequiresCurrency(CommissionPlan plan,UUID service){
        return plan.model().equals("PERCENT")||plan.model().equals("SERVICE")&&plan.prices().stream().anyMatch(x->x.service().equals(service)&&x.percentage());
    }
    private Match resolve(Sale sale,Closing in){
        var members=new HashSet<>(Arrays.asList(sale.owner,sale.original,in.closer()));
        if(!in.shares().isEmpty()){
            split(in.shares(),BigDecimal.ZERO);
            in.shares().forEach(share->members.add(share.member()));
        }
        members.remove(null);
        var people=candidates(sale,members);
        List<Match> matches=new ArrayList<>();
        boolean incompatible=false;
        for(var p:config.plans(sale.workspace,sale.date)){
            if(!p.services().isEmpty()&&!p.services().contains(sale.service)||
               !p.pipelines().isEmpty()&&!p.pipelines().contains(sale.pipeline)||
               p.model().equals("SERVICE")&&p.prices().stream().noneMatch(x->x.service().equals(sale.service)))continue;
            if(p.attribution().equals("CLOSER")&&in.closer()==null)throw bad("A closing representative and reason are required for this plan.");
            if(p.attribution().equals("SHARED")){
                if(in.shares().isEmpty())throw bad("This plan requires beneficiary percentages and a reason.");
                if(in.shares().stream().allMatch(x->eligible(people,p,x.member()))){
                    UUID anchor=in.shares().stream().map(Share::member).min(UUID::compareTo).orElseThrow();
                    if(in.shares().stream().anyMatch(x->x.member().equals(sale.owner)))anchor=sale.owner;
                    matches.add(new Match(p,in.shares(),anchor));
                }
            }else{
                UUID member=switch(p.attribution()){
                    case "ORIGINAL" -> sale.original;case "CLOSER" -> in.closer();default -> sale.owner;};
                if(eligible(people,p,member))matches.add(new Match(p,List.of(new Share(member,BigDecimal.valueOf(100))),member));
            }
        }
        if(in.currency()!=null)incompatible=matches.removeIf(match->!match.plan.currency().equals(in.currency())&&configRequiresCurrency(match.plan,sale.service));
        if(incompatible&&matches.isEmpty())throw bad("Deal currency does not match the applicable percentage plan.");
        if(matches.size()>1)throw bad("Several plans apply. Resolve the overlapping eligibility before closing.");
        if(in.manual()&&(matches.isEmpty()||!in.shares().isEmpty()&&!matches.getFirst().plan.attribution().equals("SHARED")||
            in.closer()!=null&&!matches.getFirst().plan.attribution().equals("CLOSER")))throw bad("Manual attribution does not match eligible plan rules.");
        return matches.isEmpty()?null:matches.getFirst();
    }
    // Runs inside the existing lead lock, after the successful transition, before commit.
    void transition(UUID wid,UUID lead,IamService.Access actor,String outcome,String reason,Closing closing) {
        UUID by=actor==null?null:actor.user().id();
        if(outcome==null){ledger.reopen(wid,lead,by,reason);return;}
        Closing in=closing==null?Closing.empty():closing;
        if(in.deal()!=null){
            if(in.deal().signum()<0)throw bad("Deal value cannot be negative.");
            money(in.deal(),in.currency());
        }else if(in.currency()!=null)throw bad("Supply the deal value with its currency.");
        if(in.manual()&&!actor.permissions().contains("COMMISSION_ATTRIBUTE"))throw ReportScope.denied();
        if(in.manual()&&in.reason()==null)throw bad("Explain the attribution override.");
        Sale sale=db.queryForObject("""
            select a.membership_id,(select h.membership_id from lead_assignment h where h.workspace_id=l.workspace_id
                and h.lead_id=l.id and h.assignment_role='PRIMARY' order by h.started_at,h.id limit 1),
                l.service_id,l.pipeline_id,l.queue_team_id,(l.closed_at at time zone w.timezone)::date,w.commissions_enabled
            from lead l join workspace w on w.id=l.workspace_id
            left join lead_assignment a on a.workspace_id=l.workspace_id and a.lead_id=l.id and a.ended_at is null and a.assignment_role='PRIMARY'
            where l.workspace_id=? and l.id=? for update of w
            """,(r,n)->new Sale(wid,lead,r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
            r.getObject(4,UUID.class),r.getObject(5,UUID.class),r.getObject(6,LocalDate.class),r.getBoolean(7)),wid,lead);
        boolean won=outcome.equals("WON");
        boolean retained=won&&db.queryForObject("""
            select exists(select 1 from commission_entry c join sale_event e on e.workspace_id=c.workspace_id and e.id=c.sale_id
              where c.workspace_id=? and e.lead_id=? and c.parent_id is null and c.reversed_at is null and c.status<>'REVERSED')
            """,Boolean.class,wid,lead);
        Match match=won&&sale.enabled&&!retained?resolve(sale,in):null;
        if(match==null&&in.manual())throw bad("No new commission can be attributed to this sale.");
        String decision=!won?"LOST":retained?"PRIOR_EARNING":!sale.enabled?"DISABLED":match==null?"NO_ELIGIBLE_PLAN":match.plan.attribution();
        UUID event=UUID.randomUUID();
        db.update("""
            insert into sale_event(id,workspace_id,lead_id,lead_version,outcome,occurred_at,owner_id,original_id,actor_id,team_id,
              service_id,pipeline_id,collaborators,deal,currency,closer_id,reference,notes,override_reason,allocations,decision)
            select ?,workspace_id,id,version,outcome,closed_at,?,?,closed_by,queue_team_id,service_id,pipeline_id,
              array(select membership_id from lead_assignment where workspace_id=? and lead_id=? and ended_at is null
               and assignment_role='COLLABORATOR' order by membership_id),?,?,?,?,?,?,?::jsonb,?
            from lead where workspace_id=? and id=?
            """,event,sale.owner,sale.original,wid,lead,in.deal(),in.currency(),in.closer(),in.reference(),in.notes(),in.reason(),
            config.encode(match==null?List.of():match.shares),decision,wid,lead);
        if(match!=null)earn(sale,event,by,match,in);
    }
    private void earn(Sale sale,UUID event,UUID by,Match match,Closing in){
        var p=match.plan;
        LocalDate period=p.startOfPeriod(sale.date);
        int ordinal=1;
        if(p.model().equals("TIERED"))ordinal+=db.queryForObject("""
            select count(*) from commission_entry where workspace_id=? and plan_id=? and period_start=? and rep_id=?
              and parent_id is null and reversed_at is null and status<>'REJECTED'
            """,Integer.class,sale.workspace,p.id(),period,match.anchor);
        Price price=p.price(sale.service,ordinal);
        var total=p.total(price,in);
        var amounts=split(match.shares,total);
        for(Share share:match.shares){
            UUID id=UUID.randomUUID();
            String breakdown=p.model()+" · "+p.attribution()+" · "+(price.ordinal()>0?"position "+ordinal+" · ":"")+
                (price.percentage()?price.rate()+"% of final value":price.rate()+" fixed")+" · "+p.currency()+" "+total+" × "+share.percent()+"% = "+amounts.get(share.member());
            db.update("""
                insert into commission_entry(id,workspace_id,sale_id,plan_id,plan_version,rep_id,earned_at,period_start,
                currency,rate,allocation,amount,calculation,status,operation_id,approved_at)
                select ?,workspace_id,id,?,?,?,occurred_at,?,?,?,?,?,?,?,?,case when ? then null else now() end
                from sale_event where workspace_id=? and id=?
                """,id,p.id(),p.version(),share.member(),period,p.currency(),price.rate(),share.percent(),amounts.get(share.member()),
                breakdown,p.approval()?"PENDING":"APPROVED",event,p.approval(),sale.workspace,event);
            ledger.history(sale.workspace,id,by,p.approval()?"EARNED":"AUTO_APPROVED",in.reason());
        }
    }
}
