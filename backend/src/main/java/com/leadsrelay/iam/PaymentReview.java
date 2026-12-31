package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentReview {
    private final BillingStore b;
    private final PaymentPolicy cfg;
    private final PlatformEvents events;

    PaymentReview(BillingStore b,PaymentPolicy cfg,PlatformEvents events) {
        this.b=b; this.cfg=cfg; this.events=events;
    }
    void record(String ref,String finding) {
        if(b.db.update("""
            insert into payment_comparison(provider,environment,reference,finding,observed)
            values(?,?,?,?,?) on conflict do nothing
            """,cfg.provider,cfg.mode,ref,finding,b.now())==1 && !"MATCHED".equals(finding)) events.failure("payment_discrepancy");
    }
    @Transactional
    public void resolve(UUID actor,UUID id,String reason) {
        PlanCatalog.reason(reason);
        if(b.db.update("""
            update payment_comparison set resolved_at=?,resolution=?,resolved_by=?
            where id=? and environment=? and provider=? and resolved_at is null and finding<>'MATCHED'
            """,b.now(),reason,actor,id,cfg.mode,cfg.provider)!=1) throw conflict("Finding unavailable or resolved.");
        events.record(actor,null,id,"RECONCILIATION_RESOLVED",null,"RESOLVED",reason);
    }
}
