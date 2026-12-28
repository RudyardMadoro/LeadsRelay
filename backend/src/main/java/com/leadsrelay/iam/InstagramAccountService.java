package com.leadsrelay.iam;

import static com.leadsrelay.iam.InstagramAccountClient.REQUIRED;
import com.leadsrelay.iam.FacebookPageGraph.Failure;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class InstagramAccountService {
    private final JdbcTemplate db;
    private final FacebookAuthorization authorization;
    private final IamService iam;
    private final InstagramAccountClient graph;
    private final CredentialCipher cipher;
    private final MessengerDownload download;
    private final String appEnvironment;
    private final String appId;
    private final String apiVersion;
    private final boolean productionApproved;

    InstagramAccountService(JdbcTemplate db,IamService iam,InstagramAccountClient graph,CredentialCipher cipher,
            MessengerDownload download,@Value("${app.meta-app-environment}") String appEnvironment,
            @Value("${app.meta-app-id}") String appId,@Value("${app.meta-api-version}") String apiVersion,
            @Value("${app.instagram-production-approved:false}") boolean productionApproved) {
        this.db=db;
        this.iam=iam;
        this.graph=graph;
        this.cipher=cipher;
        this.download=download;
        this.appEnvironment=appEnvironment;
        this.appId=appId;
        this.apiVersion=apiVersion;
        this.productionApproved=productionApproved;
        this.authorization=new FacebookAuthorization(db,iam,cipher,graph,FacebookLoginClient.Capability.INSTAGRAM,()->requireConfiguration(false));
    }

    @Transactional
    String authorize(String session,UUID wid) { return authorization.authorize(session,wid); }

    String callback(String session,String state,String code,String error) {
        return authorization.callback(session,state,code,error);
    }

    @Scheduled(fixedDelay=600000)
    void removeExpiredGrants() { authorization.removeExpiredGrants(); }

    List<InstagramAccountClient.Available> available(String session, UUID wid) {
        UUID actor = iam.requireAdmin(session,wid);
        return discover(session,wid,actor,false).values().stream().map(InstagramAccountClient.Candidate::account).toList();
    }

    private Map<String,InstagramAccountClient.Candidate> discover(String session, UUID wid, UUID actor, boolean consume) {
        try { return graph.discover(authorization.grant(session,wid,actor,consume)); }
        catch (Failure failure) { throw api(failure); }
    }

    @Transactional
    List<Account> connect(String session, UUID wid, List<String> accountIds, String environment) {
        UUID actor = iam.requireAdmin(session,wid);
        if (accountIds==null || accountIds.isEmpty() || accountIds.size()>50 ||
                !("SANDBOX".equals(environment) || "PRODUCTION".equals(environment)))
            throw bad("Select Instagram accounts and a valid environment.");
        requireConfiguration("PRODUCTION".equals(environment));
        // Only accept account IDs. Rediscover each linked Page, credential and profile on the server.
        var candidates = discover(session,wid,actor,true);
        var selected = new TreeSet<>(accountIds);
        if (!candidates.keySet().containsAll(selected))
            throw new ApiException(HttpStatus.FORBIDDEN,"ACCOUNT_UNAVAILABLE",
                "Select a professional Instagram account with access to its linked Facebook Page.");
        // Reserve both assets before any subscription write, always in a stable order.
        selected.stream().map(id->candidates.get(id).account().pageId()).distinct().sorted()
            .forEach(page->FacebookPageService.lockAsset(db,wid,page));
        for (String id : selected) lockAsset(wid,id);
        var connected = new ArrayList<Account>();
        for (String id : selected) {
            var candidate = candidates.get(id);
            var selectedAccount = candidate.account();
            InstagramAccountClient.Verification proof;
            try { proof = graph.verify(id,selectedAccount.pageId(),candidate.token(),true); }
            catch (Failure failure) { throw api(failure); }
            UUID connection = db.query("""
                select id from integration_connection where workspace_id=? and provider='INSTAGRAM'
                    and external_asset_id=? for update
                """,(r,n)->r.getObject(1,UUID.class),wid,id).stream().findFirst().orElse(null);
            boolean reconnect = connection!=null;
            if (!reconnect) {
                connection = UUID.randomUUID();
                db.update("""
                    insert into integration_connection(id,workspace_id,provider,app_environment,environment,external_asset_id,
                        linked_page_id,display_name,enabled,verification_state,secret_ciphertext)
                    values(?,?,'INSTAGRAM',?,?::integration_environment,?,?,?,false,'PENDING','')
                    """,connection,wid,appEnvironment,environment,id,selectedAccount.pageId(),selectedAccount.name());
            }
            MetaGraphClient.Media picture = null;
            if (candidate.pictureSource()!=null) {
                try { picture = download.download(candidate.pictureSource(),"PROFILE"); }
                catch (MetaGraphClient.GraphFailure ignored) { /* Optional signed CDN image. */ }
            }
            db.update("""
                update integration_connection set secret_ciphertext=?,facebook_authorized_by=?,connected_at=clock_timestamp(),
                    environment=?::integration_environment,meta_app_id=?,app_environment=?,display_name=?,
                    instagram_username=?,instagram_account_type=?,linked_page_id=?,page_picture=?,page_picture_mime=?
                where workspace_id=? and id=? and provider='INSTAGRAM'
                """,cipher.encrypt(candidate.token()),actor,environment,appId,appEnvironment,selectedAccount.name(),
                selectedAccount.username(),selectedAccount.accountType(),selectedAccount.pageId(),
                picture==null?null:picture.bytes(),picture==null?null:picture.contentType(),wid,connection);
            verified(wid,connection,environment,proof);
            iam.audit(wid,actor,reconnect?"INSTAGRAM_ACCOUNT_REAUTHORIZED":"INSTAGRAM_ACCOUNT_CONNECTED",
                "integration_connection",connection,Map.of("accountId",id,"pageId",selectedAccount.pageId(),
                    "environment",environment,"appId",appId),null);
            connected.add(account(wid,connection));
        }
        return connected;
    }

    private void lockAsset(UUID wid, String accountId) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>) rs -> null, "instagram-account:"+accountId);
        if (db.queryForObject("""
            select exists(select 1 from integration_connection where provider='INSTAGRAM'
                and external_asset_id=? and workspace_id<>?)
            """,Boolean.class,accountId,wid))
            throw new ApiException(HttpStatus.CONFLICT,"ACCOUNT_UNAVAILABLE",
                "This Instagram account cannot be registered here.");
    }

    private void verified(UUID wid, UUID id, String environment, InstagramAccountClient.Verification proof) {
        boolean production = "PRODUCTION".equals(environment) && productionApproved && graph.remoteEndpoint();
        db.update("""
            update integration_connection set enabled=true,linked_page_name=?,verification_state='VERIFIED',api_version=?,
                test_ready=true,production_ready=?,webhook_subscribed=true,webhook_fields=?,required_permissions=?,
                verified_at=clock_timestamp(),token_expires_at=?,latest_error=null,updated_at=clock_timestamp()
            where workspace_id=? and id=? and provider='INSTAGRAM'
            """,proof.pageName(),apiVersion,production,proof.fields().toArray(String[]::new),
            proof.tokenInfo().permissions().toArray(String[]::new),proof.tokenInfo().expiresAt(),wid,id);
    }

    @Transactional
    Account verify(String session,UUID wid,UUID id) {
        UUID actor=iam.requireAdmin(session,wid);
        var current=lockAccount(wid,id);
        if (!current.enabled()) throw bad("Reconnect the Instagram account before verifying.");
        requireConfiguration("PRODUCTION".equals(current.environment()));
        try {
            var token=stored(wid,id,false);
            var proof=graph.verify(current.accountId(),current.pageId(),token,false);
            verified(wid,id,current.environment(),proof);
            iam.audit(wid,actor,"INSTAGRAM_ACCOUNT_VERIFIED","integration_connection",id,Map.of(),null);
        } catch (Failure failure) {
            recordFailure(wid,id,failure.category);
        }
        return account(wid,id);
    }

    @Transactional
    Account disconnect(String session,UUID wid,UUID id) {
        UUID actor=iam.requireAdmin(session,wid);
        lockAccount(wid,id);
        // The Page subscription is shared with Messenger and Lead Ads. Preserve their grants and all history.
        db.update("""
            update integration_connection set enabled=false,verification_state='DISCONNECTED',
                test_ready=false,production_ready=false,webhook_subscribed=false,secret_ciphertext='',
                token_expires_at=null,webhook_fields='{}',required_permissions='{}',latest_error=null,
                page_picture=null,page_picture_mime=null,updated_at=clock_timestamp()
            where workspace_id=? and id=? and provider='INSTAGRAM'
            """,wid,id);
        iam.audit(wid,actor,"INSTAGRAM_ACCOUNT_DISCONNECTED","integration_connection",id,Map.of(),null);
        return account(wid,id);
    }

    String credential(UUID wid,UUID id) { return stored(wid,id,true); }

    private String stored(UUID wid,UUID id,boolean ready) {
        String encrypted=db.query("""
            select secret_ciphertext from integration_connection where workspace_id=? and id=?
                and provider='INSTAGRAM' and enabled and app_environment=? and meta_app_id=?
                and (token_expires_at is null or token_expires_at>clock_timestamp())
                and (not ? or (test_ready and verified_at is not null and verification_state='VERIFIED'
                    and api_version=? and webhook_subscribed and required_permissions @> ?::text[]
                    and (environment='SANDBOX' or (environment='PRODUCTION' and production_ready and ?))))
            """,(r,n)->r.getString(1),wid,id,appEnvironment,appId,ready,apiVersion,REQUIRED.toArray(String[]::new),
            productionApproved).stream().findFirst().orElse(null);
        if (encrypted!=null && !appId.isBlank()) {
            try { return cipher.decrypt(encrypted); }
            catch (IllegalStateException invalid) { /* Require fresh authorisation after a key change. */ }
        }
        throw new Failure("CREDENTIAL","Reauthorise this Instagram account.",false,0);
    }

    void recordFailure(UUID wid,UUID id,String category) {
        String state=switch(category) {
            case "PERMISSION" -> "PERMISSION_MISSING";
            case "CREDENTIAL" -> "REAUTHORIZATION_REQUIRED";
            case "SUBSCRIPTION","CONFIGURATION" -> "CONFIGURATION_INCOMPLETE";
            default -> "DEGRADED";
        };
        boolean throttled="RATE_LIMIT".equals(category);
        String reason=diagnostic(category);
        db.update("""
            update integration_connection set latest_error=?,last_failure_at=clock_timestamp(),updated_at=clock_timestamp(),
                verification_state=case when ? then verification_state else ? end,
                test_ready=test_ready and ?,production_ready=production_ready and ?,
                webhook_subscribed=webhook_subscribed and ?
            where workspace_id=? and id=? and provider='INSTAGRAM' and enabled
            """,reason,throttled,state,throttled,throttled,!"SUBSCRIPTION".equals(category),wid,id);
        iam.audit(wid,null,"INSTAGRAM_ACCOUNT_FAILURE","integration_connection",id,Map.of("category",category),reason);
    }

    private void requireConfiguration(boolean production) {
        if (!graph.configured()) throw bad("Configure the Meta app, webhook verification token and HTTPS Instagram redirect URI.");
        if ((production || graph.remoteEndpoint()) && !cipher.hasProductionKey())
            throw bad("Configure a private CREDENTIAL_ENCRYPTION_KEY with at least 32 characters.");
        if (production && (!productionApproved || !graph.remoteEndpoint()))
            throw bad("Production requires verified Meta access and operator approval. Use Sandbox for testing.");
    }

    private static String diagnostic(String category) {
        return switch(category) {
            case "CREDENTIAL" -> "Instagram account authorisation has expired or was revoked. Authorise again.";
            case "PERMISSION" -> "Grant the required Instagram and linked Page permissions, then reauthorise.";
            case "RATE_LIMIT" -> "Facebook rate limit reached. Wait before retrying.";
            case "SUBSCRIPTION" -> "Check the app's Instagram callback, dashboard fields and linked Page subscription, then reconnect.";
            case "CONFIGURATION" -> "Check the Meta application configuration and authorise again.";
            default -> "Meta could not verify Instagram access. Retry verification or reauthorise.";
        };
    }
    private static ApiException api(Failure failure) {
        return new ApiException(failure.retry?HttpStatus.SERVICE_UNAVAILABLE:HttpStatus.UNPROCESSABLE_ENTITY,
            failure.category,diagnostic(failure.category));
    }
    private static ApiException bad(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message);
    }
    private static ApiException hidden() {
        return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");
    }

    record Account(UUID id,String accountId,String username,String name,String accountType,String pageId,String pageName,
                String pictureUrl,String environment,String verificationState,
                boolean enabled,boolean webhookSubscribed,List<String> permissions,List<String> webhookFields,
                boolean testReady,boolean productionReady,String apiVersion,String appId,String connectedBy,
                OffsetDateTime connectedAt,OffsetDateTime verifiedAt,OffsetDateTime tokenExpiresAt,
                OffsetDateTime lastReceiptAt,OffsetDateTime lastSuccessAt,OffsetDateTime lastOutboundAt,
                String latestError,OffsetDateTime lastFailureAt,long eventCount,long processedCount,long duplicateCount,
                long retryCount,long quarantineCount,long outboundCount,long failedOutboundCount,long uncertainCount,
                long unsupportedCount,long mediaFailureCount) {}

    private static final String ACCOUNT_SQL="""
        select c.id,c.workspace_id,c.external_asset_id,c.display_name,c.page_picture_mime,c.environment,
            c.instagram_username,c.instagram_account_type,c.linked_page_id,c.linked_page_name,
            c.verification_state,c.enabled,c.webhook_subscribed,c.required_permissions,c.webhook_fields,
            c.test_ready,c.production_ready,c.api_version,c.meta_app_id,c.app_environment,c.connected_at,
            c.verified_at,c.token_expires_at,c.last_receipt_at,c.last_success_at,c.last_outbound_at,
            c.latest_error,c.last_failure_at,c.duplicate_count,u.display_name as actor,events.*,sends.*,media.*
        from integration_connection c
        left join app_user u on u.id=c.facebook_authorized_by
        cross join lateral (
            select count(*) event_count,count(*) filter(where state='COMPLETED') processed_count,
                count(*) filter(where state='RETRY_SCHEDULED') retry_count,count(*) filter(where state='QUARANTINED') quarantine_count,
                count(*) filter(where item_payload->>'type'='UNSUPPORTED') unsupported_count
            from webhook_item where workspace_id=c.workspace_id and connection_id=c.id
        ) events
        cross join lateral (
            select count(*) outbound_count,count(*) filter(where state in ('FAILED','BLOCKED')) failed_count,
                count(*) filter(where state='UNCERTAIN') uncertain_count
            from outbound_send where workspace_id=c.workspace_id and connection_id=c.id
        ) sends
        cross join lateral (
            select count(*) media_failure_count from private_attachment
            where workspace_id=c.workspace_id and connection_id=c.id and state in ('UNAVAILABLE','RETRIEVAL_FAILED','EXPIRED')
        ) media
        where c.workspace_id=? and c.provider='INSTAGRAM'
        """;

    List<Account> accounts(String session,UUID wid) {
        iam.requireAdmin(session,wid);
        return db.query(ACCOUNT_SQL+" order by c.display_name,c.id",this::account,wid);
    }

    private Account lockAccount(UUID wid,UUID id) {
        return db.query(ACCOUNT_SQL+" and c.id=? for update of c",this::account,wid,id).stream().findFirst()
            .orElseThrow(InstagramAccountService::hidden);
    }

    private Account account(UUID wid,UUID id) {
        return db.query(ACCOUNT_SQL+" and c.id=?",this::account,wid,id).stream().findFirst().orElseThrow(InstagramAccountService::hidden);
    }

    private Account account(ResultSet r,int ignored) throws SQLException {
        String state=r.getString("verification_state"), error=r.getString("latest_error"), env=r.getString("environment");
        boolean enabled=r.getBoolean("enabled"),subscribed=r.getBoolean("webhook_subscribed");
        var expires=r.getObject("token_expires_at",OffsetDateTime.class);
        var permissions=Arrays.asList((String[])r.getArray("required_permissions").getArray());
        if (enabled && "VERIFIED".equals(state)) {
            if (expires!=null && !expires.isAfter(OffsetDateTime.now())) {
                state="REAUTHORIZATION_REQUIRED";
                error=diagnostic("CREDENTIAL");
            } else if (!permissions.containsAll(REQUIRED)) {
                state="PERMISSION_MISSING";
                error=diagnostic("PERMISSION");
            } else if (!apiVersion.equals(r.getString("api_version")) || !appId.equals(r.getString("meta_app_id"))
                    || !appEnvironment.equals(r.getString("app_environment")) || !subscribed
                    || !r.getBoolean("test_ready") || r.getObject("verified_at")==null
                    || ("PRODUCTION".equals(env) && (!productionApproved || !r.getBoolean("production_ready")))) {
                state="CONFIGURATION_INCOMPLETE";
                error=diagnostic("CONFIGURATION");
            }
        }
        boolean ready=enabled && "VERIFIED".equals(state);
        UUID id=r.getObject("id",UUID.class);
        String picture=r.getString("page_picture_mime")==null?null:
            "/api/workspaces/"+r.getObject("workspace_id")+"/integrations/instagram/accounts/"+id+"/picture";
        return new Account(id,r.getString("external_asset_id"),r.getString("instagram_username"),r.getString("display_name"),
            r.getString("instagram_account_type"),r.getString("linked_page_id"),r.getString("linked_page_name"),
            picture,env,state,enabled,subscribed,
            permissions,Arrays.asList((String[])r.getArray("webhook_fields").getArray()),ready,ready&&r.getBoolean("production_ready"),
            r.getString("api_version"),r.getString("meta_app_id"),r.getString("actor"),r.getObject("connected_at",OffsetDateTime.class),
            r.getObject("verified_at",OffsetDateTime.class),expires,r.getObject("last_receipt_at",OffsetDateTime.class),
            r.getObject("last_success_at",OffsetDateTime.class),r.getObject("last_outbound_at",OffsetDateTime.class),
            error,r.getObject("last_failure_at",OffsetDateTime.class),r.getLong("event_count"),r.getLong("processed_count"),
            r.getLong("duplicate_count"),r.getLong("retry_count"),r.getLong("quarantine_count"),r.getLong("outbound_count"),
            r.getLong("failed_count"),r.getLong("uncertain_count"),r.getLong("unsupported_count"),r.getLong("media_failure_count"));
    }

    ResponseEntity<byte[]> picture(String session,UUID wid,UUID id) {
        iam.requireAdmin(session,wid);
        return db.query("""
            select page_picture,page_picture_mime from integration_connection
            where workspace_id=? and id=? and provider='INSTAGRAM' and enabled and page_picture is not null
            """,(r,n)->ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(r.getString(2))).body(r.getBytes(1)),wid,id)
            .stream().findFirst().orElseThrow(InstagramAccountService::hidden);
    }
}
