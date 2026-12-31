package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class BillingStore {
    final JdbcTemplate db;
    final ObjectMapper json;
    final Clock clock;

    BillingStore(JdbcTemplate db,ObjectMapper mapper,Clock clock) {
        this.db=db;
        this.json=mapper.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        this.clock=clock;
    }
    OffsetDateTime now() { return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC); }
    JsonNode parse(String value) {
        try { return json.readTree(value); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    List<JsonNode> rows(String sql,Object...args) {
        return db.query("select row_to_json(r)::text from ("+sql+") r",(rs,i)->parse(rs.getString(1)),args);
    }
    JsonNode one(String sql,Object...args) {
        return rows(sql,args).stream().findFirst().orElseThrow(()->new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Record unavailable."));
    }
    JsonNode contract(UUID wid,boolean lock) {
        return one("""
            select s.*,v.code,v.version,v.terms from subscription s join plan_version v on v.id=s.plan_id
            where workspace_id=?
            """+(lock?" for update of s":""),wid);
    }
    JsonNode settings() { return one("select * from billing_settings").get("config"); }
    JsonNode offer(String code) { return one("select * from current_offer where code=?",code); }
    static UUID id(JsonNode n,String key) { return UUID.fromString(n.path(key).asText()); }
    static OffsetDateTime time(JsonNode n,String key) {
        return OffsetDateTime.parse(n.path(key).asText()).withOffsetSameInstant(ZoneOffset.UTC);
    }
    static BigDecimal money(BigDecimal amount) { return amount.setScale(2,RoundingMode.HALF_UP); }
    static ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message); }
    static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT,"INVALID_SUBSCRIPTION_TRANSITION",message);
    }
    static void validate(boolean ok,String message) { if(!ok) throw bad(message); }
    void notify(UUID wid,String key,String message) {
        db.update("""
            insert into notification(workspace_id,kind,billing_key,message) values(?,'BILLING',?,?)
            on conflict(workspace_id,billing_key) do nothing
            """,wid,key,message);
    }
    void history(UUID wid,UUID actor,JsonNode before,String action,String reason) {
        var previous=before==null?null:((ObjectNode)before.deepCopy()).without(List.of("terms","code","version")).toString();
        long revision=db.queryForObject("""
            update subscription set revision=revision+1,updated=? where workspace_id=? returning revision
            """,Long.class,now(),wid);
        db.update("""
            insert into subscription_history(workspace_id,actor,occurred_at,action,reason,previous,contract)
            select workspace_id,?,?,?,?,?::jsonb,to_jsonb(s) from subscription s where workspace_id=?
            """,actor,now(),action,reason,previous,wid);
        String message=switch(action) {
            case "CANCEL" -> "Cancellation scheduled. Your current plan continues until the period ends.";
            case "REACTIVATE" -> "The scheduled change has been reversed.";
            case "PAST_DUE" -> "Your renewal invoice is due. Check the payment status before paying manually.";
            case "GRACE_PERIOD" -> "Payment is overdue. Your grace period has started. Review your invoice to maintain access.";
            case "SUSPENDED" -> "Your subscription is suspended. Pay the overdue invoice to restore eligible access.";
            case "SUSPEND" -> "A platform administrator has placed billing access on hold.";
            case "RESTORE" -> "An administrator has removed the billing hold.";
            case "RENEWED" -> "Your renewal payment has been confirmed.";
            default -> "Subscription update · "+action.replace('_',' ').toLowerCase(Locale.ROOT);
        };
        notify(wid,"contract:"+revision,message);
    }
}
