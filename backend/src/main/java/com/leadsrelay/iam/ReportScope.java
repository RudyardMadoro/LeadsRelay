package com.leadsrelay.iam;

import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.MultiValueMap;
import static com.leadsrelay.iam.LeadFields.bad;

final class ReportScope {
    final IamService.Access actor;
    final Map<String,Object> args=new HashMap<>();
    final MultiValueMap<String,String> query;
    final ReportPeriod dates;
    final boolean own,team,details,money,commissions,ledger,export;
    final String bucket,recordScope;
    final int minimum;
    final boolean leaderboard;
    final Map<String,Object> settings;

    ReportScope(IamService.Access a, JdbcTemplate db, LeadAccessPolicy policy, MultiValueMap<String,String> q,
                boolean exporting,boolean commissionReport,boolean commissionAccess) {
        actor=a;
        query=q;
        export=exporting;
        ledger=commissionReport;
        settings=db.queryForMap("""
            select timezone,commissions_enabled,show_own_commission,show_leaderboard,min_sample,
            sla_minutes,stale_hours,array_to_string(age_hours,',') as bands from workspace where id=?
            """,a.workspaceId());
        boolean all=has(ledger?"COMMISSION_ALL":"REPORT_WORKSPACE");
        boolean managed=has(ledger?"COMMISSION_TEAM":"REPORT_TEAM");
        commissions=commissionAccess && (boolean)settings.get("commissions_enabled") && (has("COMMISSION_ALL")||has("COMMISSION_TEAM")
                || has("COMMISSION_OWN")&&(boolean)settings.get("show_own_commission"));
        if(ledger?!commissions:!(all||managed||has("REPORT_OWN")||has("VIEW_REPORTS"))) throw denied();
        if(export && (!has("EXPORT_DATA")||ledger&&(!has("EXPORT_FINANCIALS")||!has("COMMISSION_EXPORT")))) throw denied();
        own="mine".equals(get("scope")) || !all&&!managed;
        team=!own&&(!all||"team".equals(get("scope")));
        details=has("VIEW_SALES_DATA");
        recordScope=details?policy.leadPredicate(a,"l"):"false";
        money=has("VIEW_FINANCIALS")&&(!export||has("EXPORT_FINANCIALS"));
        leaderboard=has("VIEW_LEADERBOARD") && (!own || !managed&&!all&&(boolean)settings.get("show_leaderboard"));
        minimum=(int)settings.get("min_sample");
        ZoneId zone=ZoneId.of((String)settings.get("timezone"));
        dates=ReportPeriod.of(q.toSingleValueMap(),zone,LocalDate.now(zone));
        bucket=switch(get("interval")) {case "week" -> "week";case "month" -> "month";default -> "day";};
        args.put("wid",a.workspaceId());
        args.put("me",a.membershipId());
        args.put("zone",zone.getId());
        args.put("start",dates.at(dates.start()));
        args.put("end",dates.at(dates.end()));
        args.put("prior",dates.at(dates.previous().start()));
        args.put("sla",settings.get("sla_minutes"));
        args.put("stale",settings.get("stale_hours"));
        args.put("bands",settings.get("bands"));
    }
    static ApiException denied(){return new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Reporting access denied.");}
    boolean has(String key){return actor.permissions().contains(key);}
    String get(String key){return Objects.toString(query.getFirst(key),"");}
    String managed(String column) {
        return column+" in (select mt.team_id from manager_team mt join team t on t.workspace_id=mt.workspace_id and t.id=mt.team_id where mt.workspace_id=:wid and mt.manager_membership_id=:me and t.archived_at is null)";
    }
    String match(String key,String expr) {
        if(get(key).isBlank()) return "";
        var values=query.get(key);
        if(values.size()>100||values.stream().anyMatch(v->v.length()>600))throw bad("Narrow the filter selection.");
        args.put("f_"+key,values);
        return " and coalesce(("+expr+")::text,'Unknown') in (:f_"+key+")";
    }
    String filters() {
        String sql="l.workspace_id=:wid"+(team? " and "+managed(ledger?"e.team_id":"l.queue_team_id"):"")
            +match("channel","l.channel")+match("source","l.source")+match("marketing","l.marketing")
            +match("campaign","l.campaign")+match("campaignId","l.campaign_id")+match("adSet","l.ad_set")+match("ad","l.ad")
            +match("form","l.form")+match("team",ledger?"e.team_id":"l.queue_team_id")+match("owner","l.owner_id")
            +match("pipeline","l.pipeline_id")+match("stage","l.stage_id")+match("status","l.status")
            +match("outcome","coalesce(l.outcome,'OPEN')")+match("service",ledger?"e.service_id":"l.service_id")
            +match("loss","l.loss_reason");
        if(!get("collaborator").isBlank())sql+=" and exists(select 1 from lead_assignment ca where ca.workspace_id=:wid and ca.lead_id=l.id and ca.ended_at is null and ca.assignment_role='COLLABORATOR'"+match("collaborator","ca.membership_id")+")";
        return sql;
    }
    String grouping(String field){return "date_trunc('"+bucket+"',"+field+" at time zone :zone)::date";}
    String range(String field) {
        return field+">=:start and "+field+"<:end"+match("bucket",grouping(field));
    }
    String rep(String expr){return (own?" and "+expr+"=:me":"")+match("rep",expr);}
    boolean includeCommission() {
        return commissions && (!export||has("COMMISSION_EXPORT")&&has("EXPORT_FINANCIALS")) &&
            (has("COMMISSION_ALL")||own&&has("COMMISSION_OWN")&&(boolean)settings.get("show_own_commission")||team&&has("COMMISSION_TEAM"));
    }
}
