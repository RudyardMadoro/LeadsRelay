package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import static com.leadsrelay.iam.PaymentGateway.Capability.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PaymentMethods {
    private final BillingStore b;
    private final PaymentGatewayRegistry registry;
    private final PaymentPolicy cfg;
    private final PlatformEvents audit;

    PaymentMethods(BillingStore b,PaymentGatewayRegistry registry,PlatformEvents audit) {
        this.b=b; this.registry=registry; cfg=registry.policy; this.audit=audit;
    }
    Map<String,Object> overview(UUID wid) {
        if(!cfg.enabled) return Map.of("enabled",false);
        var gateway=registry.get(HOSTED);
        var methods=b.rows("""
            select id,brand,last_four,expiry,is_default,expiry<? expired,consent_at,terms_version
            from payment_method where workspace_id=? and provider=? and environment=? and removed_at is null
            order by is_default desc,consent_at desc
            """,b.now().toLocalDate(),wid,cfg.provider,cfg.mode);
        return Map.of("enabled",true,"environment",cfg.mode,"currency",gateway.currency(),"setupAmount",gateway.minimum(),
            "terms",cfg.terms,"methods",methods,"automatic",consented(wid),"collections",cfg.collections);
    }
    boolean consented(UUID wid) {
        return b.db.queryForObject("""
            select exists(select from payment_consent where workspace_id=? and enabled and provider=? and environment=? and terms_version=?)
            """,Boolean.class,wid,cfg.provider,cfg.mode,cfg.terms);
    }
    long revision(UUID wid) {
        return b.db.queryForObject("select coalesce((select revision from payment_consent where workspace_id=?),0)",Long.class,wid);
    }
    JsonNode current(UUID wid) {
        return b.rows("""
            select * from payment_method where workspace_id=? and provider=? and environment=? and is_default and expiry>=?
            """,wid,cfg.provider,cfg.mode,b.now().toLocalDate()).stream().findFirst().orElse(null);
    }
    private String context(UUID wid,String email,String signature) {
        return "LeadsRelay/payments/"+cfg.provider+"/"+cfg.mode+"/"+wid+"/"+email+"/"+signature;
    }
    String code(JsonNode method) {
        var parts=method.get("encrypted_code").asText().split(":",2);
        String key=parts[0].equals(cfg.keyId)?cfg.key:parts[0].equals(cfg.oldId)?cfg.oldKey:"";
        if(key.isBlank()) throw conflict("Payment credential key unavailable.");
        String scope=context(id(method,"workspace_id"),method.get("email").asText(),method.get("signature").asText());
        String value=new CredentialCipher(key,scope).decrypt(parts[1]);
        if(!parts[0].equals(cfg.keyId)) {
            String updated=cfg.keyId+":"+new CredentialCipher(cfg.key,scope).encrypt(value);
            b.db.update("update payment_method set encrypted_code=? where id=? and encrypted_code=?",updated,id(method,"id"),method.get("encrypted_code").asText());
        }
        return value;
    }
    void save(UUID wid,UUID actor,JsonNode attempt,PaymentGateway.Result result) {
        if(attempt.hasNonNull("method_id") || revision(wid)!=attempt.get("consent_revision").asLong()
            || !cfg.terms.equals(attempt.path("terms_version").asText())) return;
        var card=result.card();
        if(card==null || card.expiry().isBefore(YearMonth.from(b.now())) || result.customer().isBlank()) {
            b.notify(wid,"nonreusable:"+attempt.path("payment_id"),"This card could not be saved. Review automatic renewal before your next payment.");
            return;
        }
        String email=attempt.get("email").asText();
        String encrypted=cfg.keyId+":"+new CredentialCipher(cfg.key,context(wid,email,card.signature())).encrypt(card.code());
        clearDefault(wid);
        UUID method=b.db.queryForObject("""
            insert into payment_method(workspace_id,provider,environment,customer,email,signature,encrypted_code,brand,last_four,expiry,is_default,consent_at,terms_version)
            values(?,?,?,?,?,?,?,?,?,?,true,?,?)
            on conflict(workspace_id,provider,environment,signature) where removed_at is null do update set encrypted_code=excluded.encrypted_code,
            email=excluded.email,customer=excluded.customer,expiry=excluded.expiry,consent_at=excluded.consent_at,terms_version=excluded.terms_version,is_default=true
            returning id
            """,UUID.class,wid,cfg.provider,cfg.mode,result.customer(),email,card.signature(),encrypted,card.brand(),card.lastFour(),
            card.expiry().atEndOfMonth(),time(attempt,"attempted_at"),cfg.terms);
        consent(wid,actor,true,"CARD_SAVED",method);
    }
    private void clearDefault(UUID wid) {
        b.db.update("update payment_method set is_default=false where workspace_id=? and provider=? and environment=? and is_default",wid,cfg.provider,cfg.mode);
    }
    @Transactional
    public void change(UUID wid,UUID actor,UUID method,String action,String terms) {
        registry.get(REUSABLE_CARD);
        var s=b.contract(wid,true);
        boolean enabled=consented(wid);
        if(method!=null) {
            var row=b.one("select * from payment_method where workspace_id=? and id=? and provider=? and environment=? and removed_at is null",
                wid,method,cfg.provider,cfg.mode);
            if(action.equals("REMOVE")) {
                if(row.get("is_default").asBoolean()) enabled=false;
                b.db.update("update payment_method set removed_at=?,encrypted_code=null,is_default=false where id=?",b.now(),method);
            } else {
                validate(action.equals("DEFAULT") && !LocalDate.parse(row.get("expiry").asText()).isBefore(b.now().toLocalDate()),"Replace this expired card.");
                clearDefault(wid);
                b.db.update("update payment_method set is_default=true where id=?",method);
            }
        } else {
            enabled=action.equals("ENABLE");
            validate(!enabled || cfg.terms.equals(terms) && !s.path("cancel_at_end").asBoolean() && current(wid)!=null,
                "Confirm the terms, check cancellation and choose a valid default card.");
        }
        consent(wid,actor,enabled,action,method);
    }
    private void consent(UUID wid,UUID actor,boolean enabled,String action,UUID method) {
        b.db.update("""
            insert into payment_consent values(?,?,?,?,1,?,?,?) on conflict(workspace_id) do update set
            enabled=excluded.enabled,revision=payment_consent.revision+1,changed_at=excluded.changed_at,
            actor=excluded.actor,terms_version=excluded.terms_version,provider=excluded.provider,environment=excluded.environment
            """,wid,cfg.provider,cfg.mode,enabled,b.now(),actor,cfg.terms);
        if(!enabled) b.db.update("update payment_attempt set next_retry=null where workspace_id=?",wid);
        audit.record(actor,wid,method==null?wid:method,"PAYMENT_"+action,null,Boolean.toString(enabled),cfg.terms);
        b.notify(wid,"method:"+revision(wid),"Payment settings updated. Automatic renewal is "+(enabled?"enabled.":"disabled."));
    }
    void reminders(UUID wid) {
        if(!cfg.enabled) return;
        for(var row:b.rows("select id,expiry,last_four from payment_method where workspace_id=? and removed_at is null and expiry<=?",
            wid,b.now().toLocalDate().plusDays(cfg.reminder))) {
            boolean expired=LocalDate.parse(row.path("expiry").asText()).isBefore(b.now().toLocalDate());
            b.notify(wid,"expiry:"+row.get("id")+":"+row.get("expiry")+":"+expired,
                "Card ending "+row.path("last_four").asText()+(expired?" has expired.":" expires soon.")+" Update your payment method.");
        }
    }
}
