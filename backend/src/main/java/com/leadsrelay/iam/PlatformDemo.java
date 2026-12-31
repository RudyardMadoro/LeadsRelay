package com.leadsrelay.iam;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Never reuse or promote an existing account. A collision rolls back the entire local fixture. */
@Component
@Profile("local")
@ConditionalOnProperty(name="app.platform-demo",havingValue="true")
class PlatformDemo implements ApplicationRunner {
    private final JdbcTemplate db;
    private final CredentialCipher cipher;
    private final PasswordEncoder passwords;
    @Value("${app.platform-demo-operator-only:false}") boolean operatorOnly;
    @Value("${PLATFORM_DEMO_PASSWORD:}") String password;
    @Value("${PLATFORM_DEMO_TOTP:}") String secret;
    PlatformDemo(JdbcTemplate db,CredentialCipher cipher,PasswordEncoder passwords) {
        this.db=db; this.cipher=cipher.forPlatform(); this.passwords=passwords;
    }
    @Override @Transactional public void run(ApplicationArguments args) {
        if(password.length()<16 || !secret.matches("[A-Z2-7]{32}") || !cipher.hasProductionKey())
            throw new IllegalStateException("Supply a private demo password, TOTP seed and credential encryption key.");
        if(db.update("insert into application_metadata(metadata_key,metadata_value) values('phase15_demo','local') on conflict do nothing")==0) return;
        String hash=passwords.encode(password);
        UUID operator=create("operator","Demo Operator",hash);
        db.update("insert into platform_admin(user_id,totp_ciphertext) values(?,?)",operator,cipher.encrypt(secret));
        db.update("insert into platform_event(target,action,new_value) values(?,'PLATFORM_ADMIN_PROVISIONED','PLATFORM_SUPER_ADMIN')",operator);
        if(operatorOnly) return;
        UUID owner=create("owner","Demo Owner",hash);
        boolean za=false;
        for(String status:List.of("ACTIVE","ONBOARDING","SUSPENDED","PENDING_APPROVAL")) {
            za=!za;
            String name=switch(status) {
                case "ACTIVE" -> "Atlas Retail";
                case "SUSPENDED" -> "Pine Studio";
                case "ONBOARDING" -> "Sunbird Travel";
                default -> "Riverbend Tutors";
            };
            String profile=db.queryForObject("""
                select jsonb_build_object('name',?::text,'industry',?::text,'country',?::text,
                  'email','hello@example.test','phone','+27820000001')::text
                """,String.class,name,name.split(" ")[1],za?"South Africa":"Zimbabwe");
            UUID wid=UUID.randomUUID();
            db.update("""
                insert into workspace(id,name,slug,profile,lifecycle,onboarding_step,registered_at,progress_at,
                   timezone,currency,launched_at,activated_at)
                values(?,?,?,?::jsonb,?,?,now(),now(),?,?,case when ? then null else now() end,case when ? then now() end)
                """,wid,name,"demo-"+wid,profile,status,status.equals("ONBOARDING")?4:8,
                za?"Africa/Johannesburg":"Africa/Harare",za?"ZAR":"USD",status.equals("ONBOARDING"),za);
            if(status.equals("ONBOARDING")) db.query("select legacy_subscription(?)",r->{},wid);
            db.update("""
                insert into workspace_membership(workspace_id,user_id,role,delegated_permissions)
                values(?,?,'WORKSPACE_ADMIN',array['VIEW_SALES_DATA','MANAGE_SALES'])
                """,wid,owner);
            db.update("update workspace set owner_id=? where id=?",owner,wid);
            db.update("insert into workspace_service(workspace_id,name) values(?,'General enquiries')",wid);
            db.update("insert into team(workspace_id,name) values(?,'Sales')",wid);
            db.update("""
                insert into registration(id,workspace_id,profile,email,existing_user,full_name,terms_version,privacy_version,
                  accepted_at,verified_at,expires_at) values(gen_random_uuid(),?,?::jsonb,'owner@example.test',?,
                  'Demo Owner','local-simulation','local-simulation',now(),now(),now()+interval '7 days')
                """,wid,profile,owner);
            if(status.equals("ACTIVE")) db.update("""
                insert into workspace_membership(workspace_id,user_id,role) values(?,?,'SALES_REPRESENTATIVE')
                """,wid,create("rep","Demo Rep",hash));
        }
        db.update("""
            insert into registration(id,profile,email,full_name,password_hash,expires_at)
            values(gen_random_uuid(),'{"name":"Northwind School","industry":"Education","country":"Zimbabwe","phone":"+263770000000","email":"school@example.test"}',
            'waiting@example.test','Demo Applicant',?,now()+interval '7 days')
            """,hash);
    }
    private UUID create(String alias,String name,String hash) {
        return db.queryForObject("""
            insert into app_user(email,display_name,password_hash,email_verified_at) values(?,?,?,now()) returning id
            """,UUID.class,alias+"@example.test",name,hash);
    }
}
