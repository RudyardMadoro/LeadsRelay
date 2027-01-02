package com.leadsrelay.iam;

import com.leadsrelay.iam.ServiceCatalogue.Item;

import static com.leadsrelay.iam.WorkspaceSettings.bad;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.ZoneId;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}/onboarding")
@Transactional
class OnboardingController {
    private final JdbcTemplate db;
    private final BillingStore billing;
    private final IamService iam;
    private final PipelineConfiguration pipelines;
    private final ServiceCatalogue catalogue;
    private final RoutingCatalog routing;
    private final RegistrationController registration;
    private final PlatformEvents events;
    private final WhatsAppService whatsapp;

    OnboardingController(JdbcTemplate db,IamService iam,PipelineConfiguration pipelines,ServiceCatalogue catalogue,
                         RoutingCatalog routing,RegistrationController registration,PlatformEvents events,WhatsAppService whatsapp,BillingStore billing) {
        this.billing=billing;
        this.db=db; this.iam=iam; this.pipelines=pipelines; this.catalogue=catalogue;
        this.routing=routing; this.registration=registration; this.events=events; this.whatsapp=whatsapp;
    }
    record Configuration(@Valid @NotNull RegistrationController.Profile profile,@NotBlank String timezone,
        @NotBlank String currency,@NotNull @Pattern(regexp="DD/MM/YYYY|MM/DD/YYYY|YYYY-MM-DD") String dateFormat,
        @NotNull @Pattern(regexp="12h|24h") String timeFormat,boolean automatic,
        @NotEmpty @Size(max=50) List<@Valid @NotNull Item> services,
        @Valid @NotNull PipelineConfiguration.Pipeline pipeline) {}
    record Member(@NotBlank @Size(max=200) String name,@Email @NotBlank @Size(max=320) String email,
                  @NotNull @Pattern(regexp="SALES_REPRESENTATIVE|SALES_MANAGER|WORKSPACE_ADMIN") String role,UUID team) {}
    record Invites(@NotEmpty @Size(max=30) List<@Valid @NotNull Member> members) {}
    record Progress(@Min(5) @Max(6) int completed) {}

    private IamService.Access owner(String token,UUID wid,boolean launched) {
        var user=iam.identity(token);
        var access=db.queryForList("""
            select w.lifecycle from workspace w join workspace_membership m on m.workspace_id=w.id and m.user_id=w.owner_id
            join app_user u on u.id=m.user_id where w.id=? and w.owner_id=? and m.status='ACTIVE'
              and m.role='WORKSPACE_ADMIN' and u.email_verified_at is not null and w.profile is not null for update of w
            """,String.class,wid,user.id());
        if(access.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Workspace unavailable.");
        if(launched && Set.of("ACTIVE","PENDING_APPROVAL").contains(access.getFirst())) return null;
        if(!access.getFirst().equals("ONBOARDING")) throw bad("Onboarding is unavailable for this workspace.");
        return iam.requireSetup(token,wid,"MANAGE_CONFIGURATION");
    }

    private Map<String,Object> readiness(UUID wid) {
        return db.queryForMap("""
            select w.onboarding_step>=7 as steps,
              w.profile->>'name'=w.name and w.profile->>'country'<>'' and w.profile->>'industry'<>''
                and w.profile->>'phone'<>'' and w.profile->>'email'<>'' as business,
              r.accepted_at is not null and r.terms_version is not null and r.privacy_version is not null as policies,
              r.verified_at is not null and u.email_verified_at is not null and u.suspended_at is null as verified,
              m.role='WORKSPACE_ADMIN' and m.status='ACTIVE' as owner,
              exists(select from workspace_service where workspace_id=w.id and active) as services,
              (select count(distinct category)=3 from pipeline_stage s join sales_pipeline p
                on p.workspace_id=s.workspace_id and p.id=s.pipeline_id where s.workspace_id=w.id
                and s.pipeline_id=w.default_pipeline_id and not p.archived and not s.archived
                and s.category in ('NEW','WON','LOST')) as pipeline,
              w.lifecycle='ONBOARDING' as eligible
            from workspace w join registration r on r.workspace_id=w.id join app_user u on u.id=w.owner_id
            join workspace_membership m on m.workspace_id=w.id and m.user_id=u.id where w.id=?
            """,wid);
    }

    @GetMapping
    Object get(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        owner(token,wid,false);
        var result=db.queryForMap("""
            select onboarding_step step,timezone,currency,date_format "dateFormat",time_format "timeFormat",
              automatic_routing automatic,profile::text profile from workspace where id=?
            """,wid);
        result.put("intent",PublicPricing.intent(billing,wid));
        result.put("zones",new TreeSet<>(ZoneId.getAvailableZoneIds()));
        result.put("currencies",Currency.getAvailableCurrencies().stream().map(Currency::getCurrencyCode).sorted().toList());
        result.put("services",catalogue.query(wid,null));
        result.put("pipeline",pipelines.pipelines(wid).getFirst());
        result.put("teams",db.queryForList("select id,name from team where workspace_id=? and archived_at is null",wid));
        result.put("invitations",db.queryForList("""
            select id,full_name name,email,role::text,case when accepted_at is not null then 'Accepted'
              when revoked_at is not null then 'Revoked' when expires_at<=now() then 'Expired' else 'Pending' end status
            from invitation where workspace_id=? and replaced_by is null order by created_at desc
            """,wid));
        result.put("numbers",whatsapp.available(wid));
        result.put("channels",db.queryForList("select * from channel_health where workspace_id=?",wid));
        result.put("checks",readiness(wid));
        return result;
    }

    private void advance(UUID wid,UUID user,int completed) {
        int step=db.queryForObject("select onboarding_step from workspace where id=?",Integer.class,wid);
        if(step<completed) throw bad("Complete the preceding step first.");
        if(step==completed) {
            db.update("update workspace set onboarding_step=?,progress_at=now() where id=?",step+1,wid);
            events.record(user,wid,wid,"STEP_COMPLETED",Integer.toString(step),Integer.toString(step+1),null);
        }
    }

    static void region(String timezone,String currency) {
        if(!ZoneId.getAvailableZoneIds().contains(timezone)) throw bad("Choose an IANA timezone.");
        try { Currency.getInstance(currency); }
        catch(IllegalArgumentException e) { throw bad("Choose an ISO currency code."); }
    }

    @PutMapping
    void configure(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                   @Valid @RequestBody Configuration input) {
        var actor=owner(token,wid,false);
        region(input.timezone,input.currency);
        if(input.services.stream().noneMatch(ServiceCatalogue.Item::active)) throw bad("Enable at least one service.");
        if(input.pipeline.archived() || !Objects.equals(input.pipeline.id(),
            db.queryForObject("select default_pipeline_id from workspace where id=?",UUID.class,wid))) throw bad("Select the default pipeline.");
        if(input.automatic) iam.feature(wid,"AUTOMATIC_ROUTING");
        if(iam.enabled(wid,"CUSTOM_PIPELINES")) pipelines.save(actor,wid,input.pipeline);
        else if(!input.pipeline.equals(pipelines.pipelines(wid).getFirst())) iam.feature(wid,"CUSTOM_PIPELINES");
        for(var item:input.services) catalogue.persist(actor,item);
        if(input.automatic && routing.load(wid,false).isEmpty()) {
            UUID team=db.queryForObject("select id from team where workspace_id=? and name='Sales'",UUID.class,wid);
            routing.save(actor,wid,new RoutingRules.Rule(null,0,"Sales rotation",null,1,true,false,RoutingRules.Mode.ALL,
                List.of(),RoutingRules.Strategy.ROUND_ROBIN,team,null,List.of(),null,null,null,null,null));
        }
        db.update("""
            update workspace set name=?,profile=?::jsonb,timezone=?,currency=?,date_format=?,time_format=?,
                automatic_routing=?,settings_version=settings_version+1,progress_at=now() where id=?
            """,input.profile.name(),registration.serialize(input.profile),input.timezone,input.currency,input.dateFormat,
            input.timeFormat,input.automatic,wid);
        advance(wid,actor.user().id(),4);
    }

    @PostMapping("/whatsapp/{asset}")
    Object connect(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable String asset) {
        var actor=owner(token,wid,false);
        var result=whatsapp.connectAssigned(token,wid,asset);
        boolean verified="VERIFIED".equals(result.get("verificationState"));
        events.record(actor.user().id(),wid,wid,verified?"CHANNEL_CONNECTED":"CHANNEL_VERIFICATION_FAILED",null,"WHATSAPP_CLOUD",null);
        return Map.of("verified",verified);
    }

    @PostMapping("/invitations")
    void invite(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                @Valid @RequestBody Invites input) {
        var actor=owner(token,wid,false);
        for(Member m:input.members) {
            if(actor.user().email().equalsIgnoreCase(m.email)) throw bad("You already own this workspace.");
            var sent=iam.invite(token,wid,m.email,m.role,Set.of(),m.team==null?List.of():List.of(m.team));
            db.update("update invitation set full_name=? where id=?",m.name,sent.get("id"));
            events.record(actor.user().id(),wid,(UUID)sent.get("id"),"INVITATION_ISSUED",null,m.role,null);
        }
    }
    @PostMapping("/progress")
    void progress(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                  @Valid @RequestBody Progress input) {
        advance(wid,owner(token,wid,false).user().id(),input.completed);
    }

    @PostMapping("/launch")
    Object launch(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        var actor=owner(token,wid,true);
        if(actor==null) return Map.of("status",db.queryForObject("select lifecycle from workspace where id=?",String.class,wid));
        var region=db.queryForMap("select timezone,currency from workspace where id=?",wid);
        region((String)region.get("timezone"),(String)region.get("currency"));
        if(!readiness(wid).values().stream().allMatch(Boolean.TRUE::equals)) throw bad("Complete the required launch checks first.");
        boolean manual=db.queryForObject("select manual from platform_policy for share",Boolean.class);
        String next=manual?"PENDING_APPROVAL":"ACTIVE";
        db.update("""
            update workspace set lifecycle=?,onboarding_step=8,launched_at=now(),progress_at=now(),
              lifecycle_version=lifecycle_version+1,lifecycle_at=now(),activated_at=case when ? then null else now() end where id=?
            """,next,manual,wid);
        events.record(actor.user().id(),wid,wid,"WORKSPACE_LAUNCHED","ONBOARDING",next,null);
        iam.audit(wid,actor.user().id(),"WORKSPACE_LAUNCHED","workspace",wid,Map.of("status",next),null);
        db.update("insert into notification(kind,workspace_id) values(?,?)",manual?"PENDING_APPROVAL":"WELCOME",wid);
        return Map.of("status",next);
    }
}
