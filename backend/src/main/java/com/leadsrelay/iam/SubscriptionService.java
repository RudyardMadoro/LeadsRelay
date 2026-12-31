package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SubscriptionService {
    private final BillingStore b;
    private final EntitlementService access;
    SubscriptionService(BillingStore store,EntitlementService access) { b=store; this.access=access; }

    void provision(UUID wid,UUID owner) {
        var cfg=b.settings();
        var plan=b.offer(cfg.path("trial").asText());
        int days=cfg.path("trialDays").asInt();
        boolean trial=days>0 && plan.at("/terms/trialDays").asInt()>0;
        if(!trial) plan=b.offer(cfg.path("free").asText());
        var now=b.now();
        var end=trial?now.plusDays(days):now.plusMonths(1);
        if(b.db.update("""
            insert into subscription(workspace_id,plan_id,status,cycle,currency,price,started,period_start,period_end,trial_start,trial_end)
            values(?,?,?,'MONTHLY',?,0,?,?,?,?,?) on conflict do nothing
            """,wid,id(plan,"id"),trial?"TRIALING":"ACTIVE",cfg.at("/currencies/0").asText(),now,now,end,
            trial?now:null,trial?end:null)==1)
            b.history(wid,owner,null,trial?"TRIAL_STARTED":"ACTIVATED","Verified registration");
    }

    static OffsetDateTime end(OffsetDateTime start,String cycle) {
        return "ANNUAL".equals(cycle)?start.plusYears(1):start.plusMonths(1);
    }
    static BigDecimal prorate(BigDecimal paid,OffsetDateTime start,OffsetDateTime end,OffsetDateTime now) {
        long duration=Duration.between(start,end).toMillis();
        if(duration<=0 || !now.isBefore(end)) return BigDecimal.ZERO;
        return paid.multiply(BigDecimal.valueOf(Math.min(duration,Duration.between(now,end).toMillis())))
            .divide(BigDecimal.valueOf(duration),2,RoundingMode.HALF_UP);
    }
    record Selection(UUID plan,String cycle,String currency,BigDecimal negotiated,Long revision) {}
    record Quote(UUID plan,String name,String cycle,String currency,BigDecimal price,BigDecimal discount,
                 BigDecimal tax,BigDecimal total,OffsetDateTime effective,OffsetDateTime end,boolean scheduled,
                 List<String> lost,Map<String,Long> excess) {}

    Quote preview(UUID wid,Selection input,boolean operator) {
        var s=b.contract(wid,false);
        validate(input!=null && input.plan!=null && List.of("ANNUAL","MONTHLY").contains(Objects.toString(input.cycle,"")),"Choose an interval and plan.");
        var plan=b.one("select * from current_offer where id=?",input.plan);
        var terms=plan.get("terms");
        validate(operator || terms.path("visible").asBoolean(),"Choose a public plan.");
        var cfg=b.settings();
        validate(input.currency!=null && java.util.stream.StreamSupport.stream(cfg.get("currencies").spliterator(),false)
            .anyMatch(c->c.asText().equals(input.currency)),"Unsupported currency.");
        var amount=terms.path("prices").path(input.currency).path(input.cycle);
        BigDecimal price=operator && input.negotiated!=null?input.negotiated:amount.decimalValue();
        validate((operator && input.negotiated!=null || amount.isNumber()) && price.signum()>=0 && price.scale()<=2 && price.precision()<=15,
            "Request a quote for this plan or select another interval.");
        var current=s.path("price").decimalValue();
        if(current.signum()>0 && !input.currency.equals(s.path("currency").asText())) throw conflict("Keep the existing contract currency.");
        if(!operator && input.plan.equals(id(s,"plan_id")) && input.cycle.equals(s.path("cycle").asText())
            && current.compareTo(price)==0 && "ACTIVE".equals(s.path("status").asText())) throw conflict("This contract is already active.");
        var before=access.effective(wid,null);
        var after=access.effective(wid,input.plan);
        var lost=new ArrayList<String>();
        var excess=new TreeMap<String,Long>();
        var usage=access.usage(wid);
        before.fields().forEachRemaining(f->{
            String key=f.getKey();
            long limit=after.path(key).asLong();
            if(usage.has(key)) {
                long extra=usage.get(key).asLong()-limit;
                if(limit>=0 && extra>0) excess.put(key,extra);
            } else if(f.getValue().asInt()==1 && limit==0) lost.add(key);
        });
        var now=b.now();
        var until=time(s,"period_end");
        boolean scheduled=current.signum()>0 && until.isAfter(now) &&
            (terms.path("rank").asInt()<s.at("/terms/rank").asInt() || price.signum()==0
            || ("ANNUAL".equals(s.path("cycle").asText()) && input.cycle.equals("MONTHLY")));
        var start=scheduled?until:now;
        var discount=scheduled?BigDecimal.ZERO:prorate(current,time(s,"period_start"),until,now).min(price);
        var tax=money(price.subtract(discount).multiply(cfg.path("tax").decimalValue()).movePointLeft(2));
        return new Quote(input.plan,terms.path("name").asText(),input.cycle,input.currency,price,discount,tax,
            price.subtract(discount).add(tax),start,end(start,input.cycle),scheduled,lost,excess);
    }

    @Transactional
    public Object change(UUID wid,UUID actor,Selection input,String reason,boolean operator,boolean schedule) {
        var s=b.contract(wid,true);
        if(input==null || input.revision==null || input.revision!=s.path("revision").asLong()) throw conflict("Refresh the subscription before continuing.");
        if(!Set.of("TRIALING","ACTIVE","EXPIRED","CANCELLED").contains(s.path("status").asText()))
            throw conflict("Settle the outstanding renewal first.");
        var q=preview(wid,input,operator);
        if(s.hasNonNull("next_plan") || s.path("cancel_at_end").asBoolean()) throw conflict("Reverse the scheduled change first.");
        var pending=open(wid);
        if(pending!=null) {
            if(id(pending,"plan_id").equals(q.plan)&&pending.path("cycle").asText().equals(q.cycle)
                && pending.path("currency").asText().equals(q.currency) && pending.path("subtotal").decimalValue().compareTo(q.price)==0) return pending;
            throw conflict("Resolve the open invoice before switching plans.");
        }
        if(q.scheduled || schedule) {
            validate(q.currency.equals(s.path("currency").asText()),"Scheduled migrations keep the same currency.");
            b.db.update("update subscription set next_plan=?,next_cycle=?,next_price=? where workspace_id=?",q.plan,q.cycle,q.price,wid);
            b.history(wid,actor,s,q.scheduled?"DOWNGRADE_SCHEDULED":"MIGRATION_SCHEDULED",reason);
        } else if(q.total.signum()>0) {
            var invoice=issue(wid,q,"CHANGE");
            b.db.update("""
                insert into platform_event(actor,workspace_id,target,action,previous_value,new_value,reason)
                values(?,?,?,'PLAN_CHANGE_INVOICED',?,?,?)
                """,actor,wid,id(invoice,"id"),s.path("plan_id").asText(),q.plan+" "+q.currency+" "+q.price,reason);
            return invoice;
        } else {
            activate(wid,actor,s,q.plan,q.price,q.cycle,q.currency,q.effective,
                operator?"COMPLIMENTARY":"PLAN_CHANGED",reason);
        }
        return b.contract(wid,false);
    }

    JsonNode open(UUID wid) {
        return b.rows("select * from invoice where workspace_id=? and status in ('OPEN','PARTIALLY_PAID','OVERDUE')",wid)
            .stream().findFirst().orElse(null);
    }
    JsonNode profile(UUID wid) {
        return b.one("""
            select coalesce(p.details,jsonb_build_object('legalName',w.name,'tradingName',w.name,
            'email',coalesce(u.email,''),'country',coalesce(w.profile->>'country',''),'currency',s.currency)) details
            from workspace w join subscription s on s.workspace_id=w.id left join app_user u on u.id=w.owner_id
            left join billing_profile p on p.workspace_id=w.id where w.id=?
            """,wid).get("details");
    }
    private JsonNode issue(UUID wid,Quote q,String kind) {
        var cfg=b.settings();
        var now=b.now();
        UUID invoice=b.db.queryForObject("""
            insert into invoice(workspace_id,number,kind,plan_id,cycle,currency,issued,due,period_start,period_end,
             profile,issuer,description,subtotal,discount,tax,total)
            values(?,?||'-'||nextval('invoice_number'),?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?) returning id
            """,UUID.class,wid,cfg.path("prefix").asText(),kind,q.plan,q.cycle,q.currency,now,q.effective,q.effective,q.end,
            profile(wid).toString(),cfg.path("issuer").asText(),q.name+" · "+q.cycle,q.price,q.discount,q.tax,q.total);
        b.notify(wid,"invoice:"+invoice,"A new "+q.currency+" "+q.total.toPlainString()+" invoice is available.");
        return open(wid);
    }

    private void activate(UUID wid,UUID actor,JsonNode s,UUID plan,BigDecimal price,String cycle,String currency,
                          OffsetDateTime start,String action,String reason) {
        b.db.update("""
            update subscription set plan_id=?,price=?,cycle=?,currency=?,period_start=?,period_end=?,status='ACTIVE',
             grace_end=null,cancel_at_end=false,next_plan=null,next_cycle=null,next_price=null where workspace_id=?
            """,plan,price,cycle,currency,start,end(start,cycle),wid);
        b.history(wid,actor,s,action,reason);
    }
    void settled(UUID wid,UUID actor,JsonNode invoice) {
        var s=b.contract(wid,true);
        boolean renewal="RENEWAL".equals(invoice.path("kind").asText());
        String action=renewal?"RENEWED":s.path("price").decimalValue().signum()>0?"UPGRADED":
            s.path("status").asText().equals("TRIALING")?"TRIAL_CONVERTED":"ACTIVATED";
        var start=renewal?time(invoice,"period_start"):b.now();
        if(!time(invoice,"period_end").isAfter(b.now())) start=b.now();
        activate(wid,actor,s,id(invoice,"plan_id"),invoice.get("subtotal").decimalValue(),invoice.get("cycle").asText(),
            invoice.get("currency").asText(),start,action,"Settled "+invoice.get("number").asText());
    }

    @Transactional
    public void action(UUID wid,UUID actor,String action,String reason,int days,boolean operator) {
        var s=b.contract(wid,true);
        var status=s.path("status").asText();
        if(!operator&&!Set.of("CANCEL","REACTIVATE","ABANDON").contains(action)) throw bad("Unsupported action.");
        switch(action) {
            case "CANCEL" -> {
                if(!Set.of("ACTIVE","TRIALING").contains(status)||s.path("cancel_at_end").asBoolean()||open(wid)!=null)
                    throw conflict("Resolve outstanding payments or scheduled cancellation first.");
                b.db.update("update subscription set cancel_at_end=true,next_plan=null,next_price=null,next_cycle=null where workspace_id=?",wid);
            }
            case "REACTIVATE" -> {
                if(!s.path("cancel_at_end").asBoolean()&&!s.hasNonNull("next_plan")) throw conflict("No scheduled change.");
                b.db.update("update subscription set cancel_at_end=false,next_plan=null,next_price=null,next_cycle=null where workspace_id=?",wid);
            }
            case "ABANDON" -> {
                if(s.hasNonNull("grace_end")) throw conflict("A renewal payment is required.");
                if(b.db.update("""
                    update invoice set status='VOID' where workspace_id=? and kind='CHANGE' and paid=0 and status='OPEN'
                    and not exists(select from billing_payment where invoice_id=invoice.id and status='PENDING')
                    """,wid)==0) throw conflict("Only unpaid changes without pending payments can be withdrawn.");
            }
            case "EXTEND" -> {
                if(!status.equals("TRIALING")||days<1||days>365) throw conflict("Extend a current trial by 1–365 days.");
                b.db.update("update subscription set trial_end=trial_end+?*interval '1 day',period_end=period_end+?*interval '1 day' where workspace_id=?",days,days,wid);
            }
            case "SUSPEND","RESTORE" -> {
                boolean held=action.equals("SUSPEND");
                if(held==s.path("held").asBoolean()) throw conflict("Billing hold already in requested state.");
                b.db.update("update subscription set held=? where workspace_id=?",held,wid);
            }
            default -> throw bad("Unknown subscription action.");
        }
        b.history(wid,actor,s,action,reason);
    }

    void advance(UUID wid) {
        var s=b.contract(wid,true);
        var cfg=b.settings();
        var now=b.now();
        var due=time(s,"period_end");
        String status=s.get("status").asText();
        if(Set.of("CANCELLED","EXPIRED","SUSPENDED").contains(status)) return;
        if(s.hasNonNull("grace_end")) {
            var end=time(s,"grace_end");
            if(!now.isBefore(end)) {
                transition(wid,s,"SUSPENDED","Grace period ended");
                return;
            }
            else if(status.equals("PAST_DUE")) transition(wid,s,"GRACE_PERIOD","Renewal overdue");
            if(now.plusDays(1).isAfter(end)) b.notify(wid,"grace:"+end,"Your payment grace period is ending.");
            return;
        }
        if(due.isAfter(now)) {
            boolean trial=status.equals("TRIALING");
            if(trial || s.path("price").decimalValue().signum()>0) {
                long days=Duration.between(now,due).toSeconds();
                for(var n:cfg.path("reminders")) if((days+86399)/86400==n.asInt())
                    b.notify(wid,"reminder:"+due+":"+n,(trial?"Trial ends":"Subscription period ends")+" on "+due.toLocalDate()+".");
            }
            return;
        }
        if(s.path("cancel_at_end").asBoolean() || status.equals("TRIALING")&&!s.hasNonNull("next_plan")) {
            boolean cancel=s.path("cancel_at_end").asBoolean();
            if(cancel) b.db.update("update subscription set cancelled_at=? where workspace_id=?",due,wid);
            transition(wid,s,cancel?"CANCELLED":"EXPIRED",cancel?"Cancellation effective":"Trial expired");
            if(cancel || cfg.path("fallback").asBoolean()) {
                var free=b.offer(cfg.path("free").asText());
                activate(wid,null,b.contract(wid,false),id(free,"id"),BigDecimal.ZERO,"MONTHLY",s.path("currency").asText(),now,
                    "FREE_ACTIVATED","End of previous contract");
            }
            return;
        }
        boolean migration=s.hasNonNull("next_plan");
        UUID plan=id(s,migration?"next_plan":"plan_id");
        if(migration && s.get("next_price").decimalValue().signum()>0 &&
            (s.get("price").decimalValue().signum()==0 || s.at("/terms/rank").asInt() <
                b.one("select terms->>'rank' as rank from plan_version where id=?",plan).path("rank").asInt())) {
            // A scheduled paid upgrade must never grant a free grace period on the new tier.
            var version=b.one("select * from plan_version where id=?",plan);
            var target=s.get("next_price").decimalValue();
            String interval=s.get("next_cycle").asText();
            var tax=money(target.multiply(cfg.path("tax").decimalValue()).movePointLeft(2));
            issue(wid,new Quote(plan,version.at("/terms/name").asText(),interval,s.path("currency").asText(),target,
                BigDecimal.ZERO,tax,target.add(tax),due,end(due,interval),false,List.of(),Map.of()),"CHANGE");
            b.db.update("update subscription set next_plan=null,next_cycle=null,next_price=null where workspace_id=?",wid);
            b.history(wid,null,s,"MIGRATION_AWAITING_PAYMENT","Scheduled upgrade awaiting payment");
            if(status.equals("TRIALING")) advance(wid);
            else if(s.get("price").decimalValue().signum()>0) {
                b.db.update("update subscription set grace_end=? where workspace_id=?",due.plusDays(cfg.path("graceDays").asInt()),wid);
                transition(wid,b.contract(wid,false),"PAST_DUE","Scheduled upgrade due");
            } else b.db.update("update subscription set period_start=?,period_end=? where workspace_id=?",now,end(now,s.path("cycle").asText()),wid);
            return;
        }
        var price=s.get(migration?"next_price":"price").decimalValue();
        String cycle=s.path(migration?"next_cycle":"cycle").asText();
        String currency=s.path("currency").asText();
        if(price.signum()==0) {
            if(migration) activate(wid,null,s,plan,price,cycle,currency,now,"MIGRATED","Scheduled change");
            else b.db.update("update subscription set period_start=?,period_end=? where workspace_id=?",now,end(now,cycle),wid);
            return;
        }
        var pending=open(wid);
        if(pending!=null) {
            if(!pending.get("kind").asText().equals("CHANGE")) return;
            if(pending.get("paid").decimalValue().signum()>0) {
                b.notify(wid,"review:"+pending.get("id"),"Partially paid change requires billing review.");
                b.db.update("update subscription set grace_end=? where workspace_id=?",due.plusDays(cfg.path("graceDays").asInt()),wid);
                transition(wid,s,"PAST_DUE","Review partially paid change");
                return;
            }
            b.db.update("update invoice set status='VOID' where id=?",id(pending,"id"));
            b.db.update("""
                update billing_payment set status='CANCELLED',reason='Change offer expired'
                where invoice_id=? and status='PENDING'
                """,id(pending,"id"));
            b.notify(wid,"offer:"+pending.get("id"),"The previous unpaid plan change expired at renewal.");
        }
        var tax=money(price.multiply(cfg.path("tax").decimalValue()).movePointLeft(2));
        var name=b.one("select terms->>'name' as name from plan_version where id=?",plan).get("name").asText();
        issue(wid,new Quote(plan,name,cycle,currency,price,BigDecimal.ZERO,tax,price.add(tax),due,end(due,cycle),false,List.of(),Map.of()),"RENEWAL");
        b.db.update("update invoice set status='OVERDUE' where workspace_id=? and status='OPEN'",wid);
        b.db.update("""
            update subscription set plan_id=?,price=?,cycle=?,next_plan=null,next_price=null,next_cycle=null,grace_end=?
            where workspace_id=?
            """,plan,price,cycle,due.plusDays(cfg.path("graceDays").asInt()),wid);
        transition(wid,s,"PAST_DUE","Renewal payment overdue");
        if(!now.isBefore(due.plusDays(cfg.path("graceDays").asInt()))) transition(wid,b.contract(wid,false),"SUSPENDED","Grace period ended");
    }
    private void transition(UUID wid,JsonNode before,String status,String reason) {
        b.db.update("update subscription set status=? where workspace_id=?",status,wid);
        b.history(wid,null,before,status,reason);
    }
}
