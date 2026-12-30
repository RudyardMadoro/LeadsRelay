package com.leadsrelay.iam;

import java.util.*;
import static com.leadsrelay.iam.LeadFields.bad;

/** Each definition names its grain, date basis, projection and an allow-listed population.
 * Detail, chart, card and download all use the same WHERE clause. */
final class ReportSql {
    record Query(String basis,String select,String from,String group,String totals,String order) {
        String rows(){return "select "+select+" "+from+" "+group;}
        String summary(){return "select "+totals+" "+from;}
    }
    private final ReportScope s;
    private final String base;
    private static final String LEADS="""
        count(*) as total,count(*) filter(where l.status='NEW') as new_leads,
        count(*) filter(where l.outcome is null) as open,count(*) filter(where l.owner_id is null) as unassigned,
        count(*) filter(where l.contacted) as contacted,count(*) filter(where l.qualified) as qualified,
        count(*) filter(where l.outcome='WON') as won,count(*) filter(where l.outcome='LOST') as lost,
        %s
        round(100.0*count(*) filter(where l.outcome='WON')/nullif(count(l.outcome),0),2) as win_pct,
        round(sum(l.elapsed)/nullif(sum(l.samples),0),1) as response_seconds,
        round(avg(l.win_hours),2) as conversion_hours,count(*) filter(where l.waiting) as awaiting,
        count(*) filter(where l.follow_up is not null) as follow_ups,
        count(*) filter(where l.outcome is null and l.entered < now()-:stale*interval '1 hour') as stale
        """;
    private static final String TASKS="""
        count(*) as total,count(*) filter(where t.status='CANCELLED') as cancelled,
        count(*) filter(where t.status='COMPLETED') as completed,count(*) filter(where t.status='OPEN') as outstanding,
        count(*) filter(where t.status='OPEN' and t.due_at<now()) as overdue,
        count(*) filter(where t.status='OPEN' and t.due_at>=now()) as upcoming,
        count(*) filter(where t.status='OPEN' and (t.due_at at time zone :zone)::date=(now() at time zone :zone)::date) as due_today,
        count(*) filter(where t.status='OPEN' and date_trunc('week',t.due_at at time zone :zone)=date_trunc('week',now() at time zone :zone)) as due_week,
        count(*) filter(where t.status='COMPLETED' and t.completed_at<=t.due_at) as on_time,
        count(*) filter(where t.status='COMPLETED' and t.completed_at>t.due_at) as late,
        round(avg(extract(epoch from t.completed_at-t.created_at)/3600) filter(where t.status='COMPLETED'),2) as completion_hours,
        round(100.0*count(*) filter(where t.status='COMPLETED')/nullif(count(*) filter(where t.status<>'CANCELLED'),0),2) as completion_pct,
        round(100.0*count(*) filter(where t.status='OPEN' and t.due_at<now())/nullif(count(*) filter(where t.status<>'CANCELLED'),0),2) as overdue_pct
        """;
    private static final String RESPONSES="""
        count(*) as conversations,count(*) filter(where r.seconds is null) as unanswered,
        round(avg(r.seconds),1) as average_seconds,round(min(r.seconds),1) as fastest_seconds,round(max(r.seconds),1) as slowest_seconds,
        round((percentile_cont(0.5) within group(order by r.seconds))::numeric,1) as median_seconds,
        round((percentile_cont(0.9) within group(order by r.seconds))::numeric,1) as p90_seconds,
        count(*) filter(where sla.state='Breach') as breaches,
        round(100.0*count(*) filter(where sla.state='Met')/nullif(count(*) filter(where sla.state<>'Waiting'),0),2) as sla_pct
        """;
    private static final String AGE="extract(epoch from now()-l.entered)/3600";
    private static final String BAND="width_bucket("+AGE+",string_to_array(:bands,',')::numeric[])";
    private static final String LINK="l.id as lead_id,l.title as lead";
    ReportSql(ReportScope scope) {
        s=scope;
        base=" from report_lead l ";
    }
    private String visible(){return " and "+s.recordScope;}
    private String date(String time){return " and "+s.range(time);}
    private boolean cohort(){return "cohort".equals(s.get("basis"));}
    private String eventDate(String field){return date(cohort()?"l.created_at":field);}
    private String eventBasis(String text){return cohort()?"Lead creation · cohort lifetime":text;}
    private String owner(){return s.rep("coalesce(l.credit,case when l.outcome is null then l.owner_id end)");}
    private String metric(Map<String,String> rules) {
        String key=s.get("metric");
        if(key.isBlank())return "";
        if(!rules.containsKey(key))throw bad("Choose a valid metric for this report.");
        return " and ("+rules.get(key)+")";
    }
    private String dimensions(){return s.filters()+s.match("method","l.method");}
    private String leadMetric() {
        return metric(Map.ofEntries(
            Map.entry("new_leads","l.status='NEW'"),Map.entry("open","l.outcome is null"),Map.entry("unassigned","l.owner_id is null"),
            Map.entry("qualified","l.qualified"),Map.entry("contacted","l.contacted"),Map.entry("won","l.outcome='WON'"),
            Map.entry("lost","l.outcome='LOST'"),Map.entry("awaiting","l.waiting"),Map.entry("follow_ups","l.follow_up is not null"),
            Map.entry("stale","l.outcome is null and l.entered<now()-:stale*interval '1 hour'"),
            Map.entry("responses","l.samples>0"),Map.entry("assigned","l.owner_id is not null"),
            Map.entry("valued",s.money?"l.deal is not null":"false")));
    }
    // A map per currency avoids adding different units. JSON text remains one CSV field.
    static String amounts(String value,String currency,String filter,boolean average) {
        return "(select jsonb_object_agg(code,n)::text from (select code,"+(average?"round(avg(v),4)":"sum(v)")+
            " n from unnest(array_agg("+currency+") filter(where "+filter+"),array_agg("+value+") filter(where "+filter+
            ")) x(code,v) where code is not null and v is not null group by code) amounts)";
    }
    private String values() {
        return !s.money?"":","+amounts("l.deal","l.currency","true",false)+" as won_value,"+
            amounts("l.deal","l.currency","true",true)+" as average_value";
    }
    Query build(String name) {
        return switch(name) {
            case "tasks","task-trend","task-groups" -> tasks(name);
            case "response-times","response-trend" -> responses(name);
            case "stage-ageing","age-summary","age-bands","stage-history","progression","visits" -> ageing(name);
            case "handovers","handover-groups" -> handovers(name);
            case "sales","leaderboard" -> sales(name);
            case "commissions","commission-groups" -> ledger(name);
            case "overview","leads","channels","campaigns","pipeline","volume","conversions","losses","services","teams","outcomes","contacts","assignments" -> leads(name);
            default -> throw bad("Unknown report.");
        };
    }
    private Query leads(String name) {
        boolean closed=name.equals("outcomes")||s.get("basis").equals("closed");
        boolean assigned=name.equals("assignments")||s.get("basis").equals("assigned");
        String clock=closed?"l.closed_at":assigned?"l.assigned":"l.created_at";
        String basis=closed?"Latest close":assigned?"Current assignment":"Lead creation";
        boolean handled=name.equals("assignments")&&cohort();
        if(handled){clock="l.created_at";basis="Lead creation · assigned at any point";}
        String participation=handled?" and exists(select 1 from lead_assignment ah where ah.workspace_id=l.workspace_id and ah.lead_id=l.id and ah.assignment_role='PRIMARY'"+
            s.rep("ah.membership_id")+")":assigned?s.rep("l.owner_id"):owner();
        String from=base+" where "+dimensions()+date(clock)+participation+leadMetric();
        String stats=LEADS.formatted(closed?"":"round(100.0*count(*) filter(where l.outcome='WON')/nullif(count(*),0),2) as conversion_pct,")+values();
        String keys=switch(name) {
            case "channels" -> "l.channel";
            case "campaigns" -> "l.campaign,l.campaign_id,l.ad_set,l.ad_set_name,l.ad,l.ad_name,l.form,l.channel";
            case "pipeline" -> "l.pipeline,l.stage,l.stage_id,l.display_order";
            case "volume","conversions","outcomes" -> s.grouping(clock)+" as period";
            case "services" -> "l.service,l.service_id";
            case "teams" -> "l.team,l.queue_team_id";
            case "losses" -> "l.loss_reason";
            default -> "";
        };
        if(name.equals("losses"))from+=" and l.outcome='LOST'";
        if(name.equals("contacts")) {
            from+=" and l.source='MANUAL'";
            stats="count(*) as total,count(l.contact_seconds) as recorded,round(avg(l.contact_seconds),1) as contact_seconds";
        }
        if(name.equals("overview"))return new Query(basis,stats,from,"",stats,"total desc");
        if(!keys.isEmpty())return grouped(basis,keys,stats,from,name.equals("pipeline")?"pipeline,display_order":keys.contains("period")?"period":"total desc");
        String fields=LINK+",l.created_at,l.channel,l.source,l.marketing,l.campaign,l.service,l.pipeline,l.stage,l.owner,l.assigned,l.outcome,l.closed_at,"+
            "(select name from report_member where workspace_id=:wid and id=l.credit) as owner_at_close,"+
            "(select name from report_member where workspace_id=:wid and id=l.original_id) as original_owner,"+
            "l.loss_reason,l.follow_up,l.entered,round(l.response_seconds,1) as response_seconds,round(l.win_hours,2) as conversion_hours"+
            (name.equals("contacts")?",round(l.contact_seconds,1) as contact_seconds":"")+
            (s.money?",l.deal,l.currency,l.reference":"")+(s.has("COMMISSION_CONFIGURE")?",l.decision":"");
        return new Query(basis,fields,from+visible(),"",stats,clock.substring(2)+" desc");
    }
    private Query grouped(String basis,String keys,String stats,String from,String order) {
        int count=1,depth=0;
        for(char c:keys.toCharArray()){
            if(c=='(')depth++;
            else if(c==')')depth--;
            else if(c==','&&depth==0)count++;
        }
        String positions=java.util.stream.IntStream.rangeClosed(1,count).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(","));
        return new Query(basis,keys+","+stats,from,"group by "+positions,stats,order);
    }
    private Query tasks(String name) {
        String from=base+" join follow_up_task t on t.workspace_id=l.workspace_id and t.lead_id=l.id "+
            "join report_member m on m.workspace_id=t.workspace_id and m.id=t.assignee_membership_id where "+dimensions()+eventDate("t.due_at")+
            s.rep("t.assignee_membership_id")+s.match("type","t.task_type")+metric(Map.ofEntries(
            Map.entry("cancelled","t.status='CANCELLED'"),Map.entry("completed","t.status='COMPLETED'"),Map.entry("outstanding","t.status='OPEN'"),
            Map.entry("overdue","t.status='OPEN' and t.due_at<now()"),Map.entry("upcoming","t.status='OPEN' and t.due_at>=now()"),
            Map.entry("due_today","t.status='OPEN' and (t.due_at at time zone :zone)::date=(now() at time zone :zone)::date"),
            Map.entry("due_week","t.status='OPEN' and date_trunc('week',t.due_at at time zone :zone)=date_trunc('week',now() at time zone :zone)"),
            Map.entry("on_time","t.status='COMPLETED' and t.completed_at<=t.due_at"),Map.entry("late","t.status='COMPLETED' and t.completed_at>t.due_at")));
        if(!name.equals("tasks")){
            String key=name.equals("task-trend")?s.grouping(cohort()?"l.created_at":"t.due_at")+" as period":switch(s.get("group")){
                case "team" -> "l.team,l.queue_team_id"; case "service" -> "l.service,l.service_id";
                case "type" -> "t.task_type"; default -> "m.name as representative,m.id as rep_id";};
            return grouped(eventBasis("Task due"),key,TASKS,from,key.contains("period")?"period":"total desc");
        }
        return new Query(eventBasis("Task due"),"t.title,"+LINK+",m.name as representative,t.task_type,t.created_at,t.due_at,t.completed_at,t.status,t.priority,"+
            "case when t.status='OPEN' then greatest(0,round(extract(epoch from now()-t.due_at)/86400,2)) end as days_overdue,t.id as task_id",
            from+visible(),"",TASKS,"due_at");
    }
    private Query responses(String name) {
        String from=base+"""
            join report_response r on r.workspace_id=l.workspace_id and r.lead_id=l.id
            left join report_member m on m.workspace_id=r.workspace_id and m.id=r.responder
            cross join lateral (select case when coalesce(r.responded,now())>r.received+:sla*interval '1 minute' then 'Breach'
                when r.responded is null then 'Waiting' else 'Met' end as state) sla
            where
            """+dimensions()+eventDate("r.received")+s.rep(cohort()?"r.responder":"coalesce(r.responder,l.owner_id)")+
            s.match("medium","r.medium")+metric(Map.of("unanswered","r.seconds is null","answered","r.seconds is not null","breaches","sla.state='Breach'"));
        String basis=eventBasis("First inbound · elapsed time");
        if(name.equals("response-trend"))return grouped(basis,s.grouping(cohort()?"l.created_at":"r.received")+" as period",RESPONSES,from,"period");
        return new Query(basis,LINK+",r.conversation_id,r.medium,l.owner,m.name as responder,r.received,r.responded,round(r.seconds,1) as seconds,:sla as target_minutes,sla.state as sla",
            from+visible(),"",RESPONSES,"received desc");
    }
    private Query ageing(String name) {
        String from=base+" where "+dimensions()+date("l.created_at")+owner()+("progression".equals(name)?"":leadMetric());
        if(Set.of("stage-history","visits","progression").contains(name)) {
            boolean progress=name.equals("progression");
            String basis=progress?"Lead creation · distinct stage reach":"Stage entry · completed visits";
            from=base+" join report_stage_visit v on v.workspace_id=l.workspace_id and v.lead_id=l.id "+
                "join pipeline_stage ps on ps.workspace_id=v.workspace_id and ps.id::text=v.stage_key where "+dimensions()+owner()+
                s.match("enteredStage","v.stage_key")+date(progress?"l.created_at":"v.entered");
            String duration="extract(epoch from v.exited-v.entered)/3600";
            if(progress) {
                String next="exists(select 1 from report_stage_visit nx where nx.workspace_id=:wid and nx.lead_id=l.id and nx.entered>v.entered"+
                    s.match("target","nx.stage_key")+" and nx.stage_key<>v.stage_key)";
                String stats="count(distinct l.id) as reached,count(distinct l.id) filter(where "+next+") as progressed,"+
                    "round(100.0*count(distinct l.id) filter(where "+next+")/nullif(count(distinct l.id),0),2) as progression_pct";
                if("records".equals(s.get("view")))return new Query(basis,"distinct "+LINK+",l.created_at",from+visible()+("progressed".equals(s.get("metric"))?" and "+next:""),"",stats,"created_at desc");
                return grouped(basis,"l.pipeline,ps.name as stage,ps.id as entered_stage,ps.display_order",stats,from,"pipeline,display_order");
            }
            from+=" and v.exited>=v.entered";
            if(name.equals("visits"))return new Query(basis,LINK+",ps.name as stage,v.entered,v.exited,round("+duration+",2) as hours",from+visible(),"",durationStats(duration),"entered desc");
            return grouped(basis,"l.pipeline,ps.name as stage,ps.id as entered_stage",durationStats(duration),from,"average_hours desc");
        }
        if(!"true".equals(s.get("closed")))from+=" and l.outcome is null";
        from+=s.match("band",BAND);
        String stats=durationStats(AGE)+",count(*) filter(where l.entered is null) as unknown,count(*) filter(where "+AGE+">=:stale) as stale";
        if(name.equals("age-summary"))return grouped("Lead creation · current stage","l.pipeline,l.stage,l.stage_id",stats,from,"longest_hours desc");
        if(name.equals("age-bands"))return grouped("Lead creation · current stage","l.pipeline,l.stage,l.stage_id,"+BAND+" as band",stats,from,"pipeline,stage,band");
        return new Query("Lead creation · current stage",LINK+",l.stage,l.entered,round("+AGE+",2) as hours,round(extract(epoch from now()-l.created_at)/3600,2) as lead_hours,l.owner,l.latest,l.follow_up,"+BAND+" as band",from+visible(),"",stats,"hours desc");
    }
    private String durationStats(String value){
        return "count(*) as total,round(avg("+value+"),2) as average_hours,round((percentile_cont(0.5) within group(order by "+
            value+"))::numeric,2) as median_hours,round(max("+value+"),2) as longest_hours";
    }
    private Query handovers(String name) {
        String from=base+"""
            join report_assignment h on h.workspace_id=l.workspace_id and h.lead_id=l.id
            join report_member m on m.workspace_id=h.workspace_id and m.id=h.membership_id
            left join report_member p on p.workspace_id=h.workspace_id and p.id=h.previous_id
            left join app_user u on u.id=h.assigned_by
            left join lateral (select event_type,occurred_at from lead_activity x where x.workspace_id=l.workspace_id and x.lead_id=l.id
              and x.event_type in ('LEAD_WON','LEAD_LOST') and x.occurred_at>h.started_at order by x.occurred_at,x.id limit 1) after_event on true
            where
            """+s.filters()+eventDate("h.started_at")+s.match("method","h.method")+s.match("kind","h.kind")+s.match("actor","u.id")+
            s.match("recipient","h.membership_id")+metric(Map.of(
            "won_after","h.kind='Transfer' and after_event.event_type='LEAD_WON'",
            "lost_after","h.kind='Transfer' and after_event.event_type='LEAD_LOST'",
            "automatic","h.kind<>'Collaborator' and h.method='AUTOMATIC'",
            "manual","h.kind<>'Collaborator' and h.method='MANUAL'",
            "repeated","h.kind='Transfer' and (select count(*) from report_assignment ra where ra.workspace_id=l.workspace_id and ra.lead_id=l.id and ra.kind='Transfer' and ra.started_at>=:start and ra.started_at<:end)>1"))+(s.own?" and (:me=h.membership_id or :me=h.previous_id)":"");
        if(!s.get("rep").isEmpty()){
            s.args.put("handRep",s.query.get("rep"));
            from+=" and (h.membership_id::text in (:handRep) or h.previous_id::text in (:handRep))";
        }
        String stats="""
            count(*) filter(where h.kind='Transfer') as transfers,count(distinct l.id) filter(where h.kind='Transfer') as transferred_leads,
            round(count(*) filter(where h.kind='Transfer')::numeric/nullif(count(distinct l.id) filter(where h.kind='Transfer'),0),2) as per_lead,
            count(distinct l.id) filter(where h.kind='Transfer' and after_event.event_type='LEAD_WON') as won_after,
            count(distinct l.id) filter(where h.kind='Transfer' and after_event.event_type='LEAD_LOST') as lost_after,
            count(*) filter(where h.method='AUTOMATIC' and h.kind<>'Collaborator') as automatic,
            count(*) filter(where h.method='MANUAL' and h.kind<>'Collaborator') as manual,
            count(*) filter(where h.kind='Collaborator') as collaborations,
            (select count(*) from (select lid from unnest(array_agg(l.id) filter(where h.kind='Transfer')) lid group by lid having count(*)>1) multi) as repeated
            """;
        if(name.equals("handover-groups"))return grouped(eventBasis("Assignment start"),s.get("group").equals("actor")?
            "u.display_name as initiator,u.id as actor_id":"m.name as recipient,h.membership_id as recipient_id",stats,from,"transfers desc");
        return new Query(eventBasis("Assignment start"),LINK+",h.kind,p.name as previous_owner,m.name as new_member,h.started_at,h.entry_reason,u.display_name as initiated_by,h.method,"+
            "round(extract(epoch from h.started_at-h.previous_since)/3600,2) as previous_hours,h.entry_stage,h.entry_tasks,after_event.event_type as next_outcome,"+
            "case when after_event.event_type='LEAD_WON' then round(extract(epoch from after_event.occurred_at-h.started_at)/3600,2) end as hours_to_win,h.id as assignment_id",
            from+visible(),"",stats,"started_at desc");
    }
    private Query sales(String name) {
        boolean ranking=name.equals("leaderboard");
        if(ranking&&!s.leaderboard)throw ReportScope.denied();
        // Collapse all participations for one member and lead before counting, including returns.
        String from=base+"""
            join lateral (
              select rep,bool_or(primary_role) as handled,bool_or(assisted) as assisted,
                sum(incoming) as incoming,sum(outgoing) as outgoing,sum(initial) as initial
              from (
                select h.membership_id rep,h.kind<>'Collaborator' primary_role,h.kind='Collaborator' assisted,
                    (h.kind='Transfer')::int incoming,0 outgoing,(h.kind='Assignment')::int initial
                from report_assignment h where h.workspace_id=l.workspace_id and h.lead_id=l.id
                union all select h.previous_id,true,false,0,1,0 from report_assignment h
                    where h.workspace_id=l.workspace_id and h.lead_id=l.id and h.kind='Transfer'
                union all select t.assignee_membership_id,false,false,0,0,0 from follow_up_task t where t.workspace_id=l.workspace_id and t.lead_id=l.id
                union all select r.responder,false,false,0,0,0 from report_response r where r.workspace_id=l.workspace_id and r.lead_id=l.id
                union all select l.credit,true,false,0,0,0 where l.credit is not null
            """+(s.includeCommission()?"""
                union all select ce.rep_id,false,false,0,0,0 from commission_entry ce join sale_event se on se.workspace_id=ce.workspace_id and se.id=ce.sale_id
                  where se.workspace_id=l.workspace_id and se.lead_id=l.id
            """:"")+"""
              ) participations group by rep
            ) h on true join report_member m on m.workspace_id=l.workspace_id and m.id=h.rep
            left join lateral (select count(*) filter(where t.status='COMPLETED') as completed,
              count(*) filter(where t.status='OPEN' and t.due_at<now()) as overdue
              from follow_up_task t where t.workspace_id=l.workspace_id and t.lead_id=l.id and t.assignee_membership_id=h.rep) tasks on true
            left join lateral (select sum(r.seconds) as elapsed,count(r.seconds) as samples from report_response r
              where r.workspace_id=l.workspace_id and r.lead_id=l.id and r.responder=h.rep) replies on true
            where
            """+dimensions()+date("l.created_at")+(ranking&&s.own?"":s.rep("h.rep"));
        String won="l.credit=h.rep and l.outcome='WON'";
        String stats="""
            count(*) filter(where h.handled) as assigned,sum(h.initial) as new_assignments,
            count(*) filter(where l.owner_id=h.rep) as current_leads,count(*) filter(where l.owner_id=h.rep and l.outcome is null) as open,
            count(*) filter(where h.handled and l.contacted) as contacted,count(*) filter(where h.handled and l.qualified) as qualified,
            count(*) filter(where l.credit=h.rep and l.outcome='WON') as won,count(*) filter(where l.credit=h.rep and l.outcome='LOST') as lost,
            sum(h.incoming) as transferred_in,sum(h.outgoing) as transferred_out,count(*) filter(where h.assisted) as assisted,
            round(100.0*count(*) filter(where l.credit=h.rep and l.outcome='WON')/nullif(count(*) filter(where h.handled),0),2) as conversion_pct,
            round(100.0*count(*) filter(where l.credit=h.rep and l.outcome='WON')/nullif(count(*) filter(where l.credit=h.rep),0),2) as win_pct,
            round(sum(replies.elapsed)/nullif(sum(replies.samples),0),1) as response_seconds,
            round(avg(l.win_hours) filter(where l.credit=h.rep),2) as conversion_hours,
            sum(tasks.completed) as completed,sum(tasks.overdue) as overdue
            """;
        if(s.money)stats+=","+amounts("l.deal","l.currency",won,false)+" as won_value,"+amounts("l.deal","l.currency",won,true)+" as average_value";
        String currency=s.get("currency");
        if(s.money&&!currency.isBlank()){
            s.args.put("unit",currency);
            stats+=",sum(l.deal) filter(where "+won+" and l.currency=:unit) as value_in_currency";
        }
        if(s.includeCommission()&&!(ranking&&s.own)){
            for(String status:List.of("estimated","approved","paid","outstanding_approved")){
                String condition=switch(status){
                    case "estimated" -> "c.status in ('PENDING','APPROVED','PAID')";
                    case "approved" -> "c.status in ('APPROVED','PAID')";
                    case "paid" -> "c.status='PAID'";
                    default -> "c.status='APPROVED'";};
                String sub=" from commission_entry c join sale_event e on e.workspace_id=c.workspace_id and e.id=c.sale_id where c.workspace_id=:wid and e.lead_id=any(array_agg(l.id)) and c.rep_id=h.rep and "+condition+
                    (s.team?" and "+s.managed("e.team_id"):"");
                stats+=",(select jsonb_object_agg(currency,amount)::text from (select c.currency,sum(c.amount) amount"+sub+" group by c.currency) vals) as "+status;
                if(status.equals("estimated")&&!currency.isEmpty()){
                    s.args.put("unit",currency);
                    stats+=",(select sum(c.amount)"+sub+" and c.currency=:unit) as earned_in_currency";
                }
            }
        }
        String group="group by m.name,h.rep";
        if(ranking)group+=" having count(*) filter(where h.handled)>="+s.minimum;
        String select="m.name as representative,h.rep as rep_id,string_agg(distinct l.team,', ' order by l.team) as teams,"+stats;
        if(ranking&&s.own)select="m.name as representative,count(*) filter(where h.handled) as assigned,count(*) filter(where "+won+") as won,"+
            "round(100.0*count(*) filter(where "+won+")/nullif(count(*) filter(where h.handled),0),2) as conversion_pct,sum(tasks.completed) as completed,round(sum(replies.elapsed)/nullif(sum(replies.samples),0),1) as response_seconds";
        return new Query("Lead creation · participation over cohort lifetime",select,from,group,"count(distinct l.id) as leads","won desc");
    }
    private Query ledger(String name) {
        String from=base+"""
            join sale_event e on e.workspace_id=l.workspace_id and e.lead_id=l.id
            join commission_entry c on c.workspace_id=e.workspace_id and c.sale_id=e.id
            join commission_plan p on p.workspace_id=c.workspace_id and p.id=c.plan_id and p.version=c.plan_version
            join report_member m on m.workspace_id=c.workspace_id and m.id=c.rep_id
            join workspace_service sv on sv.workspace_id=e.workspace_id and sv.id=e.service_id
            left join team tm on tm.workspace_id=e.workspace_id and tm.id=e.team_id
            left join app_user u on u.id=c.approved_by where
            """+s.filters()+s.match("method","l.method")+eventDate("c.earned_at")+s.rep("c.rep_id")+
            s.match("state","c.status")+s.match("plan","c.plan_id")+s.match("revision","c.plan_version")+s.match("currency","c.currency")+
            metric(Map.of("adjustments","c.parent_id is not null","earnings","c.parent_id is null",
                "estimated","c.status in ('PENDING','APPROVED','PAID')","approved","c.status in ('APPROVED','PAID')"));
        String totals="count(*) as entries,count(*) filter(where c.parent_id is not null) as adjustments";
        for(String state:List.of("PENDING","APPROVED","PAID","REJECTED","REVERSED"))
            totals+=",count(*) filter(where c.status='"+state+"') as "+state.toLowerCase(Locale.ROOT);
        totals+=","+amounts("c.amount","c.currency","c.status in ('PENDING','APPROVED','PAID')",false)+" as estimated,"+
            amounts("c.amount","c.currency","c.status='APPROVED'",false)+" as outstanding_approved,"+
            amounts("c.amount","c.currency","c.status='PAID'",false)+" as paid_value,"+
            amounts("c.amount","c.currency","c.status in ('APPROVED','PAID')",false)+" as approved_value";
        if(name.equals("commission-groups")){
            String key=switch(s.get("group")){
                case "team" -> "tm.name as team,e.team_id as queue_team_id";
                case "service" -> "sv.name as service,e.service_id";
                case "period" -> s.grouping(cohort()?"l.created_at":"c.earned_at")+" as period";
                case "plan" -> "p.name as plan,p.id as plan_id,p.version as revision";
                default -> "m.name as representative,c.rep_id";};
            return grouped(eventBasis("Commission earning"),key+",c.currency",totals+",sum(c.amount) filter(where c.status in ('PENDING','APPROVED','PAID')) as net",from,key.contains("period")?"period":"entries desc");
        }
        String select="c.id as commission_id,e.lead_id as lead_reference,m.name as representative,sv.name as service,e.occurred_at as won_at,c.earned_at,"+
            (s.money?"e.deal,e.currency as deal_currency,":"")+"c.currency,p.name as plan,p.version as revision,p.rules->>'model' as model,c.rate,c.allocation,"+
            "case when c.parent_id is null then c.amount end as commission,case when c.parent_id is not null then c.amount end as adjustment,"+
            "c.status,c.reversed_at,u.display_name as approved_by,c.approved_at,c.payment_ref,c.paid_on,c.calculation,c.reason,c.parent_id,"+
            "(select string_agg(concat_ws(' · ',ch.recorded_at,ch.action,au.display_name,ch.reason),E'\\n' order by ch.id) from commission_history ch left join app_user au on au.id=ch.actor_id where ch.workspace_id=:wid and ch.entry_id=c.id) as history";
        return new Query(eventBasis("Commission earning"),select,from,"",totals,"earned_at desc");
    }
}
