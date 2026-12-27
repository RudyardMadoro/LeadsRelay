package com.leadsrelay.iam;

import static com.leadsrelay.iam.MessengerPageClient.REQUIRED;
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
class MessengerPageService {
    private final JdbcTemplate db;
    private final IamService iam;
    private final MessengerPageClient graph;
    private final CredentialCipher cipher;
    private final MessengerDownload download;
    private final String appEnvironment;
    private final String appId;
    private final String apiVersion;
    private final boolean productionApproved;

    MessengerPageService(JdbcTemplate db,IamService iam,MessengerPageClient graph,CredentialCipher cipher,
            MessengerDownload download,@Value("${app.meta-app-environment}") String appEnvironment,
            @Value("${app.meta-app-id}") String appId,@Value("${app.meta-api-version}") String apiVersion,
            @Value("${app.messenger-production-approved:false}") boolean productionApproved) {
        this.db=db;
        this.iam=iam;
        this.graph=graph;
        this.cipher=cipher;
        this.download=download;
        this.appEnvironment=appEnvironment;
        this.appId=appId;
        this.apiVersion=apiVersion;
        this.productionApproved=productionApproved;
    }

    @Transactional
    String authorize(String session,UUID wid) {
        UUID actor=iam.requireAdmin(session,wid);
        requireConfiguration(false);
        String state=iam.randomToken();
        db.update("""
            insert into messenger_authorization(session_hash,workspace_id,actor_id,state_hash,expires_at)
            values(?,?,?,?,clock_timestamp()+interval '10 minutes')
            on conflict(session_hash,workspace_id) do update set state_hash=excluded.state_hash,
                expires_at=excluded.expires_at,consumed_at=null,grant_ciphertext=null
            """,iam.hash(session),wid,actor,iam.hash(state));
        iam.audit(wid,actor,"MESSENGER_AUTHORIZATION_STARTED","workspace",wid,Map.of(),null);
        return graph.authorizationUrl(state);
    }

    String callback(String session,String state,String code,String error) {
        if (session==null || state==null || !state.matches("[A-Za-z0-9_-]{43}")) return "invalid";
        String sessionHash=iam.hash(session), stateHash=iam.hash(state);
        // Commit consumption before exchanging the code, including denial and provider-error paths.
        var rows=db.query("""
            update messenger_authorization set consumed_at=clock_timestamp()
            where session_hash=? and state_hash=? and consumed_at is null and expires_at>clock_timestamp()
            returning workspace_id,actor_id
            """,(r,n)->Map.entry(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),sessionHash,stateHash);
        if (rows.isEmpty()) return "invalid";
        UUID wid=rows.getFirst().getKey(), actor=rows.getFirst().getValue();
        try {
            if (!actor.equals(iam.requireAdmin(session,wid))) return "invalid";
            if (error!=null) return "access_denied".equals(error)?"cancelled":"failed";
            if (code==null || code.isBlank() || code.length()>8192) return "invalid";
            requireConfiguration(false);
            String encrypted=cipher.encrypt(graph.exchange(code));
            int stored=db.update("""
                update messenger_authorization set grant_ciphertext=?,expires_at=clock_timestamp()+interval '10 minutes'
                where session_hash=? and state_hash=? and expires_at>clock_timestamp()
                """,encrypted,sessionHash,stateHash);
            return stored==1?"success":"invalid";
        } catch (ApiException e) {
            return "invalid";
        } catch (Failure e) {
            iam.audit(wid,actor,"MESSENGER_AUTHORIZATION_FAILED","workspace",wid,Map.of("category",e.category),null);
            return "PERMISSION".equals(e.category)?"permission":"failed";
        }
    }

    @Scheduled(fixedDelay=600000)
    void removeExpiredGrants() {
        db.update("""
            delete from messenger_authorization a where expires_at<=clock_timestamp() or exists(
                select 1 from user_session s where s.token_hash=a.session_hash and s.revoked_at is not null)
            """);
    }

    List<MessengerPageClient.Available> available(String session,UUID wid) {
        UUID actor=iam.requireAdmin(session,wid);
        return accounts(session,wid,actor,false).values().stream().map(MessengerPageClient.Account::page).toList();
    }

    private Map<String,MessengerPageClient.Account> accounts(String session,UUID wid,UUID actor,boolean consume) {
        String where="""
             where workspace_id=? and actor_id=? and session_hash=? and expires_at>clock_timestamp()
                and consumed_at is not null and grant_ciphertext is not null
            """;
        String sql=consume?"delete from messenger_authorization"+where+" returning grant_ciphertext"
                          :"select grant_ciphertext from messenger_authorization"+where;
        String encrypted=db.query(sql,(r,n)->r.getString(1),wid,actor,iam.hash(session)).stream().findFirst()
            .orElseThrow(()->bad("Authorise Facebook again to select Pages."));
        try {
            return graph.accounts(cipher.decrypt(encrypted));
        } catch (Failure failure) { throw api(failure); }
    }

    @Transactional
    List<Page> connect(String session,UUID wid,List<String> pageIds,String environment) {
        UUID actor=iam.requireAdmin(session,wid);
        if (pageIds==null || pageIds.isEmpty() || pageIds.size()>50 || !List.of("SANDBOX","PRODUCTION").contains(environment))
            throw bad("Select Pages and a valid environment.");
        requireConfiguration("PRODUCTION".equals(environment));
        // Never accept a Page token, name or user-supplied list of grants from the browser.
        var available=accounts(session,wid,actor,true);
        var selected=new TreeSet<>(pageIds);
        if (!available.keySet().containsAll(selected))
            throw new ApiException(HttpStatus.FORBIDDEN,"PAGE_UNAVAILABLE","Authorise each selected Page with messaging and management access.");
        // Stable lock order across both Page capabilities, before any subscription write.
        for (String page:selected) FacebookPageService.lockAsset(db,wid,page);
        var connected=new ArrayList<Page>();
        for (String page:selected) {
            String token=available.get(page).token();
            MessengerPageClient.Verification proof;
            try { proof=graph.verify(page,token,true); }
            catch (Failure failure) { throw api(failure); }
            UUID id=db.query("""
                select id from integration_connection where workspace_id=? and provider='FACEBOOK_MESSENGER'
                and external_asset_id=? for update
                """,(r,n)->r.getObject(1,UUID.class),wid,page).stream().findFirst().orElse(null);
            boolean reconnect=id!=null;
            if (!reconnect) {
                id=UUID.randomUUID();
                db.update("""
                    insert into integration_connection(id,workspace_id,provider,app_environment,environment,
                      external_asset_id,display_name,enabled,verification_state,secret_ciphertext)
                    values(?,?,'FACEBOOK_MESSENGER',?,?::integration_environment,?,?,false,'PENDING','')
                    """,id,wid,appEnvironment,environment,page,proof.name());
            }
            db.update("""
                update integration_connection set secret_ciphertext=?,facebook_authorized_by=?,connected_at=clock_timestamp(),
                    environment=?::integration_environment,meta_app_id=?,app_environment=? where workspace_id=? and id=?
                """,cipher.encrypt(token),actor,environment,appId,appEnvironment,wid,id);
            verified(wid,id,environment,proof);
            iam.audit(wid,actor,reconnect?"MESSENGER_PAGE_REAUTHORIZED":"MESSENGER_PAGE_CONNECTED",
                "integration_connection",id,Map.of("pageId",page,"environment",environment,"appId",appId),null);
            connected.add(page(wid,id));
        }
        return connected;
    }

    private void verified(UUID wid,UUID id,String environment,MessengerPageClient.Verification proof) {
        MetaGraphClient.Media picture=null;
        if (proof.pictureSource()!=null) {
            try { picture=download.download(proof.pictureSource(),"PROFILE"); }
            catch (MetaGraphClient.GraphFailure ignored) { /* A Page avatar is optional. */ }
        }
        boolean production="PRODUCTION".equals(environment) && productionApproved && graph.remoteEndpoint();
        db.update("""
            update integration_connection set enabled=true,display_name=?,verification_state='VERIFIED',api_version=?,
                test_ready=true,production_ready=?,webhook_subscribed=true,webhook_fields=?,required_permissions=?,
                verified_at=clock_timestamp(),token_expires_at=?,latest_error=null,updated_at=clock_timestamp(),
                page_picture=?,page_picture_mime=?
            where workspace_id=? and id=? and provider='FACEBOOK_MESSENGER'
            """,proof.name(),apiVersion,production,proof.fields().toArray(String[]::new),
            proof.tokenInfo().permissions().toArray(String[]::new),proof.tokenInfo().expiresAt(),
            picture==null?null:picture.bytes(),picture==null?null:picture.contentType(),wid,id);
    }

    @Transactional
    Page verify(String session,UUID wid,UUID id) {
        UUID actor=iam.requireAdmin(session,wid);
        var current=lockPage(wid,id);
        if (!current.enabled()) throw bad("Reconnect the Page before verifying.");
        requireConfiguration("PRODUCTION".equals(current.environment()));
        try {
            var token=stored(wid,id,false);
            var proof=graph.verify(current.pageId(),token,false);
            verified(wid,id,current.environment(),proof);
            iam.audit(wid,actor,"MESSENGER_PAGE_VERIFIED","integration_connection",id,Map.of(),null);
        } catch (Failure failure) {
            recordFailure(wid,id,failure.category);
        }
        return page(wid,id);
    }

    @Transactional
    Page disconnect(String session,UUID wid,UUID id) {
        UUID actor=iam.requireAdmin(session,wid);
        lockPage(wid,id);
        // The remote app subscription can also carry Lead Ads. Revoke only our routing and Page token.
        db.update("""
            update integration_connection set enabled=false,verification_state='DISCONNECTED',
                test_ready=false,production_ready=false,webhook_subscribed=false,secret_ciphertext='',
                token_expires_at=null,webhook_fields='{}',required_permissions='{}',latest_error=null,
                page_picture=null,page_picture_mime=null,updated_at=clock_timestamp()
            where workspace_id=? and id=? and provider='FACEBOOK_MESSENGER'
            """,wid,id);
        iam.audit(wid,actor,"MESSENGER_PAGE_DISCONNECTED","integration_connection",id,Map.of(),null);
        return page(wid,id);
    }

    String credential(UUID wid,UUID id) { return stored(wid,id,true); }

    private String stored(UUID wid,UUID id,boolean ready) {
        String encrypted=db.query("""
            select secret_ciphertext from integration_connection where workspace_id=? and id=?
                and provider='FACEBOOK_MESSENGER' and enabled and app_environment=? and meta_app_id=?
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
        throw new Failure("CREDENTIAL","Reauthorise this Facebook Page.",false,0);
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
            where workspace_id=? and id=? and provider='FACEBOOK_MESSENGER' and enabled
            """,reason,throttled,state,throttled,throttled,!"SUBSCRIPTION".equals(category),wid,id);
        iam.audit(wid,null,"MESSENGER_PAGE_FAILURE","integration_connection",id,Map.of("category",category),reason);
    }

    private void requireConfiguration(boolean production) {
        if (!graph.configured()) throw bad("Configure the Meta app, webhook verification token and HTTPS Messenger redirect URI.");
        if ((production || graph.remoteEndpoint()) && !cipher.hasProductionKey())
            throw bad("Configure a private CREDENTIAL_ENCRYPTION_KEY with at least 32 characters.");
        if (production && (!productionApproved || !graph.remoteEndpoint()))
            throw bad("Production requires verified Meta access and operator approval. Use Sandbox for testing.");
    }

    private static String diagnostic(String category) {
        return switch(category) {
            case "CREDENTIAL" -> "Facebook Page authorisation has expired or was revoked. Authorise again.";
            case "PERMISSION" -> "Grant the required Messenger and Page permissions, then reauthorise.";
            case "RATE_LIMIT" -> "Facebook rate limit reached. Wait before retrying.";
            case "SUBSCRIPTION" -> "Check the app's Page callback and Messenger webhook fields, then reconnect.";
            case "CONFIGURATION" -> "Check the Meta application configuration and authorise again.";
            default -> "Facebook could not verify Page access. Retry verification or reauthorise.";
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

    record Page(UUID id,String pageId,String name,String pictureUrl,String environment,String verificationState,
                boolean enabled,boolean webhookSubscribed,List<String> permissions,List<String> webhookFields,
                boolean testReady,boolean productionReady,String apiVersion,String appId,String connectedBy,
                OffsetDateTime connectedAt,OffsetDateTime verifiedAt,OffsetDateTime tokenExpiresAt,
                OffsetDateTime lastReceiptAt,OffsetDateTime lastSuccessAt,OffsetDateTime lastOutboundAt,
                String latestError,OffsetDateTime lastFailureAt,long eventCount,long processedCount,long duplicateCount,
                long retryCount,long quarantineCount,long outboundCount,long failedOutboundCount,long uncertainCount) {}

    private static final String PAGE_SQL="""
        select c.id,c.workspace_id,c.external_asset_id,c.display_name,c.page_picture_mime,c.environment,
            c.verification_state,c.enabled,c.webhook_subscribed,c.required_permissions,c.webhook_fields,
            c.test_ready,c.production_ready,c.api_version,c.meta_app_id,c.app_environment,c.connected_at,
            c.verified_at,c.token_expires_at,c.last_receipt_at,c.last_success_at,c.last_outbound_at,
            c.latest_error,c.last_failure_at,c.duplicate_count,u.display_name as actor,events.*,sends.*
        from integration_connection c
        left join app_user u on u.id=c.facebook_authorized_by
        cross join lateral (
            select count(*) event_count,count(*) filter(where state='COMPLETED') processed_count,
                count(*) filter(where state='RETRY_SCHEDULED') retry_count,count(*) filter(where state='QUARANTINED') quarantine_count
            from webhook_item where workspace_id=c.workspace_id and connection_id=c.id
        ) events
        cross join lateral (
            select count(*) outbound_count,count(*) filter(where state in ('FAILED','BLOCKED')) failed_count,
                count(*) filter(where state='UNCERTAIN') uncertain_count
            from outbound_send where workspace_id=c.workspace_id and connection_id=c.id
        ) sends
        where c.workspace_id=? and c.provider='FACEBOOK_MESSENGER'
        """;

    List<Page> pages(String session,UUID wid) {
        iam.requireAdmin(session,wid);
        return db.query(PAGE_SQL+" order by c.display_name,c.id",this::page,wid);
    }

    private Page lockPage(UUID wid,UUID id) {
        return db.query(PAGE_SQL+" and c.id=? for update of c",this::page,wid,id).stream().findFirst()
            .orElseThrow(MessengerPageService::hidden);
    }

    private Page page(UUID wid,UUID id) {
        return db.query(PAGE_SQL+" and c.id=?",this::page,wid,id).stream().findFirst().orElseThrow(MessengerPageService::hidden);
    }

    private Page page(ResultSet r,int ignored) throws SQLException {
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
            "/api/workspaces/"+r.getObject("workspace_id")+"/integrations/messenger/pages/"+id+"/picture";
        return new Page(id,r.getString("external_asset_id"),r.getString("display_name"),picture,env,state,enabled,subscribed,
            permissions,Arrays.asList((String[])r.getArray("webhook_fields").getArray()),ready,ready&&r.getBoolean("production_ready"),
            r.getString("api_version"),r.getString("meta_app_id"),r.getString("actor"),r.getObject("connected_at",OffsetDateTime.class),
            r.getObject("verified_at",OffsetDateTime.class),expires,r.getObject("last_receipt_at",OffsetDateTime.class),
            r.getObject("last_success_at",OffsetDateTime.class),r.getObject("last_outbound_at",OffsetDateTime.class),
            error,r.getObject("last_failure_at",OffsetDateTime.class),r.getLong("event_count"),r.getLong("processed_count"),
            r.getLong("duplicate_count"),r.getLong("retry_count"),r.getLong("quarantine_count"),r.getLong("outbound_count"),
            r.getLong("failed_count"),r.getLong("uncertain_count"));
    }

    ResponseEntity<byte[]> picture(String session,UUID wid,UUID id) {
        iam.requireAdmin(session,wid);
        return db.query("""
            select page_picture,page_picture_mime from integration_connection
            where workspace_id=? and id=? and provider='FACEBOOK_MESSENGER' and enabled and page_picture is not null
            """,(r,n)->ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(r.getString(2))).body(r.getBytes(1)),wid,id)
            .stream().findFirst().orElseThrow(MessengerPageService::hidden);
    }
}
