package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/acquisition")
class AcquisitionController {
    private final BillingStore b;
    private final PlatformSecurity security;
    private final PlatformEvents audit;
    private final MarketingWorker worker;
    AcquisitionController(BillingStore b,PlatformSecurity security,PlatformEvents audit,MarketingWorker worker){
        this.b=b;this.security=security;this.audit=audit;this.worker=worker;
    }
    private static final String PHONE="|\\+[1-9][0-9]{7,14}";
    record Settings(@Positive long revision,@Email @Size(max=254) String sales,
                    @Pattern(regexp=PHONE) String phone,@Pattern(regexp=PHONE) String whatsapp,
                    @Pattern(regexp="|https://(www\\.)?(linkedin\\.com/company|facebook\\.com|instagram\\.com)/[\\w.-]+/?") String social,
                    boolean analytics,boolean marketing,@Min(7) @Max(730) int retention_days,UUID workspace_id,
                    UUID contact_service,UUID demo_service,@Min(0) @Max(720) int follow_up_hours,
                    @NotBlank @Size(max=500) String reason) {}

    @GetMapping("/settings")
    Object settings(@CookieValue(name=IamService.COOKIE,required=false) String token){
        security.require(token,false);
        return Map.of("settings",b.one("select * from marketing_settings"),
            "options",b.rows("""
                select w.id workspace,w.name business,s.id,s.name from workspace w
                join workspace_service s on s.workspace_id=w.id and s.active
                where w.lifecycle='ACTIVE' and w.id::text=? order by s.name
                """,worker.allowed),"worker",worker.enabled);
    }
    @PutMapping("/settings") @Transactional
    public void change(@CookieValue(name=IamService.COOKIE,required=false) String token,@Valid @RequestBody Settings s){
        UUID actor=security.require(token,true);
        if(s.workspace_id==null) validate(s.contact_service==null && s.demo_service==null,"Choose the sales workspace.");
        else {
            validate(s.workspace_id.toString().equals(worker.allowed),"Select the approved sales workspace.");
            for(UUID service:new UUID[]{s.contact_service,s.demo_service}){
                validate(service!=null && b.db.queryForObject("""
                    select exists(select from workspace_service s join workspace w on w.id=s.workspace_id
                      where w.lifecycle='ACTIVE' and w.id=? and s.id=? and s.active)
                    """,Boolean.class,s.workspace_id,service),"Choose an active sales service for each form.");
            }
        }
        var old=b.one("select * from marketing_settings for update");
        if(b.db.update("""
            update marketing_settings set sales=?,phone=?,whatsapp=?,social=?,analytics=?,marketing=?,retention_days=?,
              workspace_id=?,contact_service=?,demo_service=?,follow_up_hours=?,revision=revision+1 where revision=?
            """,s.sales,s.phone,s.whatsapp,s.social,s.analytics,s.marketing,s.retention_days,
            s.workspace_id,s.contact_service,s.demo_service,s.follow_up_hours,s.revision)!=1)throw conflict("Refresh the settings and try again.");
        if(s.workspace_id!=null)b.db.update("update marketing_enquiry set due_at=now() where status='PENDING'");
        audit.record(actor,null,null,"MARKETING_SETTINGS",old.toString(),b.one("select * from marketing_settings").toString(),s.reason);
    }
    @PostMapping("/enquiries/{id}/retry") @Transactional
    public void retry(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id){
        UUID actor=security.require(token,true);
        if(b.db.update("update marketing_enquiry set due_at=now(),status='PENDING',issue=null,attempts=0 where id=? and status<>'PROCESSED'",id)>0)
            audit.record(actor,null,id,"WEBSITE_RETRY",null,"PENDING",null);
    }
    @GetMapping("/enquiries/{id}")
    Object detail(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID id){
        UUID actor=security.require(token,false);
        var entry=b.one("""
            select id,details,kind,source,submitted,plan_code,attribution,privacy_version,marketing_consent,status,issue,attempts,
              processed_at,task_due,task_id is not null as task_created from marketing_enquiry where id=?
            """,id);
        audit.record(actor,null,id,"WEBSITE_ENQUIRY_VIEWED",null,null,null);
        return entry;
    }

    record Filters(LocalDate start,LocalDate end,@Size(max=80) String source,@Size(max=80) String campaign,
                   @Size(max=100) String country,@Size(max=40) String plan,@Size(max=30) String status,
                   @Pattern(regexp="|DEMO|CONTACT") String kind,@Min(0) @Max(1000000) Integer page){}
    private record Scope(String sql,List<Object> args){
        Object[] params(){return args.toArray();}
    }
    private Scope scope(Filters f,String date,String country,String plan,String status,String kind){
        StringBuilder sql=new StringBuilder(" where true");
        List<Object> args=new ArrayList<>();
        if(f.start!=null){sql.append(" and "+date+">=?");args.add(f.start.atStartOfDay().atOffset(java.time.ZoneOffset.UTC));}
        if(f.end!=null){sql.append(" and "+date+"<?");args.add(f.end.plusDays(1).atStartOfDay().atOffset(java.time.ZoneOffset.UTC));}
        String[] fields={"attribution#>>'{first,source}'","attribution#>>'{first,campaign}'",country,plan,status,kind};
        String[] values={f.source,f.campaign,f.country,f.plan,f.status,f.kind};
        for(int i=0;i<fields.length;i++){
            if(fields[i]!=null && values[i]!=null && !values[i].isBlank()){
                sql.append(" and lower("+fields[i]+")=lower(?)");args.add(values[i].strip());
            }
        }
        return new Scope(sql.toString(),args);
    }

    @GetMapping("/enquiries")
    Object list(@CookieValue(name=IamService.COOKIE,required=false) String token,@Valid @ModelAttribute Filters f){
        security.require(token,false);
        var s=scope(f,"submitted","details->>'country'","plan_code",null,"kind");
        int page=Objects.requireNonNullElse(f.page,0);
        return Map.of("total",b.db.queryForObject("select count(*) from marketing_enquiry"+s.sql,Long.class,s.params()),
            "rows",b.rows("""
                select id,submitted,kind,source,plan_code,details->>'business' business,status,issue,
                  attribution#>>'{first,source}' as campaign_source from marketing_enquiry
                """+s.sql+" order by submitted desc,id limit 20 offset "+page*20,s.params()));
    }

    private static final String COHORT="""
        with cohort as (
          select r.id,r.workspace_id,r.created_at,r.accepted_at,r.verified_at,d.launched_at,d.activated_at,
            v.code,attribution#>>'{first,source}' as source
          from registration r left join plan_version v on v.id=r.intended_version
          join business_directory d on d.id=coalesce(r.workspace_id,r.id)
        """;
    private Map<String,JsonNode> metrics(Filters f){
        var result=new LinkedHashMap<String,JsonNode>();
        var r=scope(f,"r.created_at","d.country","v.code","d.status",null);
        var e=scope(f,"submitted","details->>'country'","plan_code",null,null);
        var visits=scope(f,"occurred_at",null,"plan_code",null,null);
        result.put("registration",b.one(COHORT+r.sql+"""
            )
            select count(*) starts,count(accepted_at) registrations,count(verified_at) verified,
              count(launched_at) onboarded,count(activated_at) activated,
              (select count(*) from channel_health h join cohort c on c.workspace_id=h.workspace_id where health='CONNECTED') connected_channels,
              count(*) filter(where exists(select from subscription_history h where h.workspace_id=c.workspace_id and h.action='TRIAL_STARTED')) trials,
              count(*) filter(where paid.action='TRIAL_CONVERTED') trial_to_paid,
              count(*) filter(where paid.action='ACTIVATED') direct_paid
            from cohort c left join lateral (
              select h.action from subscription_history h where h.workspace_id=c.workspace_id
                and h.action in ('TRIAL_CONVERTED','ACTIVATED') and (h.contract->>'price')::numeric>0
                and exists(select from billing_payment p join invoice i on i.id=p.invoice_id and i.workspace_id=p.workspace_id
                  where p.workspace_id=h.workspace_id and p.status='APPROVED' and p.provider<>'SANDBOX'
                    and (p.provider='MANUAL' or (p.environment='LIVE' and p.verified_at is not null))
                    and i.status='PAID' and i.total>0 and i.plan_id::text=h.contract->>'plan_id'
                    and h.reason='Settled '||i.number
                    and i.issued<=h.occurred_at)
              order by h.id limit 1
            ) paid on true
            """,r.params()));
        result.put("enquiries",b.one("select count(*) filter(where kind='DEMO') demos,count(*) filter(where kind='CONTACT') contacts from marketing_enquiry"+e.sql,e.params()));
        boolean available=b.db.queryForObject("select analytics or exists(select from marketing_visit) from marketing_settings",Boolean.class);
        if(available)result.put("traffic",b.one("""
            select count(distinct visitor) visitors,count(*) filter(where event='PRICING_VIEWED') pricing_views,
              count(*) filter(where event='PLAN_SELECTED') plan_clicks from marketing_visit
            """+visits.sql,visits.params()));
        return result;
    }
    @GetMapping("/overview")
    Object overview(@CookieValue(name=IamService.COOKIE,required=false) String token,@Valid @ModelAttribute Filters f){
        security.require(token,false);
        var r=scope(f,"r.created_at","d.country","v.code","d.status",null);
        String cohort=COHORT+r.sql+") ";
        var result=new LinkedHashMap<String,Object>();
        result.put("metrics",metrics(f));
        result.put("sources",b.rows(cohort+"select coalesce(nullif(source,''),'Unattributed') label,count(*) value from cohort group by 1 order by 2 desc,1 limit 20",r.params()));
        result.put("plans",b.rows(cohort+"select coalesce(code,'No selection') label,count(*) value from cohort group by 1 order by 2 desc,1",r.params()));
        result.put("trend",b.rows(cohort+"select (created_at at time zone 'UTC')::date label,count(*) value from cohort group by 1 order by 1 desc limit 30",r.params()));
        result.put("routing",worker.enabled && b.db.queryForObject("""
            select exists(select from marketing_settings m join workspace w on w.id=m.workspace_id and w.lifecycle='ACTIVE'
              join workspace_service c on c.workspace_id=w.id and c.id=m.contact_service and c.active
              join workspace_service d on d.workspace_id=w.id and d.id=m.demo_service and d.active
              where w.id::text=?)
            """,Boolean.class,worker.allowed));
        return result;
    }
    @GetMapping("/export")
    ResponseEntity<byte[]> export(@CookieValue(name=IamService.COOKIE,required=false) String token,@Valid @ModelAttribute Filters f){
        UUID actor=security.require(token,true);
        StringBuilder csv=new StringBuilder("Group,Metric,Count\r\n");
        metrics(f).forEach((group,data)->data.fields().forEachRemaining(entry->
            csv.append(group).append(',').append(entry.getKey()).append(',').append(entry.getValue().asLong()).append("\r\n")));
        audit.record(actor,null,null,"ACQUISITION_EXPORTED",null,null,null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/csv"))
            .header("Content-Disposition","attachment; filename=acquisition.csv").body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }
}
