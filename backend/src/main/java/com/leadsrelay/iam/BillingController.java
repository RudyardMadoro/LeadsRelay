package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/workspaces/{wid}/billing")
class BillingController {
    private final BillingStore b;
    private final IamService iam;
    private final EntitlementService access;
    private final SubscriptionService subscriptions;
    private final PaymentService payments;
    private final PlatformEvents audit;
    private final BillingJob jobs;
    private final BillingQueries queries;
    BillingController(BillingStore b,IamService iam,EntitlementService access,SubscriptionService subscriptions,
                      PaymentService payments,PlatformEvents audit,BillingJob jobs,BillingQueries queries) {
        this.queries=queries;
        this.b=b; this.iam=iam; this.access=access; this.subscriptions=subscriptions;
        this.payments=payments; this.audit=audit; this.jobs=jobs;
    }
    private UUID admin(String token,UUID wid) { return iam.billingAccess(token,wid,true).user().id(); }

    @GetMapping("/entitlements")
    Object entitlements(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        iam.billingAccess(token,wid,false);
        return access.summary(wid);
    }

    @GetMapping({"","/{section:plans|subscription|usage|profile|payments|invoices}"})
    Object overview(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                    @PathVariable(required=false) String section) {
        admin(token,wid);
        var result=queries.details(wid,false);
        return section==null?result:result.get(section);
    }

    @PutMapping("/profile") @Transactional
    void profile(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody JsonNode data) {
        var uid=admin(token,wid);
        validate(data.isObject() && !data.path("legalName").asText("").isBlank() &&
            data.path("email").asText().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") &&
            data.path("currency").asText().matches("[A-Z]{3}"),"Check legal name, email and currency.");
        validate(java.util.stream.StreamSupport.stream(b.settings().get("currencies").spliterator(),false)
            .anyMatch(c->c.equals(data.path("currency"))),"Select a supported billing currency.");
        data.fields().forEachRemaining(f->validate(Set.of("legalName","tradingName","email","address","country","taxId","registration","currency")
            .contains(f.getKey()) && f.getValue().isTextual() && f.getValue().asText().length()<=500,"Invalid billing field."));
        b.db.update("insert into billing_profile values(?,?::jsonb) on conflict(workspace_id) do update set details=excluded.details",wid,data.toString());
        audit.record(uid,wid,wid,"BILLING_PROFILE_UPDATED",null,null,"Administrator update");
    }
    @PostMapping("/changes/preview")
    Object quote(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody SubscriptionService.Selection input) {
        admin(token,wid); return subscriptions.preview(wid,input,false);
    }
    @PostMapping("/changes")
    Object change(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody SubscriptionService.Selection input,
                  @RequestParam(defaultValue="false") boolean atTrialEnd) {
        return subscriptions.change(wid,admin(token,wid),input,"Administrator selection",false,atTrialEnd);
    }
    @PostMapping("/subscription/{action}")
    void action(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable String action) {
        subscriptions.action(wid,admin(token,wid),action,"Administrator request",0,false);
    }
    @PostMapping("/blocked/{id}") @Transactional
    void replay(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID id) {
        var actor=admin(token,wid);
        if(!jobs.replay(wid,id)) throw conflict("Restore the required feature and quota before replay.");
        audit.record(actor,wid,id,"BILLING_REPLAY","QUARANTINED","PENDING","Administrator request");
    }
    @GetMapping("/invoices/{iid}")
    Object invoice(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID iid) {
        admin(token,wid); return payments.invoice(wid,iid);
    }
    @GetMapping("/invoices/{iid}/pdf")
    ResponseEntity<byte[]> pdf(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID iid) throws IOException {
        admin(token,wid); return queries.invoiceFile(wid,iid);
    }

    @GetMapping("/payments/{pid}")
    Object payment(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID pid) {
        admin(token,wid); return payments.payment(wid,pid);
    }
    @GetMapping("/payments/{pid}/evidence")
    ResponseEntity<byte[]> evidence(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID pid) {
        return queries.proof(wid,pid,admin(token,wid));
    }

    @PostMapping("/manual-payments")
    Object submit(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                  @RequestParam UUID invoice,@RequestParam String reference,@RequestParam String method,
                  @RequestParam BigDecimal amount,@RequestParam String currency,@RequestParam LocalDate date,
                  @RequestParam(required=false) MultipartFile proof) throws IOException {
        return payments.submit(wid,admin(token,wid),new PaymentService.Submission(invoice,reference,method,amount,currency,date),proof,false);
    }
    @PostMapping("/checkout")
    Object checkout(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                    @RequestBody PaymentService.Submission request) throws IOException {
        return payments.submit(wid,admin(token,wid),request,null,true);
    }
    record Simulation(UUID key,String outcome) {}
    @PostMapping("/sandbox/{pid}")
    Object simulate(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                    @PathVariable UUID pid,@RequestBody Simulation request) {
        UUID actor=admin(token,wid);
        validate(payments.sandbox() && request.key!=null,"Local sandbox only.");
        return payments.event(wid,actor,pid,request.key.toString(),request.outcome,false,"Local simulation");
    }
}
