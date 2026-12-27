package com.leadsrelay.iam;

import static com.leadsrelay.iam.FacebookWebhookService.digest;
import static com.leadsrelay.iam.FacebookWebhookService.id;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** The Page callback has already verified the signature over the original bytes. */
@Service
class MessengerWebhookService {
    static final String PROVIDER = "FACEBOOK_MESSENGER";
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final CredentialCipher cipher;
    private final MessengerIntake intake;
    private final MessengerOutboundService outbound;
    private final String appId;

    MessengerWebhookService(JdbcTemplate db, ObjectMapper json, CredentialCipher cipher,
            MessengerIntake intake, MessengerOutboundService outbound, @Value("${app.meta-app-id:}") String appId) {
        this.db=db;
        this.json=json;
        this.cipher=cipher;
        this.intake=intake;
        this.outbound=outbound;
        this.appId=appId;
    }

    record Batch(int accepted, int duplicates) {}
    private record Route(UUID workspace, UUID connection) {}
    enum Kind { MESSAGE, POSTBACK, REFERRAL, ECHO, DELIVERY, READ, OPTIN, OPTOUT, UNKNOWN }
    private static Kind kind(JsonNode event) {
        if (event.path("message").isObject())
            return event.path("message").path("is_echo").asBoolean() ? Kind.ECHO : Kind.MESSAGE;
        for (Kind type: List.of(Kind.POSTBACK,Kind.REFERRAL,Kind.DELIVERY,Kind.READ,Kind.OPTIN,Kind.OPTOUT))
            if (event.path(type.name().toLowerCase(Locale.ROOT)).isObject()) return type;
        return Kind.UNKNOWN;
    }

    Batch store(UUID receipt, JsonNode entry, String environment) {
        String page=id(entry.path("id"));
        var routes=db.query("""
            select workspace_id,id from integration_connection
            where provider=? and app_environment=? and meta_app_id=? and external_asset_id=?
              and enabled and verified_at is not null and webhook_subscribed
            """,(r,n)->new Route(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),
            PROVIDER,environment,appId,page);
        Route route=routes.size()==1 ? routes.getFirst() : new Route(null,null);
        int accepted=0, duplicates=0;
        for (var event : entry.path("messaging")) {
            Kind type=kind(event);
            boolean echo=type==Kind.ECHO;
            String asset=id(event.path(echo?"sender":"recipient").path("id"));
            String participant=id(event.path(echo?"recipient":"sender").path("id"));
            OffsetDateTime time=timestamp(event.path("timestamp"));
            String failure=null;
            if (route.connection()==null || appId.isBlank()) failure="Unknown, disconnected or ambiguous Messenger Page.";
            else if (!page.equals(asset) || participant==null || participant.equals(asset))
                failure="Messenger Page or participant mismatch.";
            else if (time==null || type==Kind.UNKNOWN) failure="Missing timestamp or unsupported Messenger event.";
            String mid=event.path(type==Kind.POSTBACK?"postback":"message").path("mid").asText("");
            if (mid.length()>255 || mid.chars().anyMatch(Character::isISOControl)) failure="Invalid Messenger message ID.";
            boolean routed=failure==null;
            // Unrouted payloads never become replayable against a later Page registration.
            String scope=routed ? route.connection().toString() : "unrouted:"+environment+":"+page;
            String key=hash(scope+":"+type+":"+(routed && !mid.isBlank()?mid:event.toString()));
            String protectedEvent=routed ? cipher.encrypt(event.toString()) : null;
            int inserted=db.update("""
                insert into webhook_item(receipt_id,workspace_id,connection_id,provider,external_asset_id,
                    deduplication_key,item_payload,state,failure_reason,provider_occurred_at)
                values(?,?,?,?,?,?,jsonb_strip_nulls(jsonb_build_object('type',?::text,'event',?::text)),
                    ?::integration_state,?,?) on conflict(provider,deduplication_key) do nothing
                """,receipt,routed?route.workspace():null,routed?route.connection():null,PROVIDER,page,key,
                type.name(),protectedEvent,routed?"PENDING":"QUARANTINED",failure,time);
            if (inserted==1) accepted++; else duplicates++;
        }
        if (route.connection()!=null) db.update("""
            update integration_connection set last_receipt_at=clock_timestamp(),duplicate_count=duplicate_count+?
            where workspace_id=? and id=?
            """,duplicates,route.workspace(),route.connection());
        return new Batch(accepted,duplicates);
    }

    boolean process(UUID wid, UUID connection, UUID item, Map<String,Object> envelope) {
        var rows=db.query("""
            select ic.external_asset_id,r.received_at from webhook_item i
            join integration_connection ic on ic.id=i.connection_id and ic.workspace_id=i.workspace_id
            join webhook_receipt r on r.id=i.receipt_id and r.app_environment=ic.app_environment
            where i.id=? and i.workspace_id=? and i.connection_id=? and ic.provider=?
                and ic.external_asset_id=i.external_asset_id and ic.enabled and ic.webhook_subscribed
                and ic.meta_app_id=? and ic.verified_at is not null
            """,(r,n)->new Source(r.getString(1),r.getTimestamp(2).toInstant()),item,wid,connection,PROVIDER,appId);
        if (rows.size()!=1) return false;
        Source source=rows.getFirst();
        JsonNode event;
        try { event=json.readTree(cipher.decrypt((String)envelope.get("event"))); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("Invalid verified event."); }
        Kind type=kind(event);
        String psid=event.path(type==Kind.ECHO?"recipient":"sender").path("id").asText();
        Instant time=timestamp(event.path("timestamp")).toInstant();
        ConversationInitiationService.lockIdentity(db,connection,psid);
        if (type==Kind.DELIVERY || type==Kind.READ) {
            outbound.handleReceipt(wid,connection,psid,event,time);
        } else if (type!=Kind.ECHO || !outbound.reconcileEcho(wid,connection,psid,event,time)) {
            intake.capture(wid,connection,source.page(),psid,type,event,time,source.received());
        }
        return true;
    }

    private record Source(String page, Instant received) {}
    static String hash(String value) { return digest(value.getBytes(StandardCharsets.UTF_8)); }
    private static OffsetDateTime timestamp(JsonNode value) {
        try {
            var time=Instant.ofEpochMilli(Long.parseLong(value.asText())).atOffset(ZoneOffset.UTC);
            return time.getYear()>=1970 && time.getYear()<=9999 ? time : null;
        } catch (RuntimeException invalid) { return null; }
    }
}
