package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/registration")
class RegistrationController {
    private final JdbcTemplate db;
    private final IamService iam;
    private final IamController auth;
    private final PasswordEncoder passwords;
    private final PlatformEvents events;
    private final RegistrationCodes codes;
    private final SubscriptionService subscriptions;
    private final PublicPricing pricing;
    private final MarketingAttribution attribution;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    @Value("${app.terms-url}") String terms;
    @Value("${app.privacy-url}") String privacy;
    @Value("${app.terms-version}") String termsVersion;
    @Value("${app.privacy-version}") String privacyVersion;
    @Value("${app.draft-hours}") int draftHours;

    RegistrationController(JdbcTemplate db,IamService iam,IamController auth,PasswordEncoder passwords,
                           PlatformEvents events,ObjectMapper json,TransactionTemplate tx,RegistrationCodes codes,SubscriptionService subscriptions,
                           PublicPricing pricing,MarketingAttribution attribution) {
        this.pricing=pricing;
        this.attribution=attribution;
        this.subscriptions=subscriptions;
        this.db=db; this.iam=iam; this.auth=auth; this.passwords=passwords;
        this.events=events; this.json=json; this.tx=tx;
        this.codes=codes;
    }

    record Profile(@NotBlank @Size(max=200) String name,@NotBlank @Size(max=100) String industry,
        @NotBlank @Size(max=100) String country,@NotBlank @Email @Size(max=320) String email,
        @NotBlank @Pattern(regexp="\\+[1-9][0-9]{7,14}") String phone,
        @Size(max=200) String tradingName,@Size(max=100) String number,@Size(max=400) String address,
        @Size(max=100) String city,@Size(max=100) String province,
        @Size(max=500) @Pattern(regexp="|https?://[\\w.-]+\\.[a-zA-Z]{2,}(/\\S*)?") String website,
        @Size(max=2000) String description,@Positive Integer teamSize) {}
    record Start(@NotNull UUID requestId,@Valid @NotNull Profile profile,
                 @Valid PublicPricing.Choice choice,@Valid MarketingAttribution.Attribution attribution) {}
    record Admin(@NotNull UUID requestId,@NotBlank @Size(max=90) String firstName,@NotBlank @Size(max=90) String lastName,
        @NotBlank @Email @Size(max=320) String email,@NotBlank @Pattern(regexp="\\+[1-9][0-9]{7,14}") String mobile,
        @NotBlank @Size(min=12,max=200) String password,@NotBlank String confirmation,
        @AssertTrue boolean termsAccepted,@AssertTrue boolean privacyAccepted,
        @NotBlank String termsVersion,@NotBlank String privacyVersion,boolean existing) {}
    record Resend(@NotBlank @Email @Size(max=320) String email) {}
    record Verify(@NotBlank @Size(max=100) String token,@NotBlank @Size(max=200) String password) {}
    record VerifyCode(@NotBlank @Email @Size(max=320) String email,@NotNull @Pattern(regexp="[0-9]{8}") String code,
                      @NotBlank @Size(max=200) String password) {}
    record Join(@NotBlank @Size(max=100) String token,@NotBlank @Size(max=200) String name,
        @NotBlank @Size(min=12,max=200) String password) {}

    static String email(String value) { return value.strip().toLowerCase(Locale.ROOT); }
    static ApiException invalid(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"REGISTRATION",message); }
    static ApiException expired() { return new ApiException(HttpStatus.GONE,"EXPIRED","This link is invalid, expired or already used."); }
    String serialize(Object object) {
        try { return json.writeValueAsString(object); }
        catch(Exception e) { throw invalid("Check the supplied details."); }
    }
    private boolean enabled() {
        return terms.matches("https?://\\S+") && privacy.matches("https?://\\S+") &&
            !termsVersion.isBlank() && !privacyVersion.isBlank() &&
            db.queryForObject("select enabled from platform_policy",Boolean.class);
    }
    @GetMapping Object availability() {
        return Map.of("enabled",enabled(),"terms",terms,"privacy",privacy,"termsVersion",termsVersion,"privacyVersion",privacyVersion,
            "verificationCodes",codes.enabled());
    }
    private void check(HttpServletRequest request) {
        events.limit("registration:"+request.getRemoteAddr(),db.queryForObject("select rate from platform_policy",Integer.class));
        if(!enabled()) {
            events.failure("registration");
            throw invalid("Registration is unavailable. Contact support.");
        }
    }

    @PostMapping @Transactional
    public void start(HttpServletRequest request,@Valid @RequestBody Start input) {
        check(request);
        if(db.queryForObject("select exists(select from registration where request_key=?)",Boolean.class,input.requestId)) return;
        UUID id=UUID.randomUUID();
        var choice=input.choice;
        UUID version=pricing.resolve(choice);
        if(db.update("""
            insert into registration(id,request_key,profile,expires_at,intended_version,intended_currency,intended_cycle,attribution)
            values(?,?,?::jsonb,now()+?*interval '1 hour',?,?,?,?::jsonb)
            on conflict(request_key) do nothing
            """,id,input.requestId,serialize(input.profile),draftHours,version,choice==null?null:choice.currency(),
            choice==null?null:choice.cycle(),attribution.accepted(input.attribution))>0)
            events.record(null,null,id,"REGISTRATION_STARTED",null,null,null);
    }

    @PostMapping("/admin") @Transactional
    public Object admin(HttpServletRequest request,@CookieValue(name=IamService.COOKIE,required=false) String raw,
                        @Valid @RequestBody Admin input) {
        check(request);
        if(!input.password.equals(input.confirmation) || !termsVersion.equals(input.termsVersion) || !privacyVersion.equals(input.privacyVersion))
            throw invalid("Check password confirmation and refresh the policy versions.");
        String email=email(input.email);
        events.limit("email:"+email,6);
        UUID uid=null;
        if(input.existing) {
            var user=iam.identity(raw);
            if(!user.email().equals(email) || !passwords.matches(input.password,db.query(
                "select password_hash from app_user where id=? and email_verified_at is not null", (r,n)->r.getString(1),user.id()).stream().findFirst().orElse("")))
                throw invalid("Sign in with your verified account and confirm your current password.");
            uid=user.id();
        }
        var draft=db.queryForList("select id,email,workspace_id,existing_user from registration where request_key=? and expires_at>now() for update",input.requestId);
        if(draft.isEmpty()) throw expired();
        UUID id=(UUID)draft.getFirst().get("id");
        if(draft.getFirst().get("email")!=null) {
            if(uid!=null && uid.equals(draft.getFirst().get("existing_user"))) return Map.of("workspaceId",draft.getFirst().get("workspace_id"));
            return Map.of("pending",true);
        }
        String encoded=uid==null?passwords.encode(input.password):null;
        db.update("""
            update registration set email=?,full_name=?,mobile=?,password_hash=?,existing_user=?,accepted_at=now(),
              terms_version=?,privacy_version=?,updated_at=now() where id=?
            """,email,input.firstName.strip()+" "+input.lastName.strip(),input.mobile,encoded,uid,termsVersion,privacyVersion,id);
        if(uid!=null) return Map.of("workspaceId",provision(id,uid));
        // The response and amount of password work do not reveal an existing account.
        if(!db.queryForObject("select exists(select from app_user where email=?)",Boolean.class,email)) queue(id,null);
        else db.update("update registration set password_hash=null where id=?",id);
        return Map.of("pending",true);
    }

    void queue(UUID id,UUID actor) {
        if(db.update("""
            update registration set requested_at=now(),token_hash=null,valid_until=null,updated_at=now()
            where id=? and workspace_id is null and password_hash is not null and expires_at>now()
              and (requested_at is null or requested_at<now()-interval '1 minute')
            """,id)==0) return;
        db.update("""
            insert into notification(kind,registration_id) values('VERIFY',?)
            on conflict(registration_id) where finished_at is null do update set attempts=0,due_at=now()
            """,id);
        events.record(actor,null,id,"VERIFICATION_REQUESTED",null,null,null);
    }
    @PostMapping("/resend") @Transactional
    public void resend(HttpServletRequest request,@Valid @RequestBody Resend input) {
        events.limit("resend:"+request.getRemoteAddr(),10);
        events.limit("resend-email:"+email(input.email),5);
        db.queryForList("""
            select id from registration where email=? and password_hash is not null and workspace_id is null
              and expires_at>now() order by created_at desc limit 1
            """,UUID.class,email(input.email)).forEach(id->queue(id,null));
    }

    @PostMapping("/verify")
    Object verify(HttpServletRequest request,HttpServletResponse response,@Valid @RequestBody Verify input) {
        events.limit("verify:"+request.getRemoteAddr(),15);
        return redeem(response,iam.hash(input.token),input.password);
    }

    @PostMapping("/verify-code")
    Object verifyCode(HttpServletRequest request,HttpServletResponse response,@Valid @RequestBody VerifyCode input) {
        if(!codes.enabled()) throw invalid("Use the verification link in your email.");
        String address=email(input.email);
        events.limit("verify-code:"+request.getRemoteAddr(),15);
        events.limit("verify-code-email:"+address,5);
        var hashes=db.queryForList("""
            select token_hash from registration where email=? and workspace_id is null and token_hash is not null
              and valid_until>now() and expires_at>now()
            """,String.class,address);
        var matches=hashes.stream().filter(hash->codes.matches(hash,input.code)).toList();
        if(matches.size()!=1) {
            events.failure("verification");
            throw invalid("Check your email address and the code in your latest email. Request a new code if it expired.");
        }
        // Recheck the digest under the same row lock as link verification, including after a concurrent resend.
        return redeem(response,matches.getFirst(),input.password);
    }

    private Object redeem(HttpServletResponse response,String hash,String password) {
        try {
            var session=tx.execute(status->{
                var rows=db.queryForList("""
                    select id,email,full_name,mobile,password_hash from registration
                    where token_hash=? and valid_until>now() and expires_at>now() and workspace_id is null for update
                    """,hash);
                if(rows.isEmpty()) throw expired();
                var row=rows.getFirst();
                if(!passwords.matches(password,(String)row.get("password_hash"))) throw invalid("Enter the password used for this registration.");
                UUID uid=UUID.randomUUID(), id=(UUID)row.get("id");
                if(db.update("""
                    insert into app_user(id,email,display_name,mobile,password_hash,email_verified_at)
                    values(?,?,?,?,?,now()) on conflict(email) do nothing
                    """,uid,row.get("email"),row.get("full_name"),row.get("mobile"),row.get("password_hash"))!=1)
                    throw invalid("Sign in to register another business.");
                events.record(uid,null,id,"ADMIN_CREATED",null,null,null);
                events.record(uid,null,id,"EMAIL_VERIFIED",null,null,null);
                UUID wid=provision(id,uid);
                var token=iam.session(uid);
                iam.switchWorkspace(token.value(),wid);
                return token;
            });
            return auth.session(session,response);
        } catch(ApiException ex) { events.failure("verification"); throw ex; }
        catch(RuntimeException ex) {
            events.failure("provisioning");
            db.queryForList("update registration set failed_at=now() where token_hash=? returning id",UUID.class,hash)
                .forEach(id->events.record(null,null,id,"PROVISIONING_FAILED",null,null,null));
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"PROVISIONING","Workspace creation failed. Retry with the same link or code.");
        }
    }

    private UUID provision(UUID id,UUID uid) {
        UUID wid=UUID.randomUUID();
        db.update("""
            insert into workspace(id,name,slug,profile,lifecycle,onboarding_step,registered_at,progress_at,timezone,currency)
            select ?,profile->>'name',?,profile,'ONBOARDING',4,created_at,now(),
              case lower(profile->>'country') when 'south africa' then 'Africa/Johannesburg'
                when 'zimbabwe' then 'Africa/Harare' else 'UTC' end,
              case lower(profile->>'country') when 'south africa' then 'ZAR' else 'USD' end
            from registration where id=?
            """,wid,"business-"+wid,id);
        subscriptions.provision(wid,uid);
        db.update("""
            insert into workspace_membership(workspace_id,user_id,role,delegated_permissions)
            values(?,?,'WORKSPACE_ADMIN',array['VIEW_SALES_DATA','MANAGE_SALES'])
            """,wid,uid);
        db.update("update workspace set owner_id=? where id=?",uid,wid);
        db.update("insert into team(workspace_id,name) values(?,'Sales')",wid);
        db.update("""
            update registration set workspace_id=?,verified_at=now(),updated_at=now(),token_hash=null,password_hash=null
            where id=?
            """,wid,id);
        events.record(uid,wid,id,"WORKSPACE_PROVISIONED",null,"ONBOARDING",null);
        if(db.queryForObject("select failed_at is not null from registration where id=?",Boolean.class,id))
            events.record(uid,wid,id,"PROVISIONING_RECOVERED",null,null,null);
        iam.audit(wid,uid,"WORKSPACE_PROVISIONED","workspace",wid,Map.of("step",4),null);
        return wid;
    }

    record Correction(@NotNull UUID requestId,@NotBlank @Size(max=200) String password,@NotBlank @Email @Size(max=320) String email) {}
    @PostMapping("/correct") @Transactional
    public void correct(HttpServletRequest request,@Valid @RequestBody Correction input) {
        check(request);
        String next=email(input.email);
        events.limit("email:"+next,6);
        var hashes=db.queryForList("""
            select id,password_hash from registration where request_key=? and existing_user is null and password_hash is not null
              and expires_at>now() and workspace_id is null for update
            """,input.requestId);
        if(hashes.isEmpty() || !passwords.matches(input.password,(String)hashes.getFirst().get("password_hash"))) return;
        UUID id=(UUID)hashes.getFirst().get("id");
        db.update("update registration set token_hash=null,valid_until=null,requested_at=null,email=? where id=?",next,id);
        if(!db.queryForObject("select exists(select from app_user where email=?)",Boolean.class,next)) queue(id,null);
        else db.update("update registration set password_hash=null where id=?",id);
    }

    @PostMapping("/join") @Transactional
    public Object join(HttpServletRequest request,HttpServletResponse response,@Valid @RequestBody Join input) {
        events.limit("join:"+request.getRemoteAddr(),10);
        var emails=db.queryForList("""
            select email from invitation where token_hash=? and accepted_at is null and revoked_at is null and expires_at>now() for update
            """,String.class,iam.hash(input.token));
        if(emails.isEmpty()) throw expired();
        UUID uid=UUID.randomUUID();
        if(db.update("""
            insert into app_user(id,email,display_name,password_hash,email_verified_at) values(?,?,?,?,now()) on conflict do nothing
            """,uid,emails.getFirst(),input.name.strip(),passwords.encode(input.password))==0)
            throw invalid("Sign in with your existing account, then accept this invitation.");
        iam.acceptIdentity(new IamService.Identity(uid,emails.getFirst(),input.name),input.token);
        return auth.session(iam.session(uid),response);
    }
}
