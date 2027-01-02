package com.leadsrelay.iam;

import static com.leadsrelay.iam.BillingStore.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class MarketingWorker {
    private final BillingStore b;
    private final TransactionTemplate tx;
    private final LeadService leads;
    private final InboundLeads inbound;
    private final EntitlementService access;
    private final IamService iam;
    private final WorkService work;
    private final PlatformEvents events;
    @Value("${MARKETING_SALES_WORKSPACE:}") String allowed;
    @Value("${MARKETING_WORKER_ENABLED:true}") boolean enabled;
    MarketingWorker(BillingStore b,TransactionTemplate tx,LeadService leads,InboundLeads inbound,
                    EntitlementService access,IamService iam,WorkService work,PlatformEvents events){
        this.b=b;this.tx=tx;this.leads=leads;this.inbound=inbound;this.access=access;
        this.iam=iam;this.work=work;this.events=events;
    }

    @Scheduled(fixedDelay=15000,initialDelay=10000)
    void poll(){
        if(!enabled)return;
        for(int i=0;i<10 && process();i++){ /* bounded batch */ }
        for(int i=0;i<10;i++){
            try {if(!Boolean.TRUE.equals(tx.execute(status->followUp()))) break;}
            catch(RuntimeException e){events.failure("website-follow-up");break;}
        }
    }
    boolean process(){
        UUID[] selected={null};
        try {
            return Boolean.TRUE.equals(tx.execute(status->{
                var rows=b.rows("""
                    select * from marketing_enquiry where status<>'PROCESSED' and attempts<6 and due_at<=now()
                    order by due_at,submitted limit 1 for update skip locked
                    """);
                if(rows.isEmpty())return false;
                var row=rows.getFirst();
                selected[0]=id(row,"id");
                var settings=b.one("select * from marketing_settings for share");
                if(!settings.hasNonNull("workspace_id") || !settings.get("workspace_id").asText().equals(allowed)){
                    b.db.update("update marketing_enquiry set issue='Configure the internal sales workspace',due_at=now()+interval '1 hour' where id=?",selected[0]);
                    return true;
                }
                capture(row,settings);
                return true;
            }));
        }catch(RuntimeException e){
            if(selected[0]==null)throw e;
            events.failure("website-intake");
            b.db.update("""
                update marketing_enquiry set status='FAILED',attempts=attempts+1,issue=?,
                  due_at=now()+interval '1 minute'*power(2,attempts) where id=? and status<>'PROCESSED'
                """,e instanceof Ambiguous?"Review duplicate contact or opportunity matches":"Check service, workspace access and capacity",selected[0]);
            return true;
        }
    }
    private static final class Ambiguous extends RuntimeException {}
    private void capture(JsonNode row,JsonNode config){
        UUID wid=id(config,"workspace_id"),request=id(row,"id");
        boolean demo="DEMO".equals(row.get("kind").asText());
        UUID service=id(config,demo?"demo_service":"contact_service");
        // Serialize contact matches and recheck the active destination on every replay.
        b.one("""
            select w.id from workspace w join workspace_service s on s.workspace_id=w.id
            where w.id=? and s.id=? and w.lifecycle='ACTIVE' and s.active for update of w,s
            """,wid,service);
        access.require(wid,"LEAD_MANAGEMENT","CONTACT_MANAGEMENT","NOTES_AND_TASKS");
        var d=row.get("details");
        String email=LeadService.email(d.get("email").asText()),phone=LeadService.phone(d.path("phone").asText(null));
        var matches=b.rows("""
            select id,normalized_phone,normalized_email from contact
            where workspace_id=? and (normalized_email=? or normalized_phone=?) limit 2 for update
            """,wid,email,phone);
        if(matches.size()>1)throw new Ambiguous();
        String business=d.get("business").asText();
        UUID contact;
        if(matches.isEmpty()){
            contact=leads.insertContact(wid,new LeadService.ContactInput(d.get("name").asText(),business,email,phone,
                null,null,null,d.path("country").asText(null)),null);
        }else{
            var match=matches.getFirst();
            if((match.hasNonNull("normalized_email")&&!email.equals(match.get("normalized_email").asText()))
                || phone!=null && match.hasNonNull("normalized_phone")&&!phone.equals(match.get("normalized_phone").asText()))
                throw new Ambiguous();
            contact=id(match,"id");
        }
        var open=b.db.queryForList("""
            select id from lead where workspace_id=? and contact_id=? and service_id=? and closed_at is null
            and intake_source='WEBSITE' limit 2 for update
            """,UUID.class,wid,contact,service);
        if(open.size()>1)throw new Ambiguous();
        String source=row.get("source").asText();
        String title=(demo?"Demo request · ":"Sales enquiry · ")+business;
        var first=row.at("/attribution/first");
        UUID lead;
        if(open.isEmpty()){
            lead=leads.insertOpportunity(wid,contact,new LeadService.Create(contact,null,service,title,
                d.path("message").asText(null),first.path("source").asText(null),first.path("campaign").asText(null)),"WEBSITE",null);
            b.db.update("""
                update lead set intake_channel=?,first_touch=?::jsonb,unassigned_reason='Website enquiry awaiting assignment'
                where workspace_id=? and id=?
                """,source,first.isObject()?first.toString():"{}",wid,lead);
            activity(wid,lead,"LEAD_CREATED",Map.of("stage","NEW","intakeSource","WEBSITE","channel",source));
            inbound.finish(wid,lead,request.toString());
        }else lead=open.getFirst();

        var note=new StringJoiner("\n").add(title).add("Plan · "+row.path("plan_code").asText("Undecided"));
        for(String key:List.of("name","email","phone","industry","country","teamSize","volume","channel","date","time","zone","message")){
            String value=d.path(key).asText("");
            if(!value.isBlank()) note.add(key+" · "+value);
        }
        UUID noteId=b.db.queryForObject("""
            insert into internal_note(workspace_id,lead_id,author_label,body) values(?,?,'Website',?) returning id
            """,UUID.class,wid,lead,note.toString());
        activity(wid,lead,"INTERNAL_NOTE_ADDED",Map.of("noteId",noteId,"source",source));
        iam.audit(wid,null,"WEBSITE_ENQUIRY","lead",lead,Map.of("request",request,"source",source),null);
        int hours=config.get("follow_up_hours").asInt();
        b.db.update("""
            update marketing_enquiry set status='PROCESSED',processed_at=now(),issue=null,workspace_id=?,lead_id=?,
            task_due=case when ?>0 then submitted+?*interval '1 hour' end where id=?
            """,wid,lead,hours,hours,request);
    }
    private void activity(UUID wid,UUID lead,String type,Object data){
        b.db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details)
            values(?,?,?::lead_activity_type,'Website',?::jsonb)
            """,wid,lead,type,b.json.valueToTree(data).toString());
    }
    // An unassigned lead stays visible in the queue. Create the task once it has a primary owner.
    boolean followUp(){
        var rows=b.rows("""
            select e.id,e.workspace_id,e.lead_id,e.kind,e.task_due,a.membership_id from marketing_enquiry e
            join lead l on l.workspace_id=e.workspace_id and l.id=e.lead_id and l.closed_at is null
            join lead_assignment a on a.workspace_id=e.workspace_id and a.lead_id=l.id and a.assignment_role='PRIMARY' and a.ended_at is null
            join workspace w on w.id=e.workspace_id and w.lifecycle='ACTIVE'
            join workspace_membership m on m.workspace_id=w.id and m.id=a.membership_id and m.status='ACTIVE'
            join app_user u on u.id=m.user_id and u.suspended_at is null
            where e.task_due is not null and e.task_id is null and w.id::text=?
            order by e.task_due limit 1 for update of e,l skip locked
            """,allowed);
        if(rows.isEmpty())return false;
        var e=rows.getFirst();
        UUID wid=id(e,"workspace_id");
        access.require(wid,"NOTES_AND_TASKS");
        UUID task=work.websiteTask(wid,id(e,"lead_id"),id(e,"membership_id"),time(e,"task_due"),
            e.get("kind").asText().equals("DEMO")?"Confirm demo request":"Follow up on website enquiry");
        b.db.update("update marketing_enquiry set task_id=? where id=?",task,id(e,"id"));
        return true;
    }

    @Scheduled(fixedDelay=86400000,initialDelay=60000)
    void expire(){
        if(!enabled)return;
        var cutoff=b.now().minusDays(b.db.queryForObject("select retention_days from marketing_settings",Integer.class));
        b.db.update("delete from marketing_visit where occurred_at<?",cutoff);
        b.db.update("update registration set attribution=null where created_at<? and attribution is not null",cutoff);
        b.db.update("""
            delete from marketing_enquiry e where status='PROCESSED' and submitted<? and
              (task_due is null or task_id is not null or exists(select from lead l
                where l.workspace_id=e.workspace_id and l.id=e.lead_id and l.closed_at is not null))
            """,cutoff);
    }
}
