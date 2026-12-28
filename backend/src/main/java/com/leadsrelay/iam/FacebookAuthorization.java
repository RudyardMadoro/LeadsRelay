package com.leadsrelay.iam;

import com.leadsrelay.iam.FacebookPageGraph.Failure;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** Session-bound Facebook Login state and temporary encrypted selection grant.
 * The capability enum is server-selected. Grants cannot be reused by another capability. */
final class FacebookAuthorization {
    private final JdbcTemplate db;
    private final IamService iam;
    private final CredentialCipher cipher;
    private final FacebookLoginClient graph;
    private final Runnable requireConfiguration;
    private final String table;
    private final FacebookLoginClient.Capability capability;

    FacebookAuthorization(JdbcTemplate db, IamService iam, CredentialCipher cipher, FacebookLoginClient graph,
                          FacebookLoginClient.Capability capability, Runnable requireConfiguration) {
        this.capability=capability;
        this.db = db;
        this.iam = iam;
        this.cipher = cipher;
        this.graph = graph;
        this.requireConfiguration = requireConfiguration;
        this.table = switch (capability) {
            case MESSENGER -> "messenger_authorization";
            case INSTAGRAM -> "instagram_authorization";
        };
    }

    String authorize(String session,UUID wid) {
        UUID actor=iam.requireAdmin(session,wid);
        requireConfiguration.run();
        String state=iam.randomToken();
        db.update("""
            insert into %s(session_hash,workspace_id,actor_id,state_hash,expires_at)
            values(?,?,?,?,clock_timestamp()+interval '10 minutes')
            on conflict(session_hash,workspace_id) do update set state_hash=excluded.state_hash,
                expires_at=excluded.expires_at,consumed_at=null,grant_ciphertext=null
            """.formatted(table),iam.hash(session),wid,actor,iam.hash(state));
        iam.audit(wid,actor,capability+"_AUTHORIZATION_STARTED","workspace",wid,Map.of(),null);
        return graph.authorizationUrl(state);
    }

    String callback(String session,String state,String code,String error) {
        if (session==null || state==null || !state.matches("[A-Za-z0-9_-]{43}")) return "invalid";
        String sessionHash=iam.hash(session), stateHash=iam.hash(state);
        // Commit consumption before exchanging the code, including denial and provider-error paths.
        var rows=db.query("""
            update %s set consumed_at=clock_timestamp()
            where session_hash=? and state_hash=? and consumed_at is null and expires_at>clock_timestamp()
            returning workspace_id,actor_id
            """.formatted(table),(r,n)->Map.entry(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),sessionHash,stateHash);
        if (rows.isEmpty()) return "invalid";
        UUID wid=rows.getFirst().getKey(), actor=rows.getFirst().getValue();
        try {
            if (!actor.equals(iam.requireAdmin(session,wid))) return "invalid";
            if (error!=null) return "access_denied".equals(error)?"cancelled":"failed";
            if (code==null || code.isBlank() || code.length()>8192) return "invalid";
            requireConfiguration.run();
            String encrypted=cipher.encrypt(graph.exchange(code));
            int stored=db.update("""
                update %s set grant_ciphertext=?,expires_at=clock_timestamp()+interval '10 minutes'
                where session_hash=? and state_hash=? and expires_at>clock_timestamp()
                """.formatted(table),encrypted,sessionHash,stateHash);
            return stored==1?"success":"invalid";
        } catch (ApiException e) {
            return "invalid";
        } catch (Failure e) {
            iam.audit(wid,actor,capability+"_AUTHORIZATION_FAILED","workspace",wid,Map.of("category",e.category),null);
            return "PERMISSION".equals(e.category)?"permission":"failed";
        }
    }

    void removeExpiredGrants() {
        db.update("""
            delete from %s a where expires_at<=clock_timestamp() or exists(
                select 1 from user_session s where s.token_hash=a.session_hash and (s.revoked_at is not null or s.expires_at<=clock_timestamp()))
            """.formatted(table));
    }

    String grant(String session,UUID wid,UUID actor,boolean consume) {
        String where="""
             where workspace_id=? and actor_id=? and session_hash=? and expires_at>clock_timestamp()
                and consumed_at is not null and grant_ciphertext is not null
            """;
        String sql=consume?"delete from "+table+where+" returning grant_ciphertext"
                          :"select grant_ciphertext from "+table+where;
        String encrypted=db.query(sql,(r,n)->r.getString(1),wid,actor,iam.hash(session)).stream().findFirst()
            .orElseThrow(()->missingGrant());
        try { return cipher.decrypt(encrypted); }
        catch (IllegalStateException keyChanged) { throw missingGrant(); }
    }

    private ApiException missingGrant() {
        return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",
            capability==FacebookLoginClient.Capability.INSTAGRAM
                ? "Authorise Facebook again to select Instagram accounts."
                : "Authorise Facebook again to select Pages.");
    }
}
