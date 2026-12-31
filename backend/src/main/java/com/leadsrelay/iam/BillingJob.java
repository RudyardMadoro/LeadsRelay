package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class BillingJob {
    private static final Logger log=LoggerFactory.getLogger(BillingJob.class);
    private final BillingStore b;
    private final SubscriptionService subscriptions;
    private final EntitlementService access;
    private final TransactionTemplate tx;
    private final PlatformEvents events;
    private final PaymentMethods methods;

    BillingJob(BillingStore b,SubscriptionService subscriptions,EntitlementService access,TransactionTemplate tx,PlatformEvents events,PaymentMethods methods) {
        this.methods=methods;
        this.b=b; this.subscriptions=subscriptions; this.access=access; this.tx=tx; this.events=events;
    }
    @Scheduled(fixedDelayString="${app.billing-poll-ms:60000}",initialDelayString="${app.billing-initial-delay:30000}")
    void run() {
        for(UUID wid:b.db.queryForList("select workspace_id from subscription order by workspace_id",UUID.class)) {
            try { tx.executeWithoutResult(status->process(wid)); }
            catch(Exception ex) {
                events.failure("billing");
                log.error("Billing job failed workspace={} type={}",wid,ex.getClass().getSimpleName());
            }
        }
    }
    void process(UUID wid) {
        if(b.db.queryForList("select workspace_id from subscription where workspace_id=? for update skip locked",wid).isEmpty()) return;
        subscriptions.advance(wid);
        methods.reminders(wid);
        var now=b.now();
        var terms=access.effective(wid,null);
        var thresholds=b.settings().get("thresholds");
        access.usage(wid).fields().forEachRemaining(entry->{
            long cap=terms.get(entry.getKey()).asLong();
            if(cap<=0) return;
            for(var level:thresholds) if(entry.getValue().asLong()*100>=level.asLong()*cap)
                b.notify(wid,"usage:"+access.reset()+":"+entry.getKey()+":"+level,
                    entry.getKey()+" usage reached "+level+"% of your allowance.");
        });
        if(b.db.update("""
            update webhook_item i set item_payload='{}',state='QUARANTINED',billing_expired=true,failure_reason='Subscription block expired'
            from webhook_receipt r where i.receipt_id=r.id and i.workspace_id=? and i.billing_blocked_at is not null
            and not i.billing_expired and r.expires_at<=? and i.state in ('QUARANTINED','PENDING','RETRY_SCHEDULED')
            """,wid,now)>0) {
            b.notify(wid,"expired-intake:"+now.toLocalDate(),"Blocked inbound data expired under the provider retention policy.");
            b.db.update("""
                update facebook_lead_submission f set previous_status=f.status,status='DISMISSED',answers='{}',raw_ciphertext=null,
                mapped_values='{}',answer_errors='[]',validation_errors='[]',disclaimer_responses='[]',resolution='{}',
                version=f.version+1,resolution_reason='Blocked payload retention expired'
                from webhook_item i where i.id=f.id and i.billing_expired and i.workspace_id=? and f.workspace_id=i.workspace_id
                and f.status not in ('DISMISSED','COMPLETED')
                """,wid);
            events.failure("billing_intake_expired");
        }
        b.db.update("""
            update webhook_receipt r set payload='{}' where expires_at<=? and payload<>'{}'::jsonb
            and exists(select from webhook_item i where i.receipt_id=r.id and i.workspace_id=? and i.billing_expired)
            """,now,wid);
        for(UUID item:b.db.queryForList("""
            select id from webhook_item where workspace_id=? and billing_blocked_at is not null and not billing_expired
            and state='QUARANTINED' order by billing_blocked_at limit 25
            """,UUID.class,wid)) replay(wid,item);
    }
    boolean replay(UUID wid,UUID item) {
        if(!access.enabled(wid,"LEAD_MANAGEMENT")) return false;
        var terms=access.effective(wid,null);
        var remaining=terms.path("LEADS").asLong();
        boolean space=remaining<0 || access.usage(wid).path("LEADS").asLong()<remaining;
        return b.db.update("""
            update webhook_item i set state='PENDING',next_attempt_at=now(),failure_reason=null
            from integration_connection c,webhook_receipt r,workspace w where i.workspace_id=? and i.id=?
            and i.state='QUARANTINED' and i.billing_blocked_at is not null and not i.billing_expired
            and r.id=i.receipt_id and r.expires_at>? and c.id=i.connection_id and c.workspace_id=i.workspace_id and c.enabled
            and w.id=i.workspace_id and w.lifecycle='ACTIVE'
            and (? or failure_reason not like 'USAGE_LIMIT_REACHED%')
            and case i.provider when 'FACEBOOK_LEAD_ADS' then ? when 'WHATSAPP_CLOUD' then ? and ?
                when 'FACEBOOK_MESSENGER' then ? and ? when 'INSTAGRAM' then ? and ? else ? end
            """,wid,item,b.now(),space,terms.path("FACEBOOK_LEAD_ADS").asInt()==1,
            terms.path("WHATSAPP_INTEGRATION").asInt()==1,terms.path("SHARED_INBOX").asInt()==1,
            terms.path("FACEBOOK_MESSENGER").asInt()==1,terms.path("SHARED_INBOX").asInt()==1,
            terms.path("INSTAGRAM_MESSAGING").asInt()==1,terms.path("SHARED_INBOX").asInt()==1,
            terms.path("SHARED_INBOX").asInt()==1)==1;
    }
}
