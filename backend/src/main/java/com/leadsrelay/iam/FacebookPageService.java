package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class FacebookPageService {
    private final JdbcTemplate db;
    private final IamService iam;
    private final FacebookLeadAdsClient graph;
    private final CredentialCipher cipher;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final String appEnvironment;
    private final JsonNode provisioned;

    FacebookPageService(JdbcTemplate db, IamService iam, FacebookLeadAdsClient graph, CredentialCipher cipher,
            ObjectMapper json, TransactionTemplate tx, @Value("${app.meta-app-environment:primary}") String appEnvironment,
            @Value("${app.facebook-page-credentials:}") String provisioned) {
        this.db = db;
        this.iam = iam;
        this.graph = graph;
        this.cipher = cipher;
        this.json = json;
        this.tx = tx;
        this.appEnvironment = appEnvironment;
        try { this.provisioned = provisioned.isBlank() ? json.createObjectNode() : json.readTree(provisioned); }
        catch (JsonProcessingException invalid) { throw new IllegalArgumentException("Invalid server Facebook Page credential configuration."); }
    }

    record Page(UUID id, String pageId, String name, String environment, boolean enabled, String verificationState,
            boolean webhookSubscribed, List<String> permissions, boolean testReady, boolean productionReady, String apiVersion,
            OffsetDateTime lastReceiptAt, OffsetDateTime lastSuccessAt, String latestError, OffsetDateTime lastFailureAt,
            OffsetDateTime verifiedAt, String lastFailureReason) {}
    record Form(UUID id, UUID pageConnectionId, String externalFormId, String name, List<FacebookLeadAdsClient.Question> questions,
            boolean enabled, String providerStatus, boolean available, OffsetDateTime updatedAt, long submissionCount,
            long failedCount, OffsetDateTime lastSubmissionAt, String mappingStatus) {}
    private static final String PAGE_QUERY = """
        select c.*,(select a.reason from audit_event a where a.workspace_id=c.workspace_id and a.entity_id=c.id
                   and a.action='FACEBOOK_PAGE_FAILURE' order by a.occurred_at desc,a.id desc limit 1) as last_failure_reason
        from integration_connection c where workspace_id=? and provider='FACEBOOK_LEAD_ADS'
        """;
    private static final String FORM_QUERY = """
        select f.*, s.total, s.failed, s.latest,
               case when v.id is null then 'UNCONFIGURED' when v.question_snapshot=f.questions then 'ACTIVE'
                    else 'NEEDS_REVIEW' end as mapping_status
          from facebook_instant_form f
          left join facebook_form_mapping_version v on v.id=f.active_mapping_id and v.workspace_id=f.workspace_id
          cross join lateral (
              select count(*) as total, count(*) filter(where status in ('REVIEW_REQUIRED','FAILED','RETRY_SCHEDULED')) as failed,
                     max(received_at) as latest from facebook_lead_submission
               where workspace_id=f.workspace_id and connection_id=f.connection_id and external_form_id=f.external_form_id
          ) s where f.workspace_id=?
        """;

    List<Page> pages(String token, UUID wid) {
        admin(token, wid);
        return db.query(PAGE_QUERY + " order by display_name,id", this::page, wid);
    }

    List<Map<String,String>> available(String token, UUID wid) {
        admin(token, wid);
        List<Map<String,String>> items = new ArrayList<>();
        provisioned.path(wid.toString()).fields().forEachRemaining(entry ->
            items.add(Map.of("pageId",entry.getKey(),"name",entry.getValue().path("name").asText(entry.getKey()))));
        return items;
    }

    Page connect(String token, UUID wid, String pageId, String supplied, String environment) {
        UUID actor = admin(token, wid);
        if (environment == null || !Set.of("SANDBOX","PRODUCTION").contains(environment)) throw bad("Select a valid environment.");
        requireEncryption(environment);
        String credential = replacement(wid, pageId, supplied);
        try {
            return tx.execute(s -> {
                // Reserve the Page across tenants before any external subscription mutation.
                lockAsset(db,wid,pageId);
                if (db.queryForObject("select exists(select 1 from integration_connection where provider='FACEBOOK_LEAD_ADS' and external_asset_id=?)", Boolean.class, pageId))
                    throw new ApiException(HttpStatus.CONFLICT,"PAGE_UNAVAILABLE","This Page is already registered. Use its reconnect action.");
                var verification = graph.verify(pageId, credential, true);
                UUID id = UUID.randomUUID();
                db.update("""
                    insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,
                        display_name,secret_ciphertext,facebook_authorized_by,required_permissions,webhook_subscribed,
                        test_ready,production_ready,verified_at,api_version,verification_state)
                    values(?,?,'FACEBOOK_LEAD_ADS',?,?::integration_environment,?,?,?,?,?,true,?,false,current_timestamp,?,?)
                    """, id,wid,appEnvironment,environment,pageId,verification.name(),cipher.encrypt(credential),actor,
                        verification.permissions().toArray(String[]::new),verification.leadAccessVerified(),graph.version(),
                        verification.leadAccessVerified()?"VERIFIED":"AWAITING_FORM");
                iam.audit(wid,actor,"FACEBOOK_PAGE_CONNECTED","integration_connection",id,Map.of("pageId",pageId),null);
                return page(wid,id);
            });
        } catch (FacebookLeadAdsClient.Failure failure) { throw apiFailure(failure); }
    }

    Page verify(String token, UUID wid, UUID id, String supplied, boolean reconnect) {
        UUID actor = admin(token, wid);
        // Returning a provider failure from the transaction commits its redacted health evidence.
        var failure = tx.execute(s -> {
            Page page = lockPage(wid,id);
            requireEncryption(page.environment());
            if (!reconnect && !page.enabled()) throw bad("Reconnect this Page before verifying.");
            String tokenValue = reconnect ? replacement(wid,page.pageId(),supplied) : storedCredential(wid,id,false);
            try {
                if (reconnect) lockAsset(db,wid,page.pageId());
                var checked = graph.verify(page.pageId(),tokenValue,reconnect);
                db.update("""
                    update integration_connection set secret_ciphertext=?,display_name=?,required_permissions=?,webhook_subscribed=true,
                        test_ready=?,production_ready=false,verification_state=?,enabled=true,verified_at=current_timestamp,
                        facebook_authorized_by=case when ? then ? else facebook_authorized_by end,
                        api_version=?,latest_error=null,updated_at=current_timestamp where workspace_id=? and id=?
                    """, cipher.encrypt(tokenValue),checked.name(),checked.permissions().toArray(String[]::new),
                    checked.leadAccessVerified(),checked.leadAccessVerified()?"VERIFIED":"AWAITING_FORM",reconnect,actor,graph.version(),wid,id);
                iam.audit(wid,actor,reconnect?"FACEBOOK_PAGE_REAUTHORIZED":"FACEBOOK_PAGE_VERIFIED","integration_connection",id,Map.of(),null);
                return null;
            } catch (FacebookLeadAdsClient.Failure problem) {
                recordFailure(wid,id,problem,!reconnect);
                return problem;
            }
        });
        if (failure != null) throw apiFailure(failure);
        return page(wid,id);
    }

    @Transactional
    Page disable(String token, UUID wid, UUID id) {
        UUID actor=admin(token,wid);
        lockPage(wid,id);
        db.update("""
            update integration_connection set enabled=false,secret_ciphertext='',test_ready=false,production_ready=false,
              verification_state='DISABLED',updated_at=current_timestamp where workspace_id=? and id=?
            """,wid,id);
        iam.audit(wid,actor,"FACEBOOK_PAGE_DISABLED","integration_connection",id,Map.of(),null);
        return page(wid,id);
    }

    Map<String,Integer> sync(String token, UUID wid, UUID id) {
        UUID actor = admin(token,wid);
        record SyncResult(int count,FacebookLeadAdsClient.Failure failure) {}
        var result = tx.execute(s -> {
            Page page=lockPage(wid,id);
            try {
                List<FacebookLeadAdsClient.Form> forms=graph.forms(page.pageId(),storedCredential(wid,id,false));
                List<String> seen=new ArrayList<>();
                for (var form : forms) {
                    seen.add(form.id());
                    db.update("""
                        insert into facebook_instant_form(workspace_id,connection_id,external_form_id,name,provider_status,questions)
                        values(?,?,?,?,?,?::jsonb) on conflict(workspace_id,connection_id,external_form_id)
                        do update set name=excluded.name,provider_status=excluded.provider_status,questions=excluded.questions,
                            available=true,updated_at=current_timestamp
                        """,wid,id,form.id(),form.name(),form.status(),encode(form.questions()));
                }
                db.update("""
                    update facebook_instant_form set available=false, updated_at=current_timestamp
                     where workspace_id=? and connection_id=? and available and not (external_form_id=any(?::text[]))
                    """,wid,id,seen.toArray(String[]::new));
                iam.audit(wid,actor,"FACEBOOK_FORMS_SYNCED","integration_connection",id,Map.of("count",forms.size()),null);
                return new SyncResult(forms.size(),null);
            } catch (FacebookLeadAdsClient.Failure failure) {
                recordFailure(wid,id,failure,true);
                return new SyncResult(0,failure);
            }
        });
        if (result.failure()!=null) throw apiFailure(result.failure());
        return Map.of("count",result.count());
    }

    Map<String,Object> forms(String token, UUID wid, UUID id, String search, String status, int page, int size) {
        admin(token,wid);
        page(wid,id);
        String filter = " and f.connection_id=? and position(lower(?) in lower(f.name || ' ' || f.external_form_id))>0 and (?='' or f.provider_status=?)";
        int n = Math.clamp(size,1,100), p = Math.max(0,page);
        var items = db.query(FORM_QUERY + filter + " order by f.name,f.id limit ? offset ?",this::form,wid,id,search,status,status,n,(long)p*n);
        long total = db.queryForObject("select count(*) from facebook_instant_form f where f.workspace_id=?"+filter,Long.class,wid,id,search,status,status);
        return Map.of("items",items,"page",p,"size",n,"total",total);
    }

    Form details(String token, UUID wid, UUID id) {
        admin(token,wid);
        return db.query(FORM_QUERY+" and f.id=?",this::form,wid,id).stream().findFirst().orElseThrow(this::hidden);
    }

    @Transactional
    Form enable(String token, UUID wid, UUID id, boolean enabled) {
        UUID actor=admin(token,wid);
        if (db.update("update facebook_instant_form set enabled=?,updated_at=current_timestamp where workspace_id=? and id=? and (not ? or (available and provider_status<>'ARCHIVED'))",enabled,wid,id,enabled)==0) {
            details(token,wid,id);
            throw bad("Refresh this form and verify that it is available before enabling it.");
        }
        iam.audit(wid,actor,enabled?"FACEBOOK_FORM_ENABLED":"FACEBOOK_FORM_DISABLED","facebook_instant_form",id,Map.of("enabled",enabled),null);
        return details(token,wid,id);
    }

    String credential(UUID wid, UUID id) {
        return storedCredential(wid,id,true);
    }

    void claimForProcessing(UUID wid,UUID id) {
        // Share processing access across workers and serialize only configuration changes.
        // Webhook intake never needs this lock, including while a Graph call is in progress.
        db.query("select pg_advisory_xact_lock_shared(hashtextextended(?,0))",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, "facebook-config:"+id);
        if (!Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from integration_connection where workspace_id=? and id=? and enabled
              and provider='FACEBOOK_LEAD_ADS' and verified_at is not null)
            """,Boolean.class,wid,id)))
            throw new FacebookLeadAdsClient.Failure("DISABLED","Reconnect this Page before reprocessing.",false,0);
    }
    private String storedCredential(UUID wid, UUID id,boolean requireReady) {
        var stored = db.query("""
                select secret_ciphertext,environment::text from integration_connection where workspace_id=? and id=? and provider='FACEBOOK_LEAD_ADS'
                and enabled and (not ? or test_ready) and verified_at is not null
                """,(r,n)->new String[]{r.getString(1),r.getString(2)},wid,id,requireReady).stream().findFirst().orElseThrow(()->
                    new FacebookLeadAdsClient.Failure("CREDENTIAL","Reconnect and verify this Page before retrying.",false,0));
        if (requiresPrivateKey(stored[1]) && !cipher.hasProductionKey())
            throw new FacebookLeadAdsClient.Failure("CONFIGURATION","Configure a private server encryption key before using a Meta Page.",false,0);
        try { return cipher.decrypt(stored[0]); }
        catch (IllegalStateException e) { throw new FacebookLeadAdsClient.Failure("CREDENTIAL","Replace this Page credential and retry.",false,0); }
    }

    private void requireEncryption(String environment) {
        if (requiresPrivateKey(environment) && !cipher.hasProductionKey())
            throw bad("Configure a private CREDENTIAL_ENCRYPTION_KEY of at least 32 characters before connecting a Meta Page.");
    }
    private boolean requiresPrivateKey(String environment) { return "PRODUCTION".equals(environment) || graph.remoteEndpoint(); }

    void recordFailure(UUID wid, UUID id, FacebookLeadAdsClient.Failure failure, boolean currentCredential) {
        boolean invalid = currentCredential && (failure.authorization() || "SUBSCRIPTION".equals(failure.category));
        db.update("""
            update integration_connection set last_failure_at=current_timestamp,latest_error=?,
                verification_state=case when ? and enabled then 'ERROR' else verification_state end,
                test_ready=test_ready and not ?, production_ready=production_ready and not ?,
                webhook_subscribed=webhook_subscribed and not ? where id=? and workspace_id=? and provider='FACEBOOK_LEAD_ADS'
            """,failure.getMessage(),invalid,invalid,invalid,currentCredential && "SUBSCRIPTION".equals(failure.category),id,wid);
        iam.audit(wid,null,"FACEBOOK_PAGE_FAILURE","integration_connection",id,
                Map.of("category",failure.category),failure.getMessage());
    }

    private String replacement(UUID wid, String pageId, String supplied) {
        String credential = supplied == null ? provisioned.path(wid.toString()).path(pageId).path("accessToken").asText("") : supplied;
        if (credential.isBlank() || credential.length()>8192 || credential.chars().anyMatch(c->c<33 || c>126))
            throw bad("Configure a valid server-side credential for this workspace and Page.");
        return credential;
    }
    private Page page(UUID wid, UUID id) {
        return db.query(PAGE_QUERY+" and id=?",this::page,wid,id).stream().findFirst().orElseThrow(this::hidden);
    }
    static void lockAsset(JdbcTemplate db, UUID wid, String pageId) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, "facebook-page:" + pageId);
        if (db.queryForObject("select exists(select 1 from facebook_page_owner where page_id=? and workspace_id<>?)",
                Boolean.class,pageId,wid))
            throw new ApiException(HttpStatus.CONFLICT,"PAGE_UNAVAILABLE","This Facebook Page cannot be registered here.");
    }

    private Page lockPage(UUID wid, UUID id) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",
                (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, "facebook-config:"+id);
        return page(wid,id);
    }
    private Page page(ResultSet r,int n) throws SQLException {
        return new Page(r.getObject("id",UUID.class),r.getString("external_asset_id"),r.getString("display_name"),r.getString("environment"),
            r.getBoolean("enabled"),r.getString("verification_state"),r.getBoolean("webhook_subscribed"),
            Arrays.asList((String[])r.getArray("required_permissions").getArray()),r.getBoolean("test_ready"),r.getBoolean("production_ready"),
            r.getString("api_version"),time(r,"last_receipt_at"),time(r,"last_success_at"),r.getString("latest_error"),time(r,"last_failure_at"),time(r,"verified_at"),
            r.getString("last_failure_reason"));
    }
    private Form form(ResultSet r,int n) throws SQLException {
        try {
            return new Form(r.getObject("id",UUID.class),r.getObject("connection_id",UUID.class),r.getString("external_form_id"),
                r.getString("name"),json.readValue(r.getString("questions"),new TypeReference<>(){}),r.getBoolean("enabled"),
                r.getString("provider_status"),r.getBoolean("available"),time(r,"updated_at"),r.getLong("total"),r.getLong("failed"),
                time(r,"latest"),r.getString("mapping_status"));
        } catch (JsonProcessingException invalid) { throw new IllegalStateException("Stored questions are unreadable."); }
    }
    private OffsetDateTime time(ResultSet r,String field) throws SQLException { return r.getObject(field,OffsetDateTime.class); }
    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Form questions could not be encoded."); }
    }
    private UUID admin(String token,UUID wid) {
        return iam.requireAdmin(token,wid);
    }
    private ApiException apiFailure(FacebookLeadAdsClient.Failure e) {
        return new ApiException(e.retry ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.UNPROCESSABLE_ENTITY,e.category,e.getMessage());
    }
    private ApiException hidden() { return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found."); }
    private ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message); }
}
