package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.io.IOException;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

@RestController
class GatewayController {
    private static final String ROOT="/api/workspaces/{wid}/billing";
    private final IamService iam;
    private final PaymentMethods methods;
    private final PaymentCollections collections;
    private final PaymentVerification verification;
    private final BillingQueries queries;
    private final PaymentJobs jobs;
    private final PlatformEvents events;

    GatewayController(IamService iam,PaymentMethods methods,PaymentCollections collections,PaymentVerification verification,
                      BillingQueries queries,PaymentJobs jobs,PlatformEvents events) {
        this.iam=iam; this.methods=methods; this.collections=collections; this.verification=verification;
        this.queries=queries; this.jobs=jobs; this.events=events;
    }
    private UUID admin(String token,UUID wid) {
        UUID actor=iam.billingAccess(token,wid,true).user().id();
        events.limit("gateway:"+actor,60);
        return actor;
    }

    record Consent(boolean accepted,String terms) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        void unexpected(String name,Object value) { throw bad("Only consent and terms may be supplied."); }
    }
    @PostMapping({ROOT+"/invoices/{iid}/pay",ROOT+"/payment-methods/setup"})
    Object checkout(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                    @PathVariable(required=false) UUID iid,@RequestHeader("Idempotency-Key") UUID key,@RequestBody Consent input) {
        return collections.start(wid,admin(token,wid),iid,key,input.accepted,input.terms);
    }
    @GetMapping(ROOT+"/payment-methods")
    Object methods(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        admin(token,wid);
        return methods.overview(wid);
    }
    @PutMapping(ROOT+"/payment-methods/{id}/default")
    void select(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID id) {
        methods.change(wid,admin(token,wid),id,"DEFAULT",null);
    }
    @DeleteMapping(ROOT+"/payment-methods/{id}")
    void remove(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID id) {
        methods.change(wid,admin(token,wid),id,"REMOVE",null);
    }
    @PutMapping(ROOT+"/auto-renewal")
    void consent(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody Consent input) {
        methods.change(wid,admin(token,wid),null,input.accepted?"ENABLE":"DISABLE",input.terms);
    }
    @PostMapping(ROOT+"/payments/{pid}/resume")
    Object resume(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID pid) {
        return collections.resume(wid,admin(token,wid),pid);
    }
    @PostMapping(ROOT+"/payments/{pid}/verify")
    Object verify(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID pid) {
        admin(token,wid);
        return verification.verify(wid,pid);
    }
    @GetMapping(ROOT+"/payments/{pid}/receipt")
    org.springframework.http.ResponseEntity<byte[]> receipt(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID pid) throws IOException {
        admin(token,wid);
        return queries.receipt(wid,pid);
    }
    @PostMapping("${PAYSTACK_WEBHOOK_PATH:/api/webhooks/paystack}")
    void webhook(@RequestHeader HttpHeaders headers,HttpServletRequest request) throws IOException {
        byte[] body=request.getInputStream().readNBytes(262145);
        validate(body.length<=262144,"Event too large.");
        jobs.receive("PAYSTACK",body,headers);
    }
}
