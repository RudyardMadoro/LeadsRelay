package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/billing")
class PlatformBillingController {
    private final BillingStore b;
    private final PlatformSecurity security;
    private final PlanCatalog plans;
    private final SubscriptionService subscriptions;
    private final BillingQueries business;
    private final PaymentService payments;
    private final BillingAnalytics analytics;
    PlatformBillingController(BillingStore b,PlatformSecurity security,PlanCatalog plans,SubscriptionService subscriptions,
                              BillingQueries business,PaymentService payments,BillingAnalytics analytics) {
        this.b=b; this.security=security; this.plans=plans; this.subscriptions=subscriptions;
        this.business=business; this.payments=payments; this.analytics=analytics;
    }
    @GetMapping("/catalog")
    Object catalog(@CookieValue(name=IamService.COOKIE,required=false) String token) {
        security.require(token,false);
        return Map.of("settings",b.one("select * from billing_settings"),"features",b.rows("select * from feature_catalogue order by kind,key"),
            "plans",b.rows("select * from billing_plan order by code"),"versions",b.rows("""
                select v.*,(select count(*) from subscription where plan_id=v.id) subscribers
                from plan_version v order by code,version desc
                """));
    }
    private <T> T decode(String body,Class<T> type) {
        try { return b.json.readValue(body,type); }
        catch(com.fasterxml.jackson.core.JsonProcessingException e) { throw bad("Invalid billing configuration."); }
    }
    @PostMapping("/plans")
    void plan(@CookieValue(name=IamService.COOKIE,required=false) String token,@RequestBody String input) {
        plans.plan(security.require(token,true),decode(input,PlanCatalog.Plan.class));
    }
    @PutMapping("/settings")
    void configure(@CookieValue(name=IamService.COOKIE,required=false) String token,@RequestBody String input) {
        plans.configure(security.require(token,true),decode(input,PlanCatalog.Settings.class));
    }
    @GetMapping("/analytics")
    Object report(@CookieValue(name=IamService.COOKIE,required=false) String token,
                  @RequestParam(required=false) LocalDate start,@RequestParam(required=false) LocalDate end) {
        security.require(token,false);
        var today=b.now().toLocalDate();
        return analytics.report(start==null?today.minusMonths(11).withDayOfMonth(1):start,end==null?today:end);
    }
    @GetMapping("/{section:subscriptions|invoices|payments}")
    Object search(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable String section,
                  @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String status,
                  @RequestParam(defaultValue="") String currency,@RequestParam(defaultValue="0") int page,
                  @RequestParam(defaultValue="1900-01-01") LocalDate start,@RequestParam(defaultValue="9999-01-01") LocalDate end) {
        security.require(token,false);
        String query=switch(section) {
            case "subscriptions" -> """
                select w.name,w.lifecycle,s.*,v.code,v.version,u.email,coalesce(w.registered_at,w.created_at) stamp,
                  round(s.price/case when s.cycle='ANNUAL' then 12 else 1 end,2) monthly,
                  (select jsonb_object_agg(currency,balance) from invoice where workspace_id=w.id and status in ('OPEN','PARTIALLY_PAID','OVERDUE')) outstanding,
                  concat_ws(' ',w.name,u.email,v.code,w.id,s.plan_id) search
                  from subscription s join workspace w on w.id=s.workspace_id join plan_version v on v.id=s.plan_id
                  left join app_user u on u.id=w.owner_id
                """;
            case "invoices" -> "select i.*,w.name,i.issued stamp,concat_ws(' ',w.name,i.number,w.id) search from invoice i join workspace w on w.id=i.workspace_id";
            default -> "select t.*,submitted stamp,concat_ws(' ',name,reference,number,workspace_id) search from ("+PaymentService.PAYMENTS+") t";
        };
        return b.rows("select r.*,count(*) over() as matches from ("+query+"""
            ) r where search ilike ? and (?='' or status=?) and (?='' or currency=?)
            and (stamp at time zone 'UTC')::date between ? and ? order by stamp desc,workspace_id limit 25 offset ?
            ""","%"+q+"%",status,status,currency,currency,start,end,Math.max(0,page)*25L);
    }
    @GetMapping("/{wid}/details")
    Object details(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        security.require(token,false);
        return business.details(wid,true);
    }
    record Action(String action,String reason,int days,SubscriptionService.Selection selection) {}
    @PostMapping("/{wid}/subscription")
    Object manage(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody Action input) {
        var actor=security.require(token,true);
        if("PREVIEW".equals(input.action)) return subscriptions.preview(wid,input.selection,true);
        PlanCatalog.reason(input.reason);
        if(Set.of("CHANGE","SCHEDULE").contains(input.action))
            return subscriptions.change(wid,actor,input.selection,input.reason,true,input.action.equals("SCHEDULE"));
        subscriptions.action(wid,actor,input.action,input.reason,input.days,true);
        return b.contract(wid,false);
    }
    @PostMapping("/{wid}/overrides")
    void override(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody PlanCatalog.Grant input) {
        plans.override(security.require(token,true),wid,input);
    }
    @PostMapping("/{wid}/payments/{pid}")
    Object review(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                  @PathVariable UUID pid,@RequestBody Action input) {
        var actor=security.require(token,true);
        PlanCatalog.reason(input.reason);
        return payments.event(wid,actor,pid,"review",input.action,true,input.reason);
    }
    @PostMapping("/{wid}/adjustments")
    void adjust(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody PaymentService.Adjustment input) {
        payments.adjust(wid,security.require(token,true),input);
    }
    @GetMapping("/{wid}/payments/{pid}/evidence")
    org.springframework.http.ResponseEntity<byte[]> proof(@CookieValue(name=IamService.COOKIE,required=false) String token,
        @PathVariable UUID wid,@PathVariable UUID pid) { return business.proof(wid,pid,security.require(token,true)); }
    @GetMapping("/{wid}/invoices/{iid}/pdf")
    org.springframework.http.ResponseEntity<byte[]> pdf(@CookieValue(name=IamService.COOKIE,required=false) String token,
        @PathVariable UUID wid,@PathVariable UUID iid) throws java.io.IOException {
        security.require(token,false);
        return business.invoiceFile(wid,iid);
    }
}
