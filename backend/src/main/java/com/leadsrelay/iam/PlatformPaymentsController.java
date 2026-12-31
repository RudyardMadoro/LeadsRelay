package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.util.*;
import java.io.IOException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/billing/collections")
class PlatformPaymentsController {
    private final PlatformSecurity security;
    private final CollectionReports reports;
    private final PaymentRefunds refunds;
    private final PaymentJobs jobs;
    private final PaymentVerification verification;
    private final PaymentReview review;
    private final BillingStore b;
    private final PlatformEvents events;

    PlatformPaymentsController(PlatformSecurity security,CollectionReports reports,PaymentRefunds refunds,PaymentJobs jobs,
                               PaymentVerification verification,PaymentReview review,BillingStore b,PlatformEvents events) {
        this.security=security; this.reports=reports; this.refunds=refunds; this.jobs=jobs; this.verification=verification;
        this.review=review; this.b=b; this.events=events;
    }
    private UUID operator(String token) {
        UUID actor=security.require(token,true);
        events.limit("financial:"+actor,60);
        return actor;
    }
    @GetMapping("/summary")
    Object summary(@CookieValue(name=IamService.COOKIE,required=false) String token,@RequestParam Map<String,String> filters) {
        security.require(token,false);
        return reports.summary(filters);
    }
    @GetMapping("/{section}")
    Object list(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable String section,
                @RequestParam Map<String,String> filters,@RequestParam(defaultValue="0") int page) {
        security.require(token,false);
        return reports.rows(section,filters,page,25);
    }
    @GetMapping("/{section}/export")
    void export(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable String section,
                @RequestParam Map<String,String> filters,HttpServletResponse response) throws IOException {
        UUID actor=operator(token);
        var rows=reports.rows(section,filters,0,10001);
        validate(rows.size()<=10000,"Narrow the report to at most 10,000 rows.");
        events.record(actor,null,null,"PAYMENT_EXPORT",null,section,"Filtered rows "+rows.size());
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition","attachment; filename="+section+".csv");
        response.setHeader("Cache-Control","no-store");
        var out=response.getWriter();
        if(rows.isEmpty()) return;
        var keys=new ArrayList<String>();
        rows.getFirst().fieldNames().forEachRemaining(keys::add);
        out.println(String.join(",",keys));
        for(var row:rows) out.println(String.join(",",keys.stream().map(k->ReportService.csv(row.path(k).asText(""))).toList()));
    }
    @PostMapping("/transactions/{id}/refunds")
    Object refund(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id,
                  @RequestHeader("Idempotency-Key") UUID key,@RequestBody PaymentRefunds.Request request) {
        return refunds.initiate(operator(token),id,key,request);
    }
    @PostMapping("/transactions/{id}/reverify")
    Object reverify(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id) {
        var actor=operator(token);
        var wid=id(b.one("select workspace_id from billing_payment where id=? and environment is not null",id),"workspace_id");
        events.record(actor,wid,id,"PAYMENT_REVERIFY",null,null,"Operator check");
        return verification.verify(wid,id);
    }
    @PostMapping("/refunds/{id}/check")
    void check(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id) {
        events.record(operator(token),null,id,"REFUND_LOOKUP",null,null,"Operator check");
        refunds.check(id);
    }
    @PostMapping("/webhooks/{id}/replay")
    void replay(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id) {
        jobs.replay(operator(token),id);
    }
    @PostMapping("/reconciliation/run")
    void scan(@CookieValue(name=IamService.COOKIE,required=false) String token) {
        events.record(operator(token),null,null,"RECONCILIATION_RUN",null,null,"Operator scan");
        try { jobs.reconcile(); }
        catch(PaymentGateway.Failure ex) { events.failure("payment_reconcile"); throw conflict("Provider lookup unavailable. Retry after the scan lease expires."); }
    }
    record Resolution(String reason) {}
    @PostMapping("/reconciliation/{id}/resolve")
    void resolve(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id,@RequestBody Resolution input) {
        review.resolve(operator(token),id,input.reason);
    }
}
