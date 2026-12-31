package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PlanCatalog {
    private final BillingStore b;
    private final PlatformEvents audit;
    PlanCatalog(BillingStore b,PlatformEvents events) { this.b=b; audit=events; }
    record Plan(String code,long revision,String action,ObjectNode terms,OffsetDateTime starts,OffsetDateTime ends,String reason) {}
    record Settings(long revision,JsonNode config,String reason) {}
    record Grant(String key,int value,OffsetDateTime starts,OffsetDateTime ends,String reason) {}
    static void reason(String message) {
        validate(message!=null&&!message.isBlank()&&message.length()<=1000,"Enter a reason of up to 1000 characters.");
    }
    private void currency(String key) {
        try { validate(Currency.getInstance(key).getDefaultFractionDigits()==2,"Only two-decimal currencies are supported."); }
        catch(IllegalArgumentException invalid) { throw bad("Invalid currency code."); }
    }
    private Set<String> keys(String kind) {
        return new HashSet<>(b.db.queryForList("select key from feature_catalogue where kind=?",String.class,kind));
    }
    private void validatePlan(ObjectNode terms,JsonNode cfg) {
        validate(terms!=null && terms.path("prices").isObject() && terms.path("limits").isObject() &&
            terms.path("features").isArray() && terms.path("rank").isIntegralNumber() && terms.path("rank").canConvertToInt()
            && !terms.path("name").asText("").isBlank() && terms.path("visible").isBoolean() &&
            terms.path("trialDays").isIntegralNumber() && terms.path("trialDays").asInt()>=0 && terms.path("trialDays").asInt()<=365,
            "Check name, visibility, rank, trial, features, limits and prices.");
        var flags=keys("FLAG");
        for(var key:terms.path("features")) validate(flags.contains(key.asText()),"Unknown feature.");
        for(var key:keys("LIMIT")) {
            var cap=terms.path("limits").path(key);
            validate(cap.isIntegralNumber() && cap.canConvertToInt() && cap.asInt()>=-1,"Set "+key+" to -1 or a nonnegative limit.");
        }
        terms.get("prices").fields().forEachRemaining(entry->{
            currency(entry.getKey());
            var row=entry.getValue();
            validate(row.isObject() && !row.isEmpty(),"Set at least one interval.");
            row.fields().forEachRemaining(f->validate(Set.of("MONTHLY","ANNUAL").contains(f.getKey())
                && f.getValue().isNumber() && f.getValue().decimalValue().scale()<=2 &&
                f.getValue().decimalValue().precision()<=14 && f.getValue().decimalValue().signum()>=0,"Invalid billing price."));
            if(row.has("MONTHLY") && terms.path("autoAnnual").asBoolean()) {
                var full=row.get("MONTHLY").decimalValue().multiply(BigDecimal.valueOf(12));
                ((ObjectNode)row).put("ANNUAL",money(full.subtract(full.multiply(cfg.path("annualDiscount").decimalValue()).movePointLeft(2))));
            }
        });
    }
    private void defaults(JsonNode cfg) {
        for(String key:List.of("trial","free")) {
            if(!b.db.queryForObject("""
                select exists(select from current_offer o where o.code=? and o.ends is null
                  and not exists(select from plan_version v where v.code=o.code and v.version>o.version and v.starts>statement_timestamp()))
                """,Boolean.class,cfg.path(key).asText())) throw bad("Default plans must stay active without scheduled expiry.");
        }
        var free=b.offer(cfg.get("free").asText()).get("terms");
        var trial=b.offer(cfg.get("trial").asText()).get("terms");
        validate(free.path("visible").asBoolean()&&free.at("/limits/USERS").asInt()!=0,"Default free plan must be visible and include a seat.");
        for(var c:cfg.get("currencies")) {
            var price=free.path("prices").path(c.asText()).path("MONTHLY");
            validate(price.isNumber() && price.decimalValue().signum()==0,"Free must have a zero monthly price for every supported currency.");
        }
        validate(cfg.path("trialDays").asInt()==0 || trial.path("trialDays").asInt()>0 && trial.at("/limits/USERS").asInt()!=0,
            "Choose a trial-eligible plan with a seat.");
    }
    @Transactional
    public void plan(UUID actor,Plan input) {
        reason(input.reason);
        validate(input.code!=null && input.code.matches("[A-Z][A-Z0-9_]{1,39}"),"Choose a stable uppercase code.");
        var cfg=b.one("select config from billing_settings for update").get("config");
        if(input.revision==0 && b.db.update("insert into billing_plan(code,status) values(?,'INACTIVE') on conflict do nothing",input.code)==0)
            throw conflict("Plan code already exists.");
        var old=b.one("select * from billing_plan where code=? for update",input.code);
        if(old.path("revision").asLong()!=Math.max(1,input.revision)||old.path("status").asText().equals("ARCHIVED"))
            throw conflict("Plan archived or stale.");
        UUID version=null;
        switch(input.action) {
            case "DRAFT","PUBLISH" -> {
                validatePlan(input.terms,cfg);
                if(input.action.equals("DRAFT")) {
                    b.db.update("update billing_plan set draft=?::jsonb where code=?",input.terms.toString(),input.code);
                } else {
                    var start=input.starts==null?b.now():input.starts;
                    validate(input.ends==null||input.ends.isAfter(start),"Invalid effective dates.");
                    if(List.of(cfg.path("trial").asText(),cfg.path("free").asText()).contains(input.code))
                        validate(input.ends==null && !start.isAfter(b.now()),"Default plans must stay available.");
                    version=b.db.queryForObject("""
                        insert into plan_version(code,version,terms,starts,ends,actor)
                        select ?,coalesce(max(version),0)+1,?::jsonb,?,?,? from plan_version where code=? returning id
                        """,UUID.class,input.code,input.terms.toString(),start,input.ends,actor,input.code);
                    b.db.update("update billing_plan set status='ACTIVE',draft=null where code=?",input.code);
                }
            }
            case "ACTIVE","INACTIVE","ARCHIVED" -> b.db.update("update billing_plan set status=? where code=?",input.action,input.code);
            default -> throw bad("Unsupported plan action.");
        }
        b.db.update("update billing_plan set revision=revision+1 where code=?",input.code);
        defaults(cfg);
        audit.record(actor,null,version,"PLAN_"+input.action,old.toString(),input.code+" "+Objects.toString(input.terms,""),input.reason);
    }
    @Transactional
    public void configure(UUID actor,Settings input) {
        reason(input.reason);
        var c=input.config;
        var old=b.one("select * from billing_settings for update");
        validate(c!=null && c.path("prefix").asText().matches("[A-Z0-9-]{1,16}") && c.path("fallback").isBoolean()
            && !c.path("issuer").asText("").isBlank() && c.path("free").isTextual() && c.path("trial").isTextual(),"Check invoice and default plan settings.");
        for(var key:List.of("trialDays","graceDays","tax","annualDiscount")) {
            var n=c.path(key);
            validate(n.isNumber() && n.decimalValue().signum()>=0 && (key.endsWith("Days")?n.isIntegralNumber()&&n.decimalValue().compareTo(BigDecimal.valueOf(365))<=0:
                n.decimalValue().compareTo(BigDecimal.valueOf(100))<=0),"Invalid "+key);
        }
        for(var key:List.of("currencies","thresholds","reminders","methods")) {
            var values=c.path(key);
            validate(values.isArray()&&!values.isEmpty(),"Configure "+key);
            for(var value:values) switch(key) {
                case "currencies" -> currency(value.asText());
                case "methods" -> validate(value.isTextual()&&!value.asText().isBlank(),"Enter payment methods.");
                default -> validate(value.isIntegralNumber()&&value.asInt()>0&&value.asInt()<=100,"Check thresholds and reminders.");
            }
        }
        defaults(c);
        if(b.db.update("update billing_settings set config=?::jsonb,revision=revision+1 where revision=?",c.toString(),input.revision)!=1)
            throw conflict("Refresh billing settings.");
        audit.record(actor,null,null,"BILLING_SETTINGS",old.get("config").toString(),c.toString(),input.reason);
    }
    @Transactional
    public void override(UUID actor,UUID wid,Grant input) {
        reason(input.reason);
        b.contract(wid,true);
        var start=input.starts==null?b.now():input.starts;
        validate(input.ends==null||input.ends.isAfter(start),"Invalid expiry.");
        validate(keys("FLAG").contains(input.key)?input.value==0||input.value==1:keys("LIMIT").contains(input.key)&&input.value>=-1,
            "Use 0 or 1 for a feature and -1 for unlimited capacity.");
        var previous=b.one("select billing_terms(?,?) as terms",wid,start).get("terms").get(input.key);
        b.db.update("insert into entitlement_override(workspace_id,key,value,starts,ends,actor,reason) values(?,?,?,?,?,?,?)",
            wid,input.key,input.value,start,input.ends,actor,input.reason);
        audit.record(actor,wid,wid,"OVERRIDE_"+input.key,previous.toString(),Integer.toString(input.value),input.reason);
    }
}
