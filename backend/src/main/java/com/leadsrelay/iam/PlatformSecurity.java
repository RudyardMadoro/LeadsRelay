package com.leadsrelay.iam;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.util.encoders.Base32;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PlatformSecurity implements ApplicationRunner {
    private final JdbcTemplate db;
    private final IamService iam;
    private final PlatformEvents events;
    private final CredentialCipher cipher;
    private final PasswordEncoder passwords;
    private final Clock clock;
    @Value("${PLATFORM_PROVISION_USER:}") String provisionId;
    @Value("${PLATFORM_PROVISION_TOTP:}") String provisionSecret;

    PlatformSecurity(JdbcTemplate db,IamService iam,PlatformEvents events,CredentialCipher cipher,PasswordEncoder passwords,Clock clock) {
        this.db=db; this.iam=iam; this.events=events; this.cipher=cipher.forPlatform(); this.passwords=passwords; this.clock=clock;
    }

    @Override @Transactional
    public void run(ApplicationArguments args) {
        if(provisionId.isBlank() && provisionSecret.isBlank()) return;
        if(!cipher.hasProductionKey() || !provisionSecret.matches("[A-Z2-7]{32}"))
            throw new IllegalStateException("Configure a private encryption key and a unique 160-bit Base32 authenticator secret.");
        UUID id=UUID.fromString(provisionId);
        if(db.update("""
            insert into platform_admin(user_id,totp_ciphertext)
            select id,? from app_user where id=? and email_verified_at is not null and suspended_at is null
            on conflict do nothing
            """,cipher.encrypt(provisionSecret),id)==1) {
            db.update("update user_session set revoked_at=now() where user_id=? and revoked_at is null",id);
            events.record(null,null,id,"PLATFORM_ADMIN_PROVISIONED",null,"PLATFORM_SUPER_ADMIN",null);
        } else if(!db.queryForObject("select exists(select from platform_admin where user_id=?)",Boolean.class,id))
            throw new IllegalStateException("Provisioning requires an active verified account.");
    }

    static String code(String secret,long counter) {
        try {
            Mac mac=Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(Base32.decode(secret),"HmacSHA1"));
            byte[] signature=mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
            int offset=signature[signature.length-1]&15;
            int truncated=ByteBuffer.wrap(signature,offset,4).getInt()&0x7fffffff;
            return String.format(Locale.ROOT,"%06d",truncated%1000000);
        } catch(Exception ex) { throw new IllegalStateException("Authenticator unavailable."); }
    }

    private ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN,"PLATFORM_DENIED","Platform administrator access required.");
    }
    @Transactional
    public void unlock(String token,String password,String otp) {
        UUID id=iam.identity(token).id();
        events.limit("platform:"+id,6);
        var rows=db.queryForList("""
            select a.totp_ciphertext,u.password_hash from platform_admin a join app_user u on u.id=a.user_id
            where a.user_id=? and u.suspended_at is null for update of a
            """,id);
        if(rows.isEmpty()) throw denied();
        var row=rows.getFirst();
        long current=clock.instant().getEpochSecond()/30,matched=-1;
        String secret=cipher.decrypt((String)row.get("totp_ciphertext"));
        for(long n=current-1;n<=current+1;n++) {
            if(MessageDigest.isEqual(code(secret,n).getBytes(StandardCharsets.UTF_8),otp.getBytes(StandardCharsets.UTF_8))) matched=n;
        }
        if(!passwords.matches(password,(String)row.get("password_hash")) || matched<0 ||
            db.update("update platform_admin set last_counter=? where user_id=? and last_counter<?",matched,id,matched)!=1)
            throw new ApiException(HttpStatus.FORBIDDEN,"MFA","Check your password and enter a new authenticator code.");
        db.update("update user_session set platform_mfa_at=now() where token_hash=? and user_id=?",iam.hash(token),id);
        events.record(id,null,id,"PLATFORM_AUTHENTICATED",null,null,null);
    }
    UUID require(String token,boolean sensitive) {
        UUID id=iam.identity(token).id();
        var rows=db.queryForList("""
            select coalesce(s.platform_mfa_at>now()-interval '1 minute'*?,false) from user_session s
            join platform_admin a on a.user_id=s.user_id where s.token_hash=? and s.revoked_at is null
            """,Boolean.class,sensitive?5:30,iam.hash(token));
        if(rows.isEmpty()) throw denied();
        if(!rows.getFirst()) throw new ApiException(HttpStatus.FORBIDDEN,"MFA_REQUIRED","Confirm your password and a fresh authenticator code.");
        return id;
    }
}
