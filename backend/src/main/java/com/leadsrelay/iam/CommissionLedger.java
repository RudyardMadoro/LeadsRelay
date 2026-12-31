package com.leadsrelay.iam;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.leadsrelay.iam.LeadFields.*;

@Service
class CommissionLedger {
    record Action(List<UUID> ids,String action,String reason,String reference,LocalDate paidOn,BigDecimal amount,UUID requestId) {}
    private final JdbcTemplate db;
    private final IamService iam;
    CommissionLedger(JdbcTemplate db,IamService iam){this.db=db;this.iam=iam;}
    void history(UUID wid,UUID entry,UUID actor,String action,String reason) {
        db.update("insert into commission_history(workspace_id,entry_id,actor_id,action,reason) values(?,?,?,?,?)",wid,entry,actor,action,reason);
    }
    private void adjustment(UUID wid,UUID actor,UUID entry,BigDecimal amount,String why,UUID operation,boolean reversal){
        UUID id=UUID.randomUUID();
        int written=db.update("""
            insert into commission_entry(id,workspace_id,sale_id,plan_id,plan_version,rep_id,earned_at,period_start,currency,rate,allocation,
                amount,calculation,status,parent_id,reason,operation_id,approved_at)
            select ?,workspace_id,sale_id,plan_id,plan_version,rep_id,now(),period_start,currency,rate,allocation,?,?,
                ?,id,?,?,case when ? then now() end from commission_entry where workspace_id=? and id=?
            on conflict(workspace_id,operation_id,rep_id) do nothing
            """,id,amount,reversal?"Paid earning offset":"Manual adjustment",reversal?"APPROVED":"PENDING",why,operation,reversal,wid,entry);
        if(written==1)history(wid,id,actor,reversal?"COMPENSATED":"ADJUSTED",why);
        else if(!db.queryForObject("select exists(select 1 from commission_entry where workspace_id=? and operation_id=? and parent_id=? and amount=? and reason=?)",
            Boolean.class,wid,operation,entry,amount,why))throw conflict("This operation identifier was already used.");
    }
    @Transactional
    public void act(String token,UUID wid,Action input){
        String grant=switch(Objects.toString(input.action)){
            case "APPROVED" -> "COMMISSION_APPROVE";case "PAID" -> "COMMISSION_PAY";case "REJECTED" -> "COMMISSION_REJECT";
            case "ADJUST","REVERSED" -> "COMMISSION_ADJUST";default -> throw bad("Unknown commission action.");};
        var actor=iam.require(token,wid,grant);
        iam.feature(wid,"COMMISSION_REPORTING");
        boolean all=actor.permissions().contains("COMMISSION_ALL");
        if(!all&&!actor.permissions().contains("COMMISSION_TEAM"))throw ReportScope.denied();
        if(input.ids==null||input.ids.isEmpty()||input.ids.size()>100||input.ids.stream().anyMatch(Objects::isNull)||
            input.ids.size()>1&&!input.action.equals("APPROVED"))throw bad("Choose one commission or up to 100 for approval.");
        if(Set.of("ADJUST","REJECTED","REVERSED").contains(input.action)&&LeadService.blank(input.reason)==null)throw bad("Enter a reason.");
        if(input.action.equals("PAID")&&(LeadService.blank(input.reference)==null||input.paidOn==null))throw bad("Enter the payment reference and date.");
        for(UUID id:new TreeSet<>(input.ids)){
            var row=db.query("""
                select c.rep_id,c.status,c.currency,c.parent_id,c.reversed_at,c.amount,e.lead_id
                from commission_entry c join sale_event e on e.workspace_id=c.workspace_id and e.id=c.sale_id
                join workspace w on w.id=c.workspace_id
                where c.workspace_id=? and c.id=? and w.commissions_enabled and (? or exists(
                    select 1 from manager_team mt join team t on t.workspace_id=mt.workspace_id and t.id=mt.team_id
                    where mt.workspace_id=e.workspace_id and mt.team_id=e.team_id and mt.manager_membership_id=? and t.archived_at is null))
                for update of c
                """,(r,n)->new Object[]{r.getObject(1),r.getString(2),r.getString(3),r.getObject(4),r.getObject(5),r.getBigDecimal(6)},wid,id,all,actor.membershipId())
                .stream().findFirst().orElseThrow(ReportScope::denied);
            if(actor.membershipId().equals(row[0]))throw ReportScope.denied();
            String before=(String)row[1];
            if(row[4]!=null||!switch(input.action){
                case "APPROVED","REJECTED" -> before.equals("PENDING");
                case "PAID" -> before.equals("APPROVED");
                case "ADJUST" -> row[3]==null&&Set.of("APPROVED","PAID").contains(before);
                case "REVERSED" -> row[3]==null&&Set.of("PENDING","APPROVED","PAID").contains(before);
                default -> false;
            })throw conflict("This commission no longer permits that action.");
            UUID by=actor.user().id();
            switch(input.action){
                case "ADJUST" -> {
                    if(input.requestId==null||input.amount==null||input.amount.signum()==0)throw bad("Provide an adjustment and request identifier.");
                    adjustment(wid,by,id,CommissionPlan.money(input.amount,(String)row[2]),input.reason,input.requestId,false);
                    continue;
                }
                case "REVERSED" -> { reverse(wid,id,by,input.reason); continue; }
                case "APPROVED" -> db.update("update commission_entry set status='APPROVED',approved_by=?,approved_at=now(),version=version+1 where workspace_id=? and id=?",by,wid,id);
                case "PAID" -> db.update("update commission_entry set status='PAID',payment_ref=?,paid_on=?,version=version+1 where workspace_id=? and id=?",input.reference,input.paidOn,wid,id);
                case "REJECTED" -> db.update("update commission_entry set status='REJECTED',reason=?,version=version+1 where workspace_id=? and id=?",input.reason,wid,id);
            }
            history(wid,id,by,input.action,input.reason);
        }
    }
    private void reverse(UUID wid,UUID id,UUID actor,String reason){
        var rows=db.queryForList("""
            select id,status,amount from commission_entry where workspace_id=? and (id=? or parent_id=?)
            and reversed_at is null and status in ('PAID','PENDING','APPROVED') order by id for update
            """,wid,id,id);
        for(var row:rows){
            UUID key=(UUID)row.get("id");
            boolean paid=row.get("status").equals("PAID");
            db.update("""
                update commission_entry set reversed_at=now(),status=case when status='PAID' then status else 'REVERSED' end,
                version=version+1 where workspace_id=? and id=?
                """,wid,key);
            history(wid,key,actor,paid?"OFFSET":"REVERSED",reason);
            if(paid)adjustment(wid,actor,key,((BigDecimal)row.get("amount")).negate(),reason,UUID.randomUUID(),true);
        }
    }
    void reopen(UUID wid,UUID lead,UUID actor,String reason) {
        var ids=db.queryForList("""
            select c.id from commission_entry c join sale_event e on e.workspace_id=c.workspace_id and e.id=c.sale_id
            join commission_plan p on p.workspace_id=c.workspace_id and p.id=c.plan_id and p.version=c.plan_version
            where c.workspace_id=? and e.lead_id=? and c.parent_id is null and p.rules->>'reopening'='REVERSE'
            and c.reversed_at is null and c.status in ('PAID','PENDING','APPROVED') order by c.id for update of c
            """,UUID.class,wid,lead);
        for(UUID id:ids)reverse(wid,id,actor,reason);
    }
}
