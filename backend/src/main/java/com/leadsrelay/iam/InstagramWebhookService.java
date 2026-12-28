package com.leadsrelay.iam;

import static com.leadsrelay.iam.FacebookWebhookService.*;
import static com.leadsrelay.iam.MessengerWebhookService.hash;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class InstagramWebhookService {
    static final String PROVIDER="INSTAGRAM";
    private final MetaWebhookAuth auth;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final CredentialCipher cipher;
    private final MeterRegistry metrics;
    private final MessengerIntake intake;
    private final InstagramOutboundService outbound;
    private final InstagramUpdates updates;
    private final String appId, environment;

    InstagramWebhookService(MetaWebhookAuth auth, JdbcTemplate db, TransactionTemplate tx, ObjectMapper json,
            CredentialCipher cipher, MeterRegistry metrics, MessengerIntake intake, InstagramOutboundService outbound,
            InstagramUpdates updates, @Value("${app.meta-app-id:}") String appId,
            @Value("${app.meta-app-environment:primary}") String environment) {
        this.auth=auth;
        this.db=db;
        this.tx=tx;
        this.json=json;
        this.cipher=cipher;
        this.metrics=metrics;
        this.intake=intake;
        this.outbound=outbound;
        this.updates=updates;
        this.appId=appId;
        this.environment=environment;
    }

    Receipt receive(String signature,byte[] raw) {
        if (raw.length>MAX_BATCH_BYTES)
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE,"PAYLOAD_TOO_LARGE","Webhook batch exceeds the size limit.");
        auth.authenticate(signature,raw);
        JsonNode batch;
        try { batch=json.readTree(raw); }
        catch (java.io.IOException invalid) { throw badBatch(); }
        if (batch==null || !"instagram".equals(batch.path("object").asText()) || !batch.path("entry").isArray())
            throw badBatch();
        try {
            Receipt result=Objects.requireNonNull(tx.execute(status->store(batch.path("entry"),raw)));
            metrics.counter("instagram.webhook.accepted").increment(result.accepted());
            metrics.counter("instagram.webhook.duplicates").increment(result.deduplicated());
            return result;
        } catch (DataAccessException unavailable) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DURABLE_STORAGE_FAILED","Webhook could not be stored. Retry delivery.");
        }
    }

    private static ApiException badBatch() {
        return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_WEBHOOK","Expected an Instagram webhook batch.");
    }

    private Receipt store(JsonNode entries,byte[] raw) {
        UUID receipt=UUID.randomUUID();
        db.update("""
            insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256)
            values(?,?,?,jsonb_build_object('object','instagram','entries',?::int),?)
            """,receipt,PROVIDER,environment,entries.size(),digest(raw));
        int accepted=0,duplicates=0;
        for (var entry:entries) {
            String account=id(entry.path("id"));
            var route=db.query("""
                select id,workspace_id from integration_connection
                where provider='INSTAGRAM' and app_environment=? and meta_app_id=? and external_asset_id=?
                  and enabled and verified_at is not null and webhook_subscribed
                """,(r,n)->new Route(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),environment,appId,account);
            Route target=!appId.isBlank() && route.size()==1 ? route.getFirst() : new Route(null,null);
            List<JsonNode> events=new ArrayList<>();
            if (entry.path("messaging").isArray()) entry.path("messaging").forEach(events::add);
            // Instagram object subscriptions can also deliver field/value envelopes.
            if (entry.path("changes").isArray()) for (var change:entry.path("changes")) {
                String field=change.path("field").asText("");
                events.add(switch (field) {
                    case "messages","messaging_postbacks","messaging_seen","messaging_referral",
                         "message_edit","message_reactions" -> change.path("value");
                    default -> change;
                });
            }
            if (events.isEmpty()) events.add(entry);
            int repeated=0;
            for (var event:events) {
                if (storeItem(receipt,account,target,event)) accepted++;
                else repeated++;
            }
            duplicates+=repeated;
            if (target.connection()!=null) db.update("""
                update integration_connection set last_receipt_at=clock_timestamp(),duplicate_count=duplicate_count+?
                where workspace_id=? and id=?
                """,repeated,target.workspace(),target.connection());
        }
        return new Receipt(receipt,accepted,duplicates,0);
    }

    enum Kind { MESSAGE, POSTBACK, REFERRAL, ECHO, READ, REACTION, EDIT, DELETE, UNSUPPORTED }

    private record Event(Kind kind,String participant,String mid,OffsetDateTime time,String problem) {}

    private static Event parse(String account,JsonNode event) {
        var message=event.path("message");
        String sender=id(event.path("sender").path("id")),recipient=id(event.path("recipient").path("id"));
        boolean business=account!=null && account.equals(sender);
        String participant=business?recipient:sender;
        Kind kind=Kind.UNSUPPORTED;
        if (message.path("is_deleted").asBoolean()) kind=Kind.DELETE;
        else if (event.path("message_edit").isObject()) kind=Kind.EDIT;
        else if (event.path("reaction").isObject()) kind=Kind.REACTION;
        else if (event.path("read").isObject()) kind=Kind.READ;
        else if (message.isObject()) kind=business || message.path("is_echo").asBoolean()?Kind.ECHO:Kind.MESSAGE;
        else if (event.path("postback").isObject()) kind=Kind.POSTBACK;
        else if (event.path("referral").isObject()) kind=Kind.REFERRAL;
        JsonNode content=switch (kind) {
            case EDIT -> event.path("message_edit");
            case REACTION -> event.path("reaction");
            case READ -> event.path("read");
            case POSTBACK -> event.path("postback");
            default -> message;
        };
        String mid=content.path("mid").asText("");
        OffsetDateTime time=timestamp(event.path("timestamp"));
        String problem=null;
        if (kind==Kind.UNSUPPORTED || event.path("is_self").asBoolean() || message.path("is_self").asBoolean()) {
            kind=Kind.UNSUPPORTED;
            problem="Unsupported Instagram event.";
        } else if (account==null || participant==null || participant.equals(account) || (!business && !account.equals(recipient))
                || business != (kind==Kind.ECHO) && !Set.of(Kind.DELETE,Kind.EDIT,Kind.REACTION).contains(kind))
            problem="Instagram account or participant mismatch.";
        else if (time==null) problem="Missing or invalid Instagram timestamp.";
        else if (mid.length()>255 || mid.chars().anyMatch(Character::isISOControl)
                || (mid.isBlank() && kind!=Kind.REFERRAL && kind!=Kind.POSTBACK))
            problem="Invalid Instagram message ID.";
        else if (kind==Kind.EDIT && MessengerIntake.text(content.path("text"),65536)==null)
            problem="Invalid Instagram message edit.";
        else if (kind==Kind.REACTION && !Set.of("react","unreact").contains(content.path("action").asText("")))
            problem="Invalid Instagram reaction.";
        return new Event(kind,participant,mid,time,problem);
    }

    private boolean storeItem(UUID receipt,String account,Route target,JsonNode raw) {
        var event=parse(account,raw);
        String problem=target.connection()==null?"Unknown or disconnected Instagram account.":event.problem;
        boolean valid=problem==null;
        String scope=target.connection()==null?"unrouted:"+environment+":"+account:target.connection().toString();
        boolean stable=valid && !event.mid.isBlank() && Set.of(Kind.MESSAGE,Kind.ECHO,Kind.POSTBACK).contains(event.kind);
        String key=hash(scope+":"+event.kind+":"+(stable?event.mid:raw.toString()));
        // Invalid events have a diagnostic but no customer payload and cannot be replayed.
        return db.update("""
            insert into webhook_item(receipt_id,workspace_id,connection_id,provider,external_asset_id,
                deduplication_key,item_payload,state,failure_reason,provider_occurred_at)
            values(?,?,?,?,?,?,jsonb_strip_nulls(jsonb_build_object('type',?::text,'event',?::text)),
                ?::integration_state,?,?) on conflict(provider,deduplication_key) do nothing
            """,receipt,target.workspace(),target.connection(),PROVIDER,account,key,event.kind.name(),
            valid?cipher.encrypt(recoveryPayload(raw)):null,valid?"PENDING":"QUARANTINED",problem,event.time)==1;
    }

    private static String recoveryPayload(JsonNode raw) {
        // Only references to ephemeral content may be retained, even in encrypted recovery items.
        var message=raw.path("message");
        if (message.path("reply_to").path("story") instanceof com.fasterxml.jackson.databind.node.ObjectNode story)
            story.retain("id");
        for (var part:message.path("attachments")) {
            if (Set.of("story_mention","ig_story","story_reply","ig_post","ig_reel","reel","share")
                    .contains(part.path("type").asText("").toLowerCase(Locale.ROOT))
                    && part.path("payload") instanceof com.fasterxml.jackson.databind.node.ObjectNode payload)
                payload.retain("id","attachment_id","media_id","ig_post_media_id","reel_video_id","expires_at");
        }
        return raw.toString();
    }

    private record Source(String account,Instant received) {}

    boolean process(UUID wid,UUID connection,UUID item,Map<String,Object> envelope) {
        var rows=db.query("""
            select c.external_asset_id,r.received_at from webhook_item i
            join integration_connection c on c.workspace_id=i.workspace_id and c.id=i.connection_id
            join webhook_receipt r on r.id=i.receipt_id and r.app_environment=c.app_environment
            where i.id=? and i.workspace_id=? and i.connection_id=? and i.provider='INSTAGRAM'
                and c.provider=i.provider and c.external_asset_id=i.external_asset_id and c.enabled
                and c.webhook_subscribed and c.verified_at is not null and c.meta_app_id=? and c.app_environment=?
            """,(r,n)->new Source(r.getString(1),r.getTimestamp(2).toInstant()),item,wid,connection,appId,environment);
        if (rows.size()!=1 || !envelope.containsKey("event")) return false;
        Source source=rows.getFirst();
        JsonNode raw;
        try { raw=json.readTree(cipher.decrypt((String)envelope.get("event"))); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("Invalid stored Instagram event."); }
        var event=parse(source.account,raw);
        if (event.problem!=null) return false;
        String participant=event.participant;
        Instant time=event.time.toInstant();
        ConversationInitiationService.lockIdentity(db,connection,participant);
        switch (event.kind) {
            case READ -> outbound.handleReceipt(wid,connection,participant,raw,time);
            case EDIT,DELETE,REACTION -> updates.record(wid,connection,participant,event.mid,event.kind,raw,event.time);
            case ECHO,MESSAGE,POSTBACK,REFERRAL -> {
                if (event.kind!=Kind.ECHO || !outbound.reconcileEcho(wid,connection,participant,raw,time)) {
                    intake.instagram(wid,connection,source.account,participant,
                        MessengerWebhookService.Kind.valueOf(event.kind.name()),raw,time,source.received);
                    if (!event.mid.isBlank()) updates.apply(wid,connection,participant,event.mid);
                }
            }
            default -> { return false; }
        }
        // Successful recovery no longer needs a second copy of private content or signed CDN links.
        db.update("update webhook_item set item_payload=item_payload-'event' where id=? and workspace_id=?",item,wid);
        return true;
    }

    private static OffsetDateTime timestamp(JsonNode value) {
        try {
            var time=Instant.ofEpochMilli(Long.parseLong(value.asText())).atOffset(ZoneOffset.UTC);
            return time.getYear()>=1970 && time.getYear()<=9999 ? time : null;
        } catch (RuntimeException invalid) { return null; }
    }
}
