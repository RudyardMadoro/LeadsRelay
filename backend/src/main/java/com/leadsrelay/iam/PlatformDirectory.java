package com.leadsrelay.iam;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class PlatformDirectory {
    private final NamedParameterJdbcTemplate query;
    PlatformDirectory(JdbcTemplate db) { query=new NamedParameterJdbcTemplate(db); }

    private static final String SCOPE="""
        from business_directory b where
        (:q='' or concat_ws(' ',name,owner,email,id::text) ilike '%'||:q||'%')
        and (:country='' or lower(coalesce(country,'Unknown'))=lower(:country))
        and (:industry='' or lower(coalesce(industry,'Unknown'))=lower(:industry))
        and (:status='' or status=:status)
        and (:completion='' or (step=8)=(:completion='complete'))
        and registered>=:start and registered<:end
        """;
    private static final String AUDIT="""
        select e.occurred_at,coalesce(u.display_name,'System') actor,w.name business,e.action,
          e.previous_value,e.new_value,e.reason,e.target,e.correlation
        from platform_event e left join app_user u on e.actor=u.id left join workspace w on w.id=e.workspace_id
        """;
    private static final String HEALTH="""
        select w.name business,c.provider,c.display_name,c.environment,c.health,c.created_at,c.last_success_at,c.last_receipt_at
        from channel_health c join workspace w on w.id=c.workspace_id
        """;

    private Map<String,Object> args(Map<String,String> filters) {
        Map<String,Object> args=new HashMap<>();
        for(String key:List.of("q","status","country","industry","completion"))
            args.put(key,filters.getOrDefault(key,"").strip());
        try {
            LocalDate start=LocalDate.parse(filters.getOrDefault("start","1970-01-01"));
            LocalDate end=LocalDate.parse(filters.getOrDefault("end",LocalDate.now(ZoneOffset.UTC).toString())).plusDays(1);
            if(!end.isAfter(start)) throw new IllegalArgumentException();
            args.put("start",start.atStartOfDay().atOffset(ZoneOffset.UTC));
            args.put("end",end.atStartOfDay().atOffset(ZoneOffset.UTC));
            args.put("offset",Math.min(1000000,Math.max(0,Integer.parseInt(filters.getOrDefault("page","0"))))*25);
        } catch(RuntimeException e) { throw WorkspaceSettings.bad("Check the date range and page."); }
        return args;
    }

    Object list(String section,Map<String,String> filters) {
        var a=args(filters);
        String sort=switch(filters.getOrDefault("sort","")) {
            case "name" -> "name"; case "status" -> "status"; case "country" -> "country";
            case "step" -> "step"; default -> "registered";
        };
        String direction="asc".equals(filters.get("direction"))?" asc":" desc";
        String sql=switch(section) {
            case "businesses","registrations" -> """
                select b.*,
                  (select count(*) from workspace_membership where workspace_id=b.id) members,
                  (select count(*) from channel_health where workspace_id=b.id and health='CONNECTED') channels,
                  (select max(occurred_at) from audit_event where workspace_id=b.id) last_activity
                """+SCOPE+(section.equals("registrations")?" and not legacy":" and step>=4")+" order by "+sort+direction+",id";
            case "users" -> """
                select u.id,u.display_name name,u.email,u.email_verified_at,u.created_at,
                  case when u.suspended_at is null then 'ACTIVE' else 'SUSPENDED' end status,
                  u.last_login_at,u.account_version version,a.user_id is not null protected,
                  (select count(*) from workspace_membership where user_id=u.id) memberships
                from app_user u left join platform_admin a on a.user_id=u.id
                where concat_ws(' ',u.email,u.display_name) ilike '%'||:q||'%' order by u.created_at desc,u.id
                """;
            case "channels" -> HEALTH+" where concat_ws(' ',w.name,c.provider,c.health) ilike '%'||:q||'%' order by c.created_at desc,c.workspace_id";
            case "audit" -> AUDIT+" where concat_ws(' ',u.display_name,w.name,e.action) ilike '%'||:q||'%' order by e.occurred_at desc,e.id";
            default -> throw WorkspaceSettings.bad("Choose a platform directory.");
        };
        return query.queryForList(sql+" limit 26 offset :offset",a);
    }

    Object details(UUID id) {
        var a=Map.of("id",id);
        var result=new LinkedHashMap<String,Object>();
        result.put("overview",query.queryForList("""
            select b.*,w.timezone,w.currency,coalesce(w.profile,r.profile)->>'phone' phone,
                coalesce(w.profile,r.profile)->>'email' contact,r.verified_at,r.failed_at,r.expires_at
            from business_directory b left join workspace w on b.id=w.id
            left join registration r on r.workspace_id=w.id or r.id=b.id and r.workspace_id is null where b.id=:id
            """,a));
        result.put("people",query.queryForList("""
            select u.display_name name,u.email,m.role::text,m.status::text,u.last_login_at
            from workspace_membership m join app_user u on m.user_id=u.id where m.workspace_id=:id
            union all select full_name,email,role::text,case when revoked_at is not null then 'REVOKED'
              when expires_at<=now() then 'EXPIRED' else 'INVITED' end,null
            from invitation where workspace_id=:id and accepted_at is null order by name limit 200
            """,a));
        result.put("channels",query.queryForList(HEALTH+" where c.workspace_id=:id",a));
        result.put("usage",query.queryForList("""
            select (select count(*) from workspace_membership where workspace_id=:id) users,
              (select count(*) from lead where workspace_id=:id) leads,
              (select count(*) from conversation where workspace_id=:id) conversations,
              (select count(*) from conversation_message where workspace_id=:id) messages,
              (select count(*) from channel_health where workspace_id=:id and health='CONNECTED') channels
            """,a));
        result.put("audit",query.queryForList(AUDIT+" where e.workspace_id=:id or e.target=:id order by e.occurred_at desc limit 100",a));
        return result;
    }

    Object overview(Map<String,String> filters) {
        var a=args(filters);
        var result=new LinkedHashMap<String,Object>();
        String cohort="with cohort as (select * "+SCOPE+") ";
        result.put("summary",query.queryForMap(cohort+"""
            select count(*) filter(where step>=4) businesses,count(*) filter(where status='ACTIVE') active,
              count(*) filter(where status='PENDING_VERIFICATION') pending_verification,
              count(*) filter(where status='ONBOARDING') onboarding,count(*) filter(where status='PENDING_APPROVAL') pending_approval,
              count(*) filter(where status='SUSPENDED') suspended,
              count(*) filter(where not legacy and registered>=date_trunc('month',now(),'UTC')) this_month,
              count(*) filter(where not legacy and registered>=date_trunc('month',now(),'UTC')-interval '1 month'
                and registered<date_trunc('month',now(),'UTC')) previous_month,
              (select count(*) from app_user) platform_users,
              (select count(*) from channel_health c join cohort b on b.id=c.workspace_id where health='CONNECTED') connected_channels,
              round(100.0*count(*) filter(where completed)/nullif(count(*) filter(where not legacy),0),1) completion_percent
            from cohort
            """,a));
        for(String key:List.of("industry","country","status"))
            result.put(key,query.queryForList(cohort+"select coalesce("+key+",'Unknown') label,count(*) value from cohort group by 1 order by 2 desc limit 15",a));
        for(String field:List.of("registered","activated_at"))
            result.put(field,query.queryForList(cohort+"select to_char("+field+" at time zone 'UTC','YYYY-MM-DD') label,count(*) value from cohort where not legacy and "+field+" is not null group by 1 order by 1 desc limit 30",a));
        result.put("funnel",query.queryForList(cohort+"""
            select s label,count(*) filter(where step>=s and not legacy) value
            from generate_series(2,8) s left join cohort on true group by s order by s
            """,a));
        result.put("adoption",query.queryForList(cohort+"""
            select provider label,count(distinct workspace_id) value from channel_health join cohort on workspace_id=id
            where health='CONNECTED' group by provider
            """,a));
        result.put("activity",query.queryForList(cohort+"""
            select name,status,registered,step from (
              select *,row_number() over(partition by status order by coalesce(lifecycle_at,registered) desc) pos from cohort
            ) ranked where pos<=3 order by registered desc
            """,a));
        result.put("issues",query.queryForList(cohort+HEALTH+" join cohort b on b.id=w.id where health in ('ACTION_REQUIRED','SETUP_REQUIRED') limit 5",a));
        result.put("actions",query.queryForList(AUDIT+" where exists(select from platform_admin where user_id=e.actor) order by occurred_at desc limit 5",a));
        return result;
    }
}
