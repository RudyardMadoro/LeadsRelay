package com.leadsrelay.iam;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class FacebookSubmissionQueries {
    private final JdbcTemplate db;
    private final FacebookSubmissionService submissions;
    private final IamService iam;
    private final LeadAccessPolicy access;

    FacebookSubmissionQueries(JdbcTemplate db,FacebookSubmissionService submissions,IamService iam,LeadAccessPolicy access) {
        this.db=db; this.submissions=submissions; this.iam=iam; this.access=access;
    }

    private static final String FROM="""
        from facebook_lead_submission s join integration_connection c on c.id=s.connection_id and c.workspace_id=s.workspace_id
        join webhook_item i on i.id=s.id and i.workspace_id=s.workspace_id
        left join facebook_instant_form f on f.workspace_id=s.workspace_id and f.connection_id=s.connection_id and f.external_form_id=s.external_form_id
        """;
    private static final String VIEW="""
        select s.id,s.id as "correlationId",s.external_lead_id as "externalLeadId",s.page_id as "pageId",
        c.display_name as "pageName",c.id as "pageConnectionId",f.id as "instantFormId",s.external_form_id as "formId",
        coalesce(s.form_name,f.name) as "formName",s.attribution->>'campaignId' as "campaignId",
        s.attribution->>'campaignName' as "campaignName",s.submitted_at as "submittedAt",s.received_at as "receivedAt",
        s.processed_at as "processedAt",s.status,s.previous_status as "previousStatus",s.failure_category as "failureCategory",
        s.failure_reason as "failureReason",s.retrieval_attempts+s.processing_attempts as "attemptCount",
        s.retrieval_attempts as "retrievalAttempts",s.last_attempt_at as "lastAttemptAt",
        case when s.status='RETRY_SCHEDULED' then i.next_attempt_at end as "nextAttemptAt",s.version,
        s.lead_id as "leadId",s.contact_id as "contactId",s.mapping_version_id as "mappingVersionId",
        coalesce(s.mapped_values->>'contact.fullName',s.answers->'full_name'->>0) as "customerName",
        right(coalesce(s.mapped_values->>'contact.phone',s.answers->'phone_number'->>0),3) as "phoneSuffix",
        split_part(coalesce(s.mapped_values->>'contact.email',s.answers->'email'->>0),'@',2) as "emailDomain"
        """;

    record Filter(String search,String pageId,String formId,String campaign,String status,String failureCategory,
            LocalDate submittedFrom,LocalDate submittedTo,Boolean reviewOnly,Boolean retryEligible,String sort,Integer page,Integer size) {}

    Map<String,Object> list(String token,UUID wid,Filter f) {
        var actor=submissions.reviewer(token,wid);
        var sql=new StringBuilder(FROM+" where s.workspace_id=? and "+reviewScope(actor));
        List<Object> args=new ArrayList<>(List.of(wid));
        add(sql,args,"and s.page_id=?",f.pageId()); add(sql,args,"and s.external_form_id=?",f.formId());
        add(sql,args,"and s.status=?",f.status()); add(sql,args,"and s.failure_category=?",f.failureCategory());
        if (LeadService.blank(f.campaign())!=null) {
            sql.append(" and (s.attribution->>'campaignId'=? or s.attribution->>'campaignName' ilike ?)");
            args.add(f.campaign()); args.add("%"+f.campaign()+"%");
        }
        if (LeadService.blank(f.search())!=null) {
            sql.append("""
                 and (s.id::text=? or s.external_lead_id=? or coalesce(s.form_name,f.name) ilike ? or
                 c.display_name ilike ? or s.mapped_values->>'contact.fullName' ilike ? or s.answers->'full_name'->>0 ilike ?)
                """);
            args.add(f.search());args.add(f.search());
            for(int i=0;i<4;i++) args.add("%"+f.search().trim()+"%");
        }
        if (f.submittedFrom()!=null || f.submittedTo()!=null) {
            var zone=ZoneId.of(db.queryForObject("select timezone from workspace where id=?",String.class,wid));
            if(f.submittedFrom()!=null) add(sql,args,"and coalesce(s.submitted_at,s.received_at)>=?",
                f.submittedFrom().atStartOfDay(zone).toOffsetDateTime());
            if(f.submittedTo()!=null) add(sql,args,"and coalesce(s.submitted_at,s.received_at)<?",
                f.submittedTo().plusDays(1).atStartOfDay(zone).toOffsetDateTime());
        }
        if (Boolean.TRUE.equals(f.reviewOnly())) sql.append(" and s.status='REVIEW_REQUIRED'");
        if (f.retryEligible()!=null) sql.append(f.retryEligible()?" and ":" and not ").append("(c.enabled and s.status in ('REVIEW_REQUIRED','RETRY_SCHEDULED'))");
        long total=db.queryForObject("select count(*) "+sql,Long.class,args.toArray());
        boolean oldest="oldest".equals(f.sort());
        sql.append(oldest?" order by coalesce(s.submitted_at,s.received_at),s.id":" order by coalesce(s.submitted_at,s.received_at) desc,s.id desc");
        int size=Math.clamp(Objects.requireNonNullElse(f.size(),25),1,100);
        int page=Math.max(0,Objects.requireNonNullElse(f.page(),0));
        args.add(size); args.add((long)size*page);
        var items=db.queryForList(VIEW+sql+" limit ? offset ?",args.toArray());
        items.forEach(this::mask);
        return Map.of("items",items,"total",total,"size",size,"page",page);
    }

    Map<String,Object> detail(String token,UUID wid,UUID id) {
        var actor=submissions.reviewer(token,wid);
        var row=details(wid,"s.id=? and "+reviewScope(actor),id).stream().findFirst().orElseThrow(FacebookSubmissionService::hidden);
        enrich(wid,row);
        Map<String,Object> values=map(row.get("mappedValues"));
        var matched=submissions.candidates(wid,FacebookSubmissionService.str(values,"contact.email"),FacebookSubmissionService.str(values,"contact.phone"));
        List<Object> contacts=new ArrayList<>(),leads=new ArrayList<>();
        for(var m:matched) {
            UUID contact=(UUID)m.get("id");
            if (!access.canAccessContact(actor,contact)) continue;
            var reasons=new ArrayList<String>();
            if (Boolean.TRUE.equals(m.get("email_match"))) reasons.add("Email");
            if (Boolean.TRUE.equals(m.get("phone_match"))) reasons.add("Phone");
            contacts.add(Map.of("id",contact,"displayName",m.get("display_name"),"matchReasons",reasons));
            leads.addAll(db.queryForList("select l.id,l.title,l.contact_id as \"contactId\" from lead l where l.workspace_id=? and l.contact_id=? and "
                +access.leadPredicate(actor,"l")+" order by l.updated_at desc limit 30",wid,contact));
        }
        row.put("contactMatches",contacts);row.put("leadMatches",leads);
        row.put("providerErrorReference",db.queryForObject("select item_payload->>'providerErrorReference' from webhook_item where workspace_id=? and id=?",String.class,wid,id));
        row.put("history",db.queryForList("""
            select a.action,a.changed_fields->>'status' as status,a.occurred_at as "occurredAt",a.reason,
                coalesce(u.display_name,'Integration') as "actorLabel"
            from audit_event a left join app_user u on u.id=a.actor_user_id
            where a.workspace_id=? and a.entity_type='facebook_submission' and a.entity_id=?
            order by a.occurred_at desc,a.id desc
            """,wid,id));
        return row;
    }

    List<Map<String,Object>> leadSubmissions(String token,UUID wid,UUID lead) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        if (!access.canAccessLead(actor,lead)) throw FacebookSubmissionService.hidden();
        var rows=details(wid,"s.lead_id=? and s.status='COMPLETED'",lead);
        rows.forEach(row->enrich(wid,row));
        return rows;
    }

    private String reviewScope(IamService.Access actor) {
        return "(s.lead_id is null or exists(select 1 from lead l where l.workspace_id=s.workspace_id and l.id=s.lead_id and "
            +access.leadPredicate(actor,"l")+"))";
    }
    private List<Map<String,Object>> details(UUID wid,String condition,UUID id) {
        return db.queryForList(VIEW+"""
            ,s.answers,s.mapped_values as "mappedValues",s.attribution,s.validation_errors as errors,s.disclaimer_responses as "disclaimerResponses",
            coalesce(v.question_snapshot,f.questions,'[]'::jsonb) as questions,
            s.retrieved_at as "retrievedAt",s.resolved_at as "resolvedAt",s.resolution_reason as "resolutionReason"
            """+FROM+" left join facebook_form_mapping_version v on v.workspace_id=s.workspace_id and v.id=s.mapping_version_id "
                +"where s.workspace_id=? and "+condition+" order by s.received_at,s.id",wid,id);
    }
    private void enrich(UUID wid,Map<String,Object> row) {
        mask(row);
        for(String key:List.of("answers","mappedValues","attribution")) row.put(key,submissions.decode(row.get(key),Map.class));
        row.put("errors",submissions.decode(row.get("errors"),List.class));
        row.put("disclaimerResponses",submissions.decode(row.get("disclaimerResponses"),List.class));
        var labels=new LinkedHashMap<String,String>();
        for(Object q:submissions.decode(row.remove("questions"),List.class)) {
            if(q instanceof Map<?,?> question && question.get("key") instanceof String key && question.get("label") instanceof String label) labels.put(key,label);
        }
        row.put("questionLabels",labels);
        Map<String,String> destinations=new HashMap<>();
        FormFieldMapping.standardDestinations().forEach(d->destinations.put(d.key(),d.label()));
        db.query("select id,label from workspace_custom_field where workspace_id=?",rs->{
            destinations.put("custom."+rs.getObject(1),rs.getString(2));
        },wid);
        destinations.keySet().retainAll(map(row.get("mappedValues")).keySet());
        row.put("mappedLabels",destinations);
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> map(Object o) {return (Map<String,Object>)o;}
    private void mask(Map<String,Object> row) {
        Object phone=row.remove("phoneSuffix"),domain=row.remove("emailDomain");
        row.put("maskedPhone",phone==null?null:"•••"+phone);
        row.put("maskedEmail",domain==null || domain.toString().isBlank()?null:"•••@"+domain);
    }
    Map<String,Object> filters(String token,UUID wid,boolean review) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        String scope=" from facebook_lead_submission s join lead l on l.workspace_id=s.workspace_id and l.id=s.lead_id "
            +"join integration_connection c on c.workspace_id=s.workspace_id and c.id=s.connection_id where s.workspace_id=? and "+access.leadPredicate(actor,"l");
        if (review) {
            submissions.reviewer(token,wid);
            scope=FROM+" where s.workspace_id=? and "+reviewScope(actor);
        }
        return Map.of("pages",db.queryForList("select distinct s.page_id as id,c.display_name as name "+scope+" order by name",wid),
            "forms",db.queryForList("select s.external_form_id as id,coalesce(max(s.form_name),s.external_form_id) as name,s.page_id as \"pageId\" "+scope+" and s.external_form_id is not null group by s.page_id,s.external_form_id order by name",wid));
    }
    Map<String,Object> summary(String token,UUID wid) {
        var actor=iam.requireSetup(token,wid,null);
        if (!"WORKSPACE_ADMIN".equals(actor.role())) submissions.reviewer(token,wid);
        return db.queryForMap("""
            select (select count(*) from integration_connection where workspace_id=? and provider='FACEBOOK_LEAD_ADS' and enabled) as "connectedPageCount",
            (select count(*) from integration_connection where workspace_id=? and provider='FACEBOOK_LEAD_ADS' and enabled and verification_state<>'VERIFIED') as "unhealthyPageCount",
            (select count(*) from facebook_instant_form f join integration_connection c on c.id=f.connection_id where f.workspace_id=? and f.enabled and c.enabled and f.available) as "activeFormCount",
            count(*) filter(where status='REVIEW_REQUIRED') as "pendingReviewCount",max(retrieved_at) as "lastRetrievedAt",
            min(received_at) filter(where status not in ('COMPLETED','DISMISSED')) as "oldestUnresolvedAt",
            count(*) filter(where status='RETRY_SCHEDULED') as "scheduledRetries"
            from facebook_lead_submission where workspace_id=?
            """,wid,wid,wid,wid);
    }
    private static void add(StringBuilder sql,List<Object> args,String clause,Object value) {
        if (value==null || value instanceof String s && s.isBlank()) return;
        sql.append(" ").append(clause);args.add(value);
    }
}
