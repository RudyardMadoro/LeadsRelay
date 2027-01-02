package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/public")
class MarketingController {
    private final BillingStore b;
    private final PublicPricing pricing;
    private final MarketingAttribution tracking;
    private final PlatformEvents events;
    @Value("${app.privacy-version:}") String privacy;
    MarketingController(BillingStore b,PublicPricing pricing,MarketingAttribution tracking,PlatformEvents events) {
        this.b=b;this.pricing=pricing;this.tracking=tracking;this.events=events;
    }
    @GetMapping("/pricing")
    ResponseEntity<PublicPricing.Catalogue> pricing() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pricing.catalogue());
    }
    @GetMapping("/website")
    Object website(){
        var info=b.db.queryForMap("""
            select sales,phone,whatsapp,social,analytics,marketing,
            case when support not like '%.test' then support end as support
            from marketing_settings cross join platform_policy
            """);
        info.put("privacyVersion",version());
        return info;
    }
    private String version(){return privacy.isBlank()?"draft-1":privacy;}
    @PostMapping("/visits") @ResponseStatus(HttpStatus.NO_CONTENT)
    void visit(@Valid @RequestBody MarketingAttribution.Visit visit){
        validate(visit.plan()==null || visit.page().equals("/pricing") && pricing.visible(visit.plan()),"Invalid plan selection.");
        tracking.record(visit);
    }
    private static final String TEXT="[^<>\\p{Cntrl}]*";
    record Details(@NotBlank @Size(max=120) @Pattern(regexp=TEXT) String name,
                   @NotBlank @Size(max=180) @Pattern(regexp=TEXT) String business,
                   @NotBlank @Email @Size(max=254) @Pattern(regexp="[^<>\\s@]+@[^<>\\s@]+\\.[^<>\\s@]+") String email,
                   @Pattern(regexp="|\\+[1-9][0-9]{7,14}") String phone,
                   @Size(max=80) @Pattern(regexp=TEXT) String country,@Size(max=80) @Pattern(regexp=TEXT) String industry,
                   @Min(1) @Max(10000000) Integer teamSize,@Min(0) @Max(100000000) Integer volume,
                   @NotNull @Pattern(regexp="Email|Phone|WhatsApp") String channel,
                   LocalDate date,LocalTime time,@Size(max=60) @Pattern(regexp="[a-zA-Z0-9_+./-]*") String zone,
                   @Size(max=2000) @Pattern(regexp="[^<>\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]*") String message) {}
    record Submission(@NotNull UUID requestId,@Valid @NotNull Details details,@Size(max=0) String website,
                      @Pattern(regexp="[A-Z][A-Z0-9_]{1,39}") String plan,@AssertTrue boolean privacyAccepted,
                      @NotBlank @Size(max=100) String privacyVersion,boolean marketingConsent,
                      @Valid MarketingAttribution.Attribution attribution) {}

    @PostMapping("/contact-enquiries") @Transactional @ResponseStatus(HttpStatus.ACCEPTED)
    public void contact(@RequestBody @Valid Submission s){submit(s,false);}
    @PostMapping("/demo-requests") @Transactional @ResponseStatus(HttpStatus.ACCEPTED)
    public void demo(@RequestBody @Valid Submission s){submit(s,true);}

    private void submit(Submission s,boolean demo){
        var d=s.details;
        if(b.db.queryForObject("select exists(select from marketing_enquiry where request_key=?)",Boolean.class,s.requestId))return;
        events.limit("enquiry:"+LeadService.email(d.email),5);
        validate(version().equals(s.privacyVersion),"Refresh and review the current privacy policy.");
        validate(!s.marketingConsent || b.db.queryForObject("select marketing from marketing_settings",Boolean.class),
            "Optional marketing is unavailable. Refresh and try again.");
        validate(d.channel.equals("Email") || LeadService.phone(d.phone)!=null,"Enter a phone number with country code.");
        validate(s.plan==null || pricing.visible(s.plan),"Select a currently available plan.");
        if(demo){
            validate(d.date!=null && d.time!=null && d.zone!=null && ZoneId.getAvailableZoneIds().contains(d.zone),"Choose a date, time and time zone.");
            var local=LocalDateTime.of(d.date,d.time);
            var when=local.atZone(ZoneId.of(d.zone));
            validate(when.toLocalDateTime().equals(local) && when.toInstant().isAfter(b.clock.instant())
                && when.toInstant().isBefore(b.clock.instant().plus(Duration.ofDays(366))),"Request a future time within the next year.");
        } else validate(d.date==null && d.time==null,"Use the demonstration form for appointment requests.");
        String source=demo?"WEBSITE_DEMO":"ENTERPRISE".equals(s.plan)?"WEBSITE_ENTERPRISE":s.plan!=null?"WEBSITE_PRICING":"WEBSITE_CONTACT";
        UUID id=UUID.randomUUID();
        if(b.db.update("""
            insert into marketing_enquiry(id,request_key,kind,source,plan_code,details,privacy_version,marketing_consent,attribution)
            values(?,?,?,?,?,?::jsonb,?,?,?::jsonb) on conflict(request_key) do nothing
            """,id,s.requestId,demo?"DEMO":"CONTACT",source,s.plan,b.json.valueToTree(d).toString(),
            s.privacyVersion,s.marketingConsent,tracking.accepted(s.attribution))==1) {
            b.db.update("insert into notification(kind,enquiry_id) values('WEBSITE',?)",id);
        }
    }
}
