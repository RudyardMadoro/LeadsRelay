package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import static com.leadsrelay.iam.PaymentGateway.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.*;
import org.springframework.http.HttpHeaders;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentJobs {
    // Keep bounded HTTP work off the shared scheduler used by CRM reminders and channel delivery.
    private final ExecutorService workers=Executors.newFixedThreadPool(3,Thread.ofPlatform().name("payment-",0).daemon().factory());
    private final Set<String> running=ConcurrentHashMap.newKeySet();
    @jakarta.annotation.PreDestroy void shutdown() { workers.shutdownNow(); }
    private void dispatch(String name,Runnable task) {
        if(!cfg.enabled || !running.add(name)) return;
        workers.submit(()->{
            try { task.run(); }
            catch(Exception ex) { error(name,ex); }
            finally { running.remove(name); }
        });
    }
    private static final Logger log=LoggerFactory.getLogger(PaymentJobs.class);
    private final BillingStore b;
    private final PaymentGatewayRegistry registry;
    private final PaymentPolicy cfg;
    private final PaymentCollections collections;
    private final PaymentVerification verify;
    private final PaymentRefunds refunds;
    private final PaymentReview review;
    private final PlatformEvents events;

    PaymentJobs(BillingStore b,PaymentGatewayRegistry registry,PaymentCollections collections,PaymentVerification verify,
                PaymentRefunds refunds,PaymentReview review,PlatformEvents events) {
        this.b=b; this.registry=registry; cfg=registry.policy; this.collections=collections; this.verify=verify;
        this.refunds=refunds; this.review=review; this.events=events;
    }
    void receive(String provider,byte[] raw,HttpHeaders headers) {
        Event e=registry.get(provider,Capability.WEBHOOK).authenticate(raw,headers);
        int count=b.db.update("""
            insert into payment_webhook(provider,environment,event_key,event_type,reference,resource,received,available)
            values(?,?,?,?,?,?,?,?) on conflict do nothing
            """,cfg.provider,cfg.mode,e.key(),e.type(),e.reference(),e.resource(),b.now(),b.now());
        log.info("payment webhook provider={} type={} duplicate={}",provider,e.type(),count==0);
    }
    @Transactional
    public void replay(UUID actor,UUID id) {
        if(b.db.update("""
            update payment_webhook set status='PENDING',available=?,attempts=0,processed=null,failure=null
            where id=? and provider=? and environment=? and status in ('FAILED','PROCESSED')
            """,b.now(),id,cfg.provider,cfg.mode)==0) throw conflict("Event unavailable for replay.");
        events.record(actor,null,id,"PAYMENT_WEBHOOK_REPLAY",null,"PENDING","Operator replay");
    }
    private void process(JsonNode event) {
        String type=event.path("event_type").asText();
        String ref=event.path("reference").asText("");
        String resource=event.path("resource").asText("");
        if(type.startsWith("refund.")) {
            var ids=b.db.queryForList("""
                select id from payment_refund where provider=? and environment=? and (remote_id=? or id::text=?)
                """,UUID.class,cfg.provider,cfg.mode,resource,ref);
            if(ids.size()!=1) {
                review.record(resource.isEmpty()?ref:resource,"UNMATCHED_REFUND");
                throw new Failure("UNMATCHED_REFUND");
            }
            refunds.check(ids.getFirst());
        } else if(type.startsWith("charge.dispute.")) {
            review.record(ref.isEmpty()?resource:ref,"DISPUTE_"+type.substring(type.lastIndexOf('.')+1).toUpperCase(Locale.ROOT));
        } else if(type.equals("charge.success")) {
            var rows=byReference(ref);
            if(rows.isEmpty()) {
                review.record(ref,"MISSING_INTERNAL");
                throw new Failure("UNMATCHED");
            }
            var p=rows.getFirst();
            var result=verify.verify(id(p,"workspace_id"),id(p,"id"));
            if(!result.get("status").asText().equals("APPROVED")) throw new Failure("NOT_CONFIRMED");
        }
    }
    private List<JsonNode> byReference(String ref) {
        return b.rows("select * from billing_payment where provider=? and environment=? and reference=?",cfg.provider,cfg.mode,ref);
    }
    @Scheduled(fixedDelayString="${PAYMENT_WEBHOOK_POLL_MS:3000}",initialDelayString="${app.billing-initial-delay:30000}")
    void scheduledInbox() { dispatch("inbox",this::inbox); }
    void inbox() {
        if(!cfg.enabled) return;
        for(int i=0;i<cfg.batch;i++) {
            UUID claim=UUID.randomUUID();
            var batch=b.db.query("""
                update payment_webhook set status='PROCESSING',attempts=attempts+1,available=?,claim=? where id=(
                select id from payment_webhook where provider=? and environment=? and status in ('PENDING','PROCESSING')
                and available<=? order by available limit 1 for update skip locked) returning row_to_json(payment_webhook)::text
                """,(r,n)->b.parse(r.getString(1)),b.now().plusMinutes(3),claim,cfg.provider,cfg.mode,b.now());
            if(batch.isEmpty()) return;
            var event=batch.getFirst();
            try {
                process(event);
                b.db.update("update payment_webhook set status='PROCESSED',processed=?,failure=null where claim=?",b.now(),claim);
            } catch(Exception ex) {
                error("webhook",ex);
                int count=event.get("attempts").asInt();
                b.db.update("update payment_webhook set status=?,failure=?,available=? where claim=?",
                    count>=cfg.webhookAttempts?"FAILED":"PENDING",ex instanceof Failure?ex.getMessage():"REVIEW",
                    b.now().plusSeconds(10L<<Math.min(count,8)),claim);
            }
        }
    }
    private void error(String kind,Exception ex) {
        log.error("payment operation={} error={}",kind,ex.getClass().getSimpleName());
        events.failure("payment_"+kind);
    }
    @Scheduled(fixedDelayString="${PAYMENT_COLLECTION_POLL_MS:60000}",initialDelayString="${app.billing-initial-delay:30000}")
    void scheduledCollections() { dispatch("collections",this::run); }
    void run() {
        if(!cfg.enabled) return;
        checkPending();
        for(UUID wid:collections.due()) {
            try { collections.collect(wid); }
            catch(Exception ex) { error("collect",ex); }
        }
    }
    private void checkPending() {
        for(var row:b.rows("""
            select workspace_id,payment_id from payment_attempt where provider=? and environment=? and verify_after<=?
            order by verify_after limit ?
            """,cfg.provider,cfg.mode,b.now(),cfg.batch)) {
            var pid=id(row,"payment_id");
            try {
                if(b.db.update("update payment_attempt set verify_after=? where payment_id=? and verify_after<=?",b.now().plusMinutes(5),pid,b.now())==1)
                    verify.verify(id(row,"workspace_id"),pid);
            } catch(Exception ex) { error("verify",ex); }
        }
        for(UUID key:b.db.queryForList("""
            select id from payment_refund where provider=? and environment=? and check_after<=? order by check_after limit ?
            """,UUID.class,cfg.provider,cfg.mode,b.now(),cfg.batch)) {
            try {
                if(b.db.update("update payment_refund set check_after=? where id=? and check_after<=?",b.now().plusMinutes(5),key,b.now())==1)
                    refunds.check(key);
            } catch(Exception ex) { error("refund",ex); }
        }
    }
    @Scheduled(fixedDelayString="${PAYMENT_RECONCILIATION_MS:900000}",initialDelayString="${app.billing-initial-delay:30000}")
    void scheduledScan() { dispatch("reconcile",this::reconcile); }
    // Only provider reads here. Paginate over fixed bounds, retaining the cursor across restarts.
    void reconcile() {
        var gateway=registry.get(Capability.TRANSACTION_LIST);
        checkPending();
        UUID claim=UUID.randomUUID();
        var now=b.now();
        b.db.update("""
            insert into payment_scan(provider,environment,since,available) values(?,?,?,?) on conflict do nothing
            """,cfg.provider,cfg.mode,now.minusDays(cfg.lookback),now);
        var scans=b.db.query("""
            update payment_scan set claim=?,available=?,until_at=coalesce(until_at,?) where provider=? and environment=? and available<=?
            returning row_to_json(payment_scan)::text
            """,(r,n)->b.parse(r.getString(1)),claim,now.plusMinutes(10),now,cfg.provider,cfg.mode,now);
        if(scans.isEmpty()) return;
        var scan=scans.getFirst();
        var page=gateway.list(time(scan,"since").toInstant(),time(scan,"until_at").toInstant(),scan.get("page").asInt(),cfg.batch);
        for(var result:page.entries()) {
            if(!cfg.mode.equals(result.environment()) || result.outcome()!=Outcome.SUCCESS && result.outcome()!=Outcome.REVERSED) continue;
            var rows=byReference(result.reference());
            if(rows.isEmpty()) { review.record(result.reference(),"MISSING_INTERNAL"); continue; }
            var p=rows.getFirst();
            if(!b.db.queryForObject("select exists(select from payment_webhook where environment=? and provider=? and reference=? and event_type='charge.success')",
                Boolean.class,cfg.mode,cfg.provider,result.reference())) review.record(result.reference(),"MISSING_WEBHOOK");
            if(p.hasNonNull("gateway_id") && !p.path("gateway_id").asText().equals(result.id())) review.record(result.reference(),"DUPLICATE");
            if(!p.get("status").asText().equals("APPROVED") || result.outcome()==Outcome.REVERSED)
                verify.verify(id(p,"workspace_id"),id(p,"id"));
            else if(!p.get("currency").asText().equals(result.currency())) review.record(result.reference(),"CURRENCY_MISMATCH");
            else if(minor(p.get("amount").decimalValue(),result.currency())!=result.minor()) review.record(result.reference(),"AMOUNT_MISMATCH");
        }
        for(var external:page.refunds()) {
            if(!cfg.mode.equals(external.environment())) continue;
            var local=b.rows("""
                select id,status,remote_id from payment_refund where provider=? and environment=? and (remote_id=? or id::text=?)
                """,cfg.provider,cfg.mode,external.id(),external.reference());
            if(local.size()!=1) review.record(external.id(),"UNMATCHED_REFUND");
            else {
                var row=local.getFirst();
                if(!external.status().equals(row.get("status").asText()) || !external.id().equals(row.path("remote_id").asText()))
                    refunds.check(id(row,"id"));
            }
        }
        for(var p:b.rows("""
            select p.id,p.workspace_id from billing_payment p join payment_attempt a on a.payment_id=p.id
            where p.status='APPROVED' and p.provider=? and p.environment=? and a.last_checked<? order by a.last_checked limit ?
            """,cfg.provider,cfg.mode,now.minusDays(1),cfg.batch)) {
            verify.verify(id(p,"workspace_id"),id(p,"id"));
            b.db.update("update payment_attempt set last_checked=? where payment_id=?",now,id(p,"id"));
        }
        if(page.more()) b.db.update("update payment_scan set page=page+1,available=? where claim=?",b.now(),claim);
        else b.db.update("update payment_scan set page=1,since=until_at-interval '1 hour',until_at=null,available=? where claim=?",b.now(),claim);
        log.info("payment reconciliation claim={} rows={} more={}",claim,page.entries().size(),page.more());
    }
}
