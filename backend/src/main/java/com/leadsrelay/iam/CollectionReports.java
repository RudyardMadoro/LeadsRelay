package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class CollectionReports {
    private final BillingStore b;
    private final PaymentPolicy cfg;
    CollectionReports(BillingStore b,PaymentPolicy cfg) { this.b=b; this.cfg=cfg; }

    private static final String PAYMENTS="""
        select p.id,p.workspace_id,w.name business,v.code plan,i.number invoice,p.reference,p.currency,p.provider,p.environment,
          coalesce(p.settled,p.submitted) stamp,p.amount,p.fee,p.refunded,p.status,p.purpose,a.kind,a.number attempt,
          a.state,a.failure,a.scheduled_at,a.next_retry,
          exists(select from billing_payment f where f.invoice_id=p.invoice_id and f.status='FAILED' and f.submitted<p.submitted) recovered
        from billing_payment p join payment_attempt a on a.payment_id=p.id join workspace w on w.id=p.workspace_id
        left join invoice i on i.id=p.invoice_id left join plan_version v on v.id=i.plan_id
        """;
    private static final String REFUNDS="""
        select r.id,r.payment_id,p.workspace_id,w.name business,v.code plan,i.number invoice,p.reference,p.currency,p.provider,p.environment,
          coalesce(r.completed,r.requested) stamp,r.amount,r.status,r.remote_id,r.reason,r.requested,r.completed,p.purpose
        from payment_refund r join billing_payment p on p.id=r.payment_id join workspace w on w.id=p.workspace_id
        left join invoice i on i.id=p.invoice_id left join plan_version v on v.id=i.plan_id
        """;

    private String source(String section) {
        return switch(section) {
            case "transactions","attempts" -> PAYMENTS;
            case "failed" -> PAYMENTS+" where p.status='FAILED'";
            case "refunds" -> REFUNDS;
            case "scheduled","overdue" -> """
                select s.workspace_id id,w.name business,v.code plan,i.number invoice,'' reference,s.currency,
                c.provider,c.environment,s.status,coalesce(i.due,s.period_end) stamp,coalesce(i.balance,s.next_price,s.price) amount,
                coalesce(s.next_cycle,s.cycle) cycle,s.grace_end,c.enabled automatic,
                (select max(a.next_retry) from payment_attempt a join billing_payment p on p.id=a.payment_id where p.invoice_id=i.id) next_retry
                from subscription s join workspace w on w.id=s.workspace_id join plan_version v on v.id=coalesce(s.next_plan,s.plan_id)
                left join payment_consent c on c.workspace_id=s.workspace_id
                left join invoice i on i.workspace_id=s.workspace_id and i.status in ('OVERDUE','PARTIALLY_PAID','OPEN')
                """+(section.equals("scheduled")?
                " where not s.held and not s.cancel_at_end and coalesce(s.next_price,s.price)>0 and s.status in ('ACTIVE','TRIALING')":
                " where i.id is not null and (s.grace_end is not null or i.status='OVERDUE')");
            case "webhooks","reconciliation" -> """
                select x.*,w.name business,v.code plan,i.number invoice,p.currency from (
                """+(section.equals("webhooks")?"""
                select id,reference,provider,environment,received stamp,status,event_type,attempts,processed,failure from payment_webhook
                """:"""
                select id,reference,provider,environment,observed stamp,case when resolved_at is null then finding else 'RESOLVED' end status,
                 finding,resolution,resolved_at,resolved_by from payment_comparison
                """)+"""
                ) x left join billing_payment p on p.reference=x.reference and p.environment=x.environment and p.provider=x.provider
                left join workspace w on w.id=p.workspace_id left join invoice i on i.id=p.invoice_id left join plan_version v on v.id=i.plan_id
                """;
            default -> throw bad("Unknown financial report.");
        };
    }
    private String filter(String section,Map<String,String> filters,List<Object> args) {
        StringBuilder query=new StringBuilder("select * from ("+source(section)+") src where true");
        for(String field:List.of("business","plan","status","provider","environment","currency","reference","invoice")) {
            String value=filters.getOrDefault(field,"").trim();
            if(value.isEmpty()) continue;
            boolean search=Set.of("business","reference","invoice").contains(field);
            query.append(" and ").append(field).append(search?" ilike ?":"=?");
            args.add(search?"%"+value+"%":value.toUpperCase(Locale.ROOT));
        }
        for(String field:List.of("start","end")) {
            if(filters.getOrDefault(field,"").isBlank()) continue;
            boolean start=field.equals("start");
            query.append(start?" and stamp>=?":" and stamp<?");
            try { args.add(LocalDate.parse(filters.get(field)).plusDays(start?0:1).atStartOfDay().atOffset(ZoneOffset.UTC)); }
            catch(DateTimeException e) { throw bad("Choose valid dates."); }
        }
        return query.toString();
    }
    List<JsonNode> rows(String section,Map<String,String> filters,int page,int limit) {
        var args=new ArrayList<>();
        String query=filter(section,filters,args);
        args.add(limit); args.add(Math.max(0,page)*(long)limit);
        return b.rows(query+" order by stamp desc,id limit ? offset ?",args.toArray());
    }
    Map<String,Object> summary(Map<String,String> input) {
        var filters=new HashMap<>(input);
        String currency=filters.getOrDefault("currency","ZAR").toUpperCase(Locale.ROOT);
        filters.put("currency",currency);
        filters.putIfAbsent("environment",cfg.mode);
        filters.putIfAbsent("provider",cfg.provider);
        var args=new ArrayList<>();
        String payments=filter("transactions",filters,args);
        var refundsFilter=new HashMap<>(filters);
        refundsFilter.remove("status");
        var refundArgs=new ArrayList<>();
        String refunds=filter("refunds",refundsFilter,refundArgs);
        var result=new LinkedHashMap<String,Object>();
        result.put("currency",currency);
        result.put("environment",filters.get("environment"));
        var all=new ArrayList<>(args);
        all.addAll(refundArgs);
        var today=b.now().toLocalDate();
        all.add(today.atStartOfDay().atOffset(ZoneOffset.UTC));
        all.add(today.withDayOfMonth(1).atStartOfDay().atOffset(ZoneOffset.UTC));
        result.put("cash",b.one("with p as ("+payments+"), r as ("+refunds+"""
            ), totals as (
              select count(*) filter(where status='APPROVED') successful,
              coalesce(sum(amount) filter(where status='APPROVED'),0) collected,
              coalesce(sum(amount) filter(where status='APPROVED' and stamp>=?),0) today,
              coalesce(sum(amount) filter(where status='APPROVED' and stamp>=?),0) this_month,
              count(*) filter(where status='FAILED') failed,
              round(100.0*count(*) filter(where status='APPROVED')/nullif(count(*) filter(where status in ('APPROVED','FAILED')),0),2) success_percent,
              count(*) filter(where status='APPROVED' and recovered) recovered,
              coalesce(sum(fee) filter(where status='APPROVED'),0) fees,
              (select coalesce(sum(amount),0) from r where status='SUCCESSFUL' and purpose='INVOICE') refunds
              from p where purpose='INVOICE')
            select *,collected-refunds-fees net from totals
            """,all.toArray()));
        result.put("portfolio",!cfg.mode.equalsIgnoreCase(filters.get("environment")) || !cfg.provider.equalsIgnoreCase(filters.get("provider"))
            ? Map.of() : b.one("""
            select (select coalesce(sum(balance),0) from invoice where currency=? and status in ('OPEN','OVERDUE','PARTIALLY_PAID')) outstanding,
            (select count(*) from subscription where currency=? and period_end between ? and ? and not cancel_at_end and coalesce(next_price,price)>0) upcoming_30_days,
            (select count(*) from subscription where currency=? and grace_end is not null) past_due,
            (select count(*) from payment_comparison where environment=? and provider=? and resolved_at is null and finding<>'MATCHED') discrepancies
            """,currency,currency,b.now(),b.now().plusDays(30),currency,filters.get("environment"),filters.get("provider")));
        String base="with p as ("+payments+") ";
        var charts=new LinkedHashMap<String,Object>();
        for(String group:List.of("daily","monthly","outcomes","failures","plans","recovery","refunds")) {
            boolean refund=group.equals("refunds");
            String label=switch(group) {
                case "daily" -> "to_char(stamp at time zone 'UTC','YYYY-MM-DD')";
                case "outcomes" -> "status";
                case "failures" -> "failure";
                case "plans" -> "plan";
                default -> "to_char(stamp at time zone 'UTC','YYYY-MM')";
            };
            String where=switch(group) {
                case "outcomes" -> "status in ('APPROVED','FAILED')";
                case "failures" -> "status='FAILED'";
                case "recovery" -> "status='APPROVED' and recovered";
                case "refunds" -> "status='SUCCESSFUL'";
                default -> "status='APPROVED'";
            };
            String measure=Set.of("outcomes","failures","recovery").contains(group)?"count(*)":"sum(amount)";
            charts.put(group,b.rows((refund?"with p as ("+refunds+") ":base)+"select "+label+" label,"+measure+
                " value from p where purpose='INVOICE' and "+where+" group by 1 order by 1 desc limit 31",(refund?refundArgs:args).toArray()));
        }
        result.put("charts",charts);
        return result;
    }
}
