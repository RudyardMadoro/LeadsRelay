package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class FacebookWebhookService {
    static final String PROVIDER = "FACEBOOK_LEAD_ADS";
    static final int MAX_BATCH_BYTES = 2*1024*1024;
    private final MessengerWebhookService messenger;
    private final MetaWebhookAuth auth;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final FacebookSubmissionService submissions;
    private final FacebookLeadAdsClient graph;
    private final FacebookPageService pages;
    private final MeterRegistry metrics;
    private final String appEnvironment;

    FacebookWebhookService(MessengerWebhookService messenger, MetaWebhookAuth auth, ObjectMapper json, JdbcTemplate db, TransactionTemplate tx,
            FacebookSubmissionService submissions, FacebookLeadAdsClient graph, FacebookPageService pages,
            MeterRegistry metrics, @Value("${app.meta-app-environment:primary}") String appEnvironment) {
        this.messenger=messenger;
        this.auth=auth;
        this.json=json;
        this.db=db;
        this.tx=tx;
        this.submissions=submissions;
        this.graph=graph;
        this.pages=pages;
        this.metrics=metrics;
        this.appEnvironment=appEnvironment;
    }
    record Receipt(UUID receiptId,int accepted,int deduplicated,int ignored) {}
    record Route(UUID connection,UUID workspace) {}
    record Notice(Map<String,Object> fields, String page, String lead, OffsetDateTime occurred, String invalid) {}

    Receipt receive(String signature,byte[] raw) {
        if (raw.length>MAX_BATCH_BYTES) throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE,"PAYLOAD_TOO_LARGE","Webhook batch exceeds the size limit.");
        auth.authenticate(signature,raw);
        JsonNode envelope;
        try { envelope=json.readTree(raw); }
        catch (java.io.IOException invalid) { throw bad("Malformed webhook payload."); }
        if (envelope==null || !"page".equals(envelope.path("object").asText()) || !envelope.path("entry").isArray())
            throw bad("Expected a Facebook Page webhook batch.");
        try {
            var result=tx.execute(s -> store(envelope,raw));
            return result;
        } catch (DataAccessException unavailable) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"DURABLE_STORAGE_FAILED","Webhook could not be stored. Retry delivery.");
        }
    }

    private Receipt store(JsonNode envelope,byte[] raw) {
        UUID receipt=UUID.randomUUID();
        // Keep only the signed batch hash here. Each capability stores its own routed items.
        int messages=0, messageDuplicates=0;
        db.update("""
            insert into webhook_receipt(id,provider,app_environment,payload,payload_sha256)
            values(?,?,?,jsonb_build_object('object','page','entries',?::int),?)
            """,receipt,PROVIDER,appEnvironment,envelope.path("entry").size(),digest(raw));
        int accepted=0, duplicates=0, ignored=0;
        for (JsonNode entry : envelope.path("entry")) {
            if (entry.path("messaging").isArray()) {
                var batch=messenger.store(receipt,entry,appEnvironment);
                messages+=batch.accepted();
                messageDuplicates+=batch.duplicates();
            }
            for (JsonNode change : entry.path("changes")) {
                if (!"leadgen".equals(change.path("field").asText())) { ignored++; continue; }
                Notice notice=notice(entry,change.path("value"));
                List<Route> routes=notice.page()==null?List.of():db.query("""
                    select id,workspace_id from integration_connection where provider=? and app_environment=?
                     and external_asset_id=? and enabled and verified_at is not null
                    """,(r,n)->new Route(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),PROVIDER,appEnvironment,notice.page());
                String failure=notice.invalid();
                if (routes.size()!=1) failure="Unknown, disconnected or ambiguous Page mapping.";
                Route route=routes.size()==1 && notice.invalid()==null ? routes.getFirst() : new Route(null,null);
                String identity=failure==null
                        ? encode(List.of(route.workspace(),notice.page(),notice.lead()))
                        : encode(List.of("unrouted",appEnvironment,entry.path("id"),change.path("value")));
                UUID item=UUID.randomUUID();
                int inserted=db.update("""
                    insert into webhook_item(id,receipt_id,connection_id,workspace_id,provider,external_asset_id,deduplication_key,
                        item_payload,state,failure_reason,provider_occurred_at)
                    values(?,?,?,?,?,?,?,?::jsonb,?::integration_state,?,?) on conflict(provider,deduplication_key) do nothing
                    """,item,receipt,route.connection(),route.workspace(),PROVIDER,notice.page(),
                        digest(identity.getBytes(StandardCharsets.UTF_8)),encode(notice.fields()),
                        failure==null?"PENDING":"QUARANTINED",failure,notice.occurred());
                if (inserted==0) { duplicates++; continue; }
                accepted++;
                if (failure==null) {
                    submissions.receive(item,route.workspace(),route.connection(),notice.fields());
                    db.update("update integration_connection set last_receipt_at=current_timestamp where id=?",route.connection());
                }
            }
        }
        metrics.counter("facebook.leadads.notifications","outcome","received").increment(accepted);
        metrics.counter("facebook.leadads.notifications","outcome","duplicate").increment(duplicates);
        metrics.counter("facebook.messenger.notifications","outcome","received").increment(messages);
        metrics.counter("facebook.messenger.notifications","outcome","duplicate").increment(messageDuplicates);
        return new Receipt(receipt,accepted+messages,duplicates+messageDuplicates,ignored);
    }

    static Notice notice(JsonNode entry,JsonNode value) {
        String page=id(entry.path("id")), claimed=id(value.path("page_id")), lead=id(value.path("leadgen_id"));
        String invalid=null;
        if (page==null || lead==null) invalid="Missing or invalid Page or submission ID.";
        if (value.hasNonNull("page_id") && !Objects.equals(page,claimed)) invalid="Page identifiers disagree.";
        var fields=new LinkedHashMap<String,Object>();
        if (page!=null) fields.put("page_id",page);
        if (lead!=null) fields.put("leadgen_id",lead);
        for (String key : List.of("form_id","ad_id","adgroup_id","adset_id","campaign_id")) {
            String identifier=id(value.path(key));
            if (identifier!=null) fields.put(key,identifier);
        }
        for (String key : List.of("campaign_name","adset_name","ad_name","platform","placement")) {
            JsonNode text=value.path(key);
            if (text.isTextual() && !text.asText().isBlank() && FacebookAnswers.valid(text.asText(),500))
                fields.put(key,text.asText());
        }
        if (value.path("is_organic").isBoolean()) fields.put("is_organic",value.get("is_organic").booleanValue());
        OffsetDateTime occurred=epoch(value.path("created_time"));
        if (occurred!=null) fields.put("created_time",Long.toString(occurred.toEpochSecond()));
        if (occurred==null) occurred=epoch(entry.path("time"));
        return new Notice(fields,page,lead,occurred,invalid);
    }
    static String id(JsonNode node) {
        if (!node.isTextual() && !node.isIntegralNumber()) return null;
        String value=node.asText();
        return value.matches("[a-zA-Z0-9_-]{1,255}")?value:null;
    }
    private static OffsetDateTime epoch(JsonNode node) {
        try {
            OffsetDateTime at=Instant.ofEpochSecond(Long.parseLong(node.asText())).atOffset(ZoneOffset.UTC);
            return at.getYear()>=1970 && at.getYear()<=9999?at:null;
        } catch (DateTimeException|NumberFormatException invalid) { return null; }
    }

    /** Runs under the shared worker's webhook_item row lock. A false result commits retrieval before mapping. */
    boolean process(UUID wid, UUID connection, UUID item, Map<String,Object> notification) {
        pages.claimForProcessing(wid,connection);
        if (submissions.needsRetrieval(wid,item)) {
            submissions.retrievalAttempt(wid,item);
            long started=System.nanoTime();
            try {
                var result=graph.retrieve((String)notification.get("leadgen_id"),pages.credential(wid,connection));
                String form=Objects.toString(result.get("form_id"),null);
                if (notification.containsKey("form_id") && form!=null && !form.equals(notification.get("form_id")))
                    throw new FacebookLeadAdsClient.Failure("INVALID_RESPONSE","Retrieved form ID differs from the notification.",false,0);
                submissions.retrieved(wid,item,result);
                metrics.counter("facebook.leadads.retrieval","outcome","success").increment();
            } finally {
                metrics.timer("facebook.leadads.retrieval.duration").record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
            }
            db.update("update webhook_item set state='PENDING',attempt_count=0,processing_started_at=null,next_attempt_at=current_timestamp where id=?",item);
            return false;
        }
        submissions.process(wid,item);
        return true;
    }

    void rolledBackAttempt(UUID wid, UUID item) { submissions.rolledBackAttempt(wid,item); }

    void failed(UUID wid,UUID connection,UUID item,FacebookLeadAdsClient.Failure failure,boolean retry) {
        pages.recordFailure(wid,connection,failure,true);
        boolean exhausted=failure.retry && !retry;
        String category=exhausted?"RETRY_EXHAUSTED":failure.category;
        String reason=(exhausted?"Automatic retries exhausted. ":"")+failure.getMessage();
        if (failure.providerReference!=null) {
            db.update("""
                    update webhook_item set item_payload=jsonb_set(item_payload,'{providerErrorReference}',to_jsonb(?::text))
                    where workspace_id=? and id=?
                    """,failure.providerReference,wid,item);
            reason += " (Meta "+failure.providerReference+")";
        }
        submissions.failed(wid,item,category,reason,retry);
        metrics.counter("facebook.leadads.failures","category",failure.category,"outcome",exhausted?"exhausted":retry?"retry":"review").increment();
    }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot encode webhook identifiers."); }
    }
    static String digest(byte[] raw) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_WEBHOOK",message); }
}
