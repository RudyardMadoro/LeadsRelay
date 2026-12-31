package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class BillingAnalytics {
    private final BillingStore b;
    BillingAnalytics(BillingStore store) { b=store; }
    static final String CURRENT="""
        with accounts as (
        select s.*,v.code,case when s.status='ACTIVE' and not held and price>0 then
          price / case when cycle='ANNUAL' then 12::numeric else 1 end else 0 end mrr
        from subscription s join plan_version v on s.plan_id=v.id)
        """;
    Object report(LocalDate start,LocalDate end) {
        var now=b.now();
        validate(!start.isAfter(end) && !start.plusYears(5).isBefore(end) && !end.isAfter(now.toLocalDate()),"Choose up to five years through today.");
        var from=start.atStartOfDay().atOffset(ZoneOffset.UTC);
        var until=end.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        var data=new LinkedHashMap<String,Object>();
        data.put("summary",b.one(CURRENT+"""
            select count(*) businesses,count(*) filter(where mrr>0) paying,
            count(*) filter(where status='ACTIVE' and price=0 and not held) free,
            count(*) filter(where status='TRIALING') trials,
            count(*) filter(where status='TRIALING' and trial_end<=?) expiring,
            (select count(*) from invoice where status='OVERDUE' or (status='PARTIALLY_PAID' and due<now())) overdue,
            (select count(*) from webhook_item where billing_blocked_at is not null and not billing_expired) blocked
            from accounts
            """,now.plusDays(7)));
        data.put("revenue",b.rows(CURRENT+"""
            , currencies as (select currency from accounts union select currency from invoice)
            select c.currency,coalesce(round(sum(mrr),2),0) mrr,coalesce(round(sum(mrr)*12,2),0) arr,
            coalesce(round(avg(mrr) filter(where mrr>0),2),0) arpa,
            coalesce((select sum(balance) from invoice i where i.currency=c.currency and status in ('OPEN','OVERDUE','PARTIALLY_PAID')),0) outstanding,
            coalesce((select sum(amount) from billing_payment p where p.purpose='INVOICE' and p.currency=c.currency and p.status='APPROVED' and settled>=? and settled<?),0) collected,
            coalesce((select sum(a.amount) from billing_adjustment a join invoice i on i.id=a.invoice_id
              where i.currency=c.currency and a.kind in ('REFUND','REVERSAL') and a.occurred_at>=? and a.occurred_at<?),0) refunds
            from currencies c left join accounts using(currency) group by c.currency
            """,from,until,from,until));
        data.put("distribution",b.rows(CURRENT+"select code,currency,count(*) businesses,round(sum(mrr),2) mrr from accounts group by code,currency order by businesses desc"));
        data.put("near",b.rows("""
            select w.id,w.name,u.key metric,u.value used,v.value allowance from workspace w
            cross join lateral jsonb_each_text(billing_usage(w.id,?)) u
            join lateral jsonb_each_text(billing_terms(w.id,?)) v on u.key=v.key
            where v.value::bigint>0 and u.value::bigint*100>=v.value::bigint*80 order by name limit 100
            """,now,now));
        data.put("changes",b.one("""
            with initial as (select distinct on(workspace_id) workspace_id,contract from subscription_history
              where occurred_at<? order by workspace_id,occurred_at desc,id desc),
            paid as (select * from initial where contract->>'status'='ACTIVE' and (contract->>'price')::numeric>0 and not (contract->>'held')::boolean),
            changes as (select * from subscription_history where occurred_at>=? and occurred_at<?),
            trials as (select * from changes where action='TRIAL_STARTED')
            select count(*) filter(where action in ('ACTIVATED','TRIAL_CONVERTED') and (contract->>'price')::numeric>0) new_paid,
              count(*) filter(where action='UPGRADED') upgrades,count(*) filter(where action='DOWNGRADE_SCHEDULED') downgrades,
              count(*) filter(where action='CANCELLED') cancelled,
              (select round(100.0*count(*) filter(where exists(select from changes c where c.workspace_id=t.workspace_id
                and c.action='TRIAL_CONVERTED'))/nullif(count(*),0),2) from trials t) conversion_pct,
              (select round(100.0*count(*) filter(where exists(select from changes c where c.workspace_id=p.workspace_id
                and c.action in ('CANCELLED','SUSPENDED','FREE_ACTIVATED','MIGRATED')))/nullif(count(*),0),2) from paid p) churn_pct
            from changes
            """,from,from,until));
        data.put("trend",b.rows("""
            with months as (select d,least(d+interval '1 month',?::timestamptz) stop
              from generate_series(date_trunc('month',?::timestamptz,'UTC'),?::timestamptz,interval '1 month') d),
            snapshots as (
              select distinct on(d,workspace_id) d,workspace_id,contract,contract->>'currency' currency
              from months join subscription_history on occurred_at<stop order by d,workspace_id,occurred_at desc,id desc),
            stats as (select d,currency,count(*) businesses,round(sum(case when contract->>'status'='ACTIVE' and not (contract->>'held')::boolean
              then (contract->>'price')::numeric / case when contract->>'cycle'='ANNUAL' then 12 else 1 end else 0 end),2) mrr
              from snapshots group by d,currency),
            changes as (select date_trunc('month',occurred_at,'UTC') d,contract->>'currency' currency,
              count(*) filter(where action='TRIAL_CONVERTED') conversions,
              count(*) filter(where action in ('CANCELLED','SUSPENDED','MIGRATED') and (previous->>'price')::numeric>0) churn
              from subscription_history where occurred_at>=? and occurred_at<? group by 1,2),
            cash as (select date_trunc('month',settled,'UTC') d,currency,sum(amount) payments from (select * from billing_payment where purpose='INVOICE') p
              where status='APPROVED' and settled>=? and settled<? group by 1,2)
            select to_char(d at time zone 'UTC','YYYY-MM') as month,currency,businesses,mrr,coalesce(payments,0) payments,
            coalesce(conversions,0) conversions,coalesce(churn,0) churn
            from stats full join changes using(d,currency) full join cash using(d,currency) order by d,currency
            """,until,from,until.minusSeconds(1),from,until,from,until));
        return data;
    }
}
