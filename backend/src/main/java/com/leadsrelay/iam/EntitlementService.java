package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.*;

@Service
class EntitlementService implements WorkspaceEntitlements {
    private final BillingStore store;
    EntitlementService(BillingStore store) { this.store=store; }

    static boolean restricted(JsonNode s) {
        return s.path("held").asBoolean() || Set.of("SUSPENDED","EXPIRED","CANCELLED").contains(s.path("status").asText());
    }
    JsonNode effective(UUID wid,UUID target) {
        return store.one("select billing_terms(?,?,?) as terms",wid,store.now(),target).get("terms");
    }
    JsonNode usage(UUID wid) {
        return store.one("select billing_usage(?,?) as counts",wid,store.now()).get("counts");
    }
    OffsetDateTime reset() { return store.now().toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay().atOffset(ZoneOffset.UTC); }
    Map<String,Object> capacity(UUID wid,JsonNode terms) {
        var result=new TreeMap<String,Object>();
        usage(wid).fields().forEachRemaining(row->{
            long used=row.getValue().asLong(),limit=terms.path(row.getKey()).asLong();
            var item=new LinkedHashMap<String,Object>();
            item.put("used",used); item.put("limit",limit); item.put("unlimited",limit<0);
            if(limit>=0) {
                item.put("remaining",Math.max(0,limit-used));
                item.put("percent",limit==0?100:used*100/limit);
            }
            if(row.getKey().equals("LEADS")) item.put("reset",reset());
            result.put(row.getKey(),item);
        });
        return result;
    }
    @Override public Map<String,Object> summary(UUID wid) {
        var s=store.contract(wid,false);
        return Map.of("features",effective(wid,null),"status",s.get("status"),"held",s.get("held"),
            "trialEnd",s.get("trial_end"),"plan",s.at("/terms/name"),"graceEnd",s.get("grace_end"));
    }
    boolean enabled(UUID wid,String key) {
        try { require(wid,key); return true; }
        catch(ApiException e) { if(e.status()!=HttpStatus.PAYMENT_REQUIRED) throw e; return false; }
    }
    @Override public void require(UUID wid,String...keys) {
        JsonNode s=store.contract(wid,false);
        if(restricted(s) || (s.hasNonNull("grace_end") && !time(s,"grace_end").isAfter(store.now())))
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED,"SUBSCRIPTION_SUSPENDED",
                "Business access is paused. A workspace administrator can review Billing & Subscription.");
        UUID fallback=null;
        if("TRIALING".equals(s.path("status").asText()) && !time(s,"trial_end").isAfter(store.now())) {
            var config=store.settings();
            if(!config.path("fallback").asBoolean()) throw new ApiException(HttpStatus.PAYMENT_REQUIRED,"TRIAL_EXPIRED","Your trial has ended.");
            fallback=id(store.offer(config.path("free").asText()),"id");
        }
        if(keys.length==0) return;
        var terms=effective(wid,fallback);
        for(String key:keys) if(terms.path(key).asInt()!=1)
            throw new ApiException(HttpStatus.PAYMENT_REQUIRED,"FEATURE_NOT_INCLUDED",
                key.replace('_',' ')+" is unavailable on this subscription. Contact your workspace administrator.",Map.of("feature",key));
    }
    // IAM calls this only after validating identity, membership and requested grants.
    public void check(UUID wid,UUID actor,String permission) {
        if(permission!=null) switch(permission) {
            case "REROUTE_LEADS","PREVIEW_ROUTING" -> require(wid,"AUTOMATIC_ROUTING");
            case "MANAGE_PIPELINES" -> require(wid,"CUSTOM_PIPELINES");
            case "MANAGE_FIELDS" -> require(wid,"CUSTOM_FIELDS");
            case "COMMISSION_CONFIGURE","COMMISSION_ATTRIBUTE" -> require(wid,"COMMISSION_REPORTING");
        }
        if(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            var req=attrs.getRequest();
            String path=Objects.toString(req.getAttribute(org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),
                req.getRequestURI());
            String p=path.replaceFirst("^.*/workspaces/[^/]+/","");
            if(p.endsWith("/messaging-preferences")||p.endsWith("/consent")||p.endsWith("/redact-answers")) return;
            if(p.startsWith("inbox")||p.startsWith("attachments")) { require(wid,"SHARED_INBOX"); return; }
            if(p.startsWith("contacts")) { require(wid,"CONTACT_MANAGEMENT"); return; }
            if(p.startsWith("leads")||p.startsWith("queues")||p.equals("pipeline")) {
                require(wid,"LEAD_MANAGEMENT");
                if(p.contains("/notes")||p.contains("/task")) require(wid,"NOTES_AND_TASKS");
                if(p.endsWith("/fields")) require(wid,"CUSTOM_FIELDS");
                if(p.endsWith("/reroute")) require(wid,"AUTOMATIC_ROUTING");
                return;
            }
            if(p.startsWith("tasks")) { require(wid,"NOTES_AND_TASKS"); return; }
            if(p.startsWith("reminders")) { require(wid,"REMINDERS"); return; }
            if(p.startsWith("commission")) { require(wid,"COMMISSION_REPORTING"); return; }
            if(!req.getMethod().equals("GET")&&!p.endsWith("/disconnect")&&!p.endsWith("/disable")) {
                if(p.contains("routing/")) require(wid,"AUTOMATIC_ROUTING");
                if(p.endsWith("/pipelines")) require(wid,"CUSTOM_PIPELINES");
                if(p.endsWith("/fields")||p.endsWith("/custom-fields")) require(wid,"CUSTOM_FIELDS");
                if(p.contains("whatsapp")) require(wid,"WHATSAPP_INTEGRATION");
                if(p.contains("facebook")) require(wid,"FACEBOOK_LEAD_ADS");
                if(p.contains("messenger")) require(wid,"FACEBOOK_MESSENGER");
                if(p.contains("instagram")) require(wid,"INSTAGRAM_MESSAGING");
            }
        }
        if("VIEW_AUDIT".equals(permission)) require(wid,"AUDIT_LOG_ACCESS"); else require(wid);
    }

    static boolean withdrawal(String body) {
        return body!=null && Set.of("stop","unsubscribe","cancel","end","quit")
            .contains(body.toLowerCase(Locale.ROOT).replaceAll("[^a-z]",""));
    }

    private static final Pattern LIMIT=Pattern.compile("BILLING_LIMIT:(\\w+):(\\d+):(\\d+)");
    static ApiException restriction(Throwable failure) {
        for(Throwable t=failure;t!=null;t=t.getCause()) {
            if(t instanceof ApiException e && e.status()==HttpStatus.PAYMENT_REQUIRED) return e;
            var match=LIMIT.matcher(Objects.toString(t.getMessage(),""));
            if(match.find() && t instanceof java.sql.SQLException sql && "P1601".equals(sql.getSQLState()))
                return new ApiException(HttpStatus.PAYMENT_REQUIRED,"USAGE_LIMIT_REACHED",
                    "The "+match.group(1).toLowerCase(Locale.ROOT)+" allowance has been reached. Review usage in Billing.",
                    Map.of("metric",match.group(1),"used",Long.parseLong(match.group(2)),"limit",Long.parseLong(match.group(3)),"remaining",0));
        }
        return null;
    }
}
