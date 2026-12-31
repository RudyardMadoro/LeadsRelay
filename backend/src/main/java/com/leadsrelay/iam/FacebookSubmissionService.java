package com.leadsrelay.iam;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class FacebookSubmissionService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IamService iam;
    private final LeadService leads;
    private final LeadAccessPolicy access;
    private final FacebookMappingService mappings;
    private final CredentialCipher cipher;
    private final MeterRegistry metrics;
    private final int rawRetentionDays;
    private final InboundLeads inbound;

    FacebookSubmissionService(InboundLeads inbound,JdbcTemplate db,ObjectMapper json,IamService iam,LeadService leads,LeadAccessPolicy access,
            FacebookMappingService mappings,CredentialCipher cipher,MeterRegistry metrics,
            @Value("${app.facebook-raw-retention-days:30}") int rawRetentionDays) {
        this.inbound=inbound;
        this.db=db; this.json=json; this.iam=iam; this.leads=leads; this.access=access;
        this.mappings=mappings; this.cipher=cipher; this.metrics=metrics;
        this.rawRetentionDays=Math.max(0,rawRetentionDays);
    }

    void receive(UUID itemId,UUID wid,UUID connectionId,Map<String,Object> item) {
        int inserted=db.update("""
            insert into facebook_lead_submission(id,workspace_id,connection_id,page_id,external_lead_id,external_form_id,
                submitted_at,received_at,attribution)
            select i.id,i.workspace_id,i.connection_id,i.external_asset_id,?,?,i.provider_occurred_at,r.received_at,?::jsonb
            from webhook_item i join webhook_receipt r on r.id=i.receipt_id
            where i.workspace_id=? and i.id=? and i.connection_id=? and i.provider='FACEBOOK_LEAD_ADS'
            on conflict (workspace_id,page_id,external_lead_id) do nothing
            """,item.get("leadgen_id"),item.get("form_id"),encode(FacebookAnswers.attribution(item)),wid,itemId,connectionId);
        if (inserted==1) event(wid,itemId,null,"RECEIVED","RECEIVED",null);
    }

    boolean needsRetrieval(UUID wid,UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("""
            select retrieved_at is null and status in ('RECEIVED','RETRY_SCHEDULED')
            from facebook_lead_submission where workspace_id=? and id=?
            """,Boolean.class,wid,id));
    }

    void retrievalAttempt(UUID wid,UUID id) {
        db.update("""
            update facebook_lead_submission set previous_status=status,status='RETRIEVING',
                last_attempt_at=clock_timestamp(),retrieval_attempts=retrieval_attempts+1,version=version+1
            where workspace_id=? and id=? and status in ('RECEIVED','RETRY_SCHEDULED')
            """,wid,id);
    }

    void rolledBackAttempt(UUID wid,UUID id) {
        db.update("""
            update facebook_lead_submission set last_attempt_at=clock_timestamp(),
              retrieval_attempts=retrieval_attempts+case when retrieved_at is null then 1 else 0 end,
              processing_attempts=processing_attempts+case when retrieved_at is not null then 1 else 0 end
            where workspace_id=? and id=? and status not in ('COMPLETED','DISMISSED')
            """,wid,id);
    }

    void retrieved(UUID wid,UUID id,Map<String,Object> provider) {
        var row=lock(wid,id);
        if (!"RETRIEVING".equals(row.get("status"))) return;
        String lead=FacebookAnswers.str(provider.get("id"),255);
        String form=FacebookAnswers.str(provider.get("form_id"),255);
        String page=FacebookAnswers.str(provider.get("page_id"),255);
        if (!Objects.equals(lead,row.get("external_lead_id"))
            || (page!=null && !page.equals(row.get("page_id")))
            || (form!=null && row.get("external_form_id")!=null && !form.equals(row.get("external_form_id")))) {
            failed(wid,id,"IDENTITY_MISMATCH","The retrieved submission identifiers differ from the signed notification.",false);
            return;
        }
        var parsed=FacebookAnswers.parse(provider.get("field_data"));
        db.update("""
            update facebook_lead_submission set previous_status=status,status='RETRIEVED',retrieved_at=clock_timestamp(),
                external_form_id=coalesce(external_form_id,?),submitted_at=coalesce(?,submitted_at),
                attribution=attribution || ?::jsonb,raw_ciphertext=?,answers=?::jsonb,answer_errors=?::jsonb,disclaimer_responses=?::jsonb,
                failure_category=null,failure_reason=null,version=version+1 where workspace_id=? and id=?
            """,form,FacebookAnswers.timestamp(provider.get("created_time")),encode(FacebookAnswers.attribution(provider)),
            rawRetentionDays==0?null:cipher.encrypt(encode(provider)),encode(parsed.answers()),encode(parsed.errors()),
            encode(FacebookAnswers.disclaimers(provider.get("custom_disclaimer_responses"))),wid,id);
        event(wid,id,null,"RETRIEVED","RETRIEVED",null);
        latency(id,"retrieval","retrieved_at-last_attempt_at");
    }

    void failed(UUID wid,UUID id,String category,String reason,boolean retry) {
        String state=retry?"RETRY_SCHEDULED":"REVIEW_REQUIRED";
        int changed=db.update("""
            update facebook_lead_submission set previous_status=status,status=?,failure_category=?,failure_reason=?,
                version=version+1 where workspace_id=? and id=? and status not in ('COMPLETED','DISMISSED')
            """,state,category,reason,wid,id);
        if (changed>0) event(wid,id,null,retry?"RETRY_SCHEDULED":"REVIEW_REQUIRED",state,reason);
    }

    /** Caller owns the shared webhook item lock and transaction. No network calls after the retrieval checkpoint. */
    void process(UUID wid,UUID id) {
        var row=lock(wid,id);
        if (!Set.of("RETRIEVED","RETRY_SCHEDULED").contains(row.get("status")) || row.get("retrieved_at")==null) return;
        if (!db.queryForObject("select enabled from integration_connection where workspace_id=? and id=? for no key update",
                Boolean.class,wid,row.get("connection_id"))) {
            failed(wid,id,"PAGE_DISABLED","Reconnect the Page before processing this submission.",false);
            return;
        }
        db.update("""
            update facebook_lead_submission set previous_status=status,status='PROCESSING',processing_attempts=processing_attempts+1,
                last_attempt_at=clock_timestamp() where workspace_id=? and id=?
            """,wid,id);
        var forms=db.queryForList("""
            select id,name from facebook_instant_form where workspace_id=? and connection_id=? and external_form_id=? for share
            """,wid,row.get("connection_id"),row.get("external_form_id"));
        if (forms.isEmpty()) {
            failed(wid,id,"UNKNOWN_FORM","Synchronise this Page and configure the submitted form.",false);
            return;
        }
        var form=forms.getFirst();
        String formName=(String)form.get("name");
        db.update("update facebook_lead_submission set form_name=? where workspace_id=? and id=?",formName,wid,id);
        Resolution decision=decode(row.get("resolution"),Resolution.class);
        if (row.get("resolved_by")!=null && !resolutionStillAuthorized(wid,(UUID)row.get("resolved_by"),decision)) {
            failed(wid,id,"REVIEWER_ACCESS","An active sales manager must confirm the resolution.",false);
            return;
        }
        Map<String,List<String>> answers=answerMap(row.get("answers"));
        if (decision.answers()!=null) answers.putAll(decision.answers());
        var mapped=mappings.apply(wid,(UUID)form.get("id"),answers,decision.serviceId());
        List<String> errors=new ArrayList<>(mapped.errors());
        var invalid=Arrays.stream(decode(row.get("answer_errors"),FacebookAnswers.Issue[].class))
            .filter(issue->issue.source()==null ? !decision.discardUnidentifiedAnswers()
                : decision.answers()==null || !decision.answers().containsKey(issue.source())).toList();
        invalid.forEach(e->errors.add(e.message()));
        db.update("""
            update facebook_lead_submission set mapping_version_id=?,mapped_values=?::jsonb,validation_errors=?::jsonb
            where workspace_id=? and id=?
            """,mapped.versionId(),encode(mapped.values()),encode(errors),wid,id);
        if (!errors.isEmpty()) {
            String category=invalid.isEmpty()?mapped.reviewCategory():"UNSUPPORTED_ANSWER";
            failed(wid,id,category,
                "Review the question validation results and reprocess the submission.",false);
            metrics.counter("leadsrelay.facebook.mapping.failures","category",category).increment();
            return;
        }
        Map<String,Object> values=mapped.values();
        UUID service=UUID.fromString(Objects.toString(values.get("lead.service")));
        String email=str(values,"contact.email"), phone=str(values,"contact.phone");
        // Serialize overlapping identities across different form submissions in deterministic order.
        var keys=new TreeSet<String>();
        if (email!=null) keys.add("email:"+LeadService.email(email));
        if (phone!=null) keys.add("phone:"+LeadService.phone(phone));
        for(String key:keys) db.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))",wid+":"+key);
        UUID contact=decision.contactId();
        if (contact==null && !decision.newContact()) {
            var matches=candidates(wid,email,phone);
            if (matches.size()>1 || (matches.size()==1 && Boolean.TRUE.equals(matches.getFirst().get("conflict")))) {
                failed(wid,id,"AMBIGUOUS_CONTACT","Email or phone matches require a contact decision.",false);
                return;
            }
            if (!matches.isEmpty()) contact=(UUID)matches.getFirst().get("id");
        }
        UUID lead=decision.leadId();
        String enquiry=str(values,"lead.enquiry");
        if (contact!=null && lead==null && !decision.newOpportunity()) {
            var plausible=db.queryForList("""
                select enquiry_summary from lead where workspace_id=? and contact_id=? and service_id=?
                and status not in ('WON','LOST')
                """,wid,contact,service);
            if (plausible.size()>1 || (enquiry!=null && plausible.stream().anyMatch(p->enquiry.equals(p.get("enquiry_summary"))))) {
                failed(wid,id,"SUSPECTED_OPPORTUNITY","Choose an existing opportunity or confirm a new enquiry.",false);
                return;
            }
        }
        boolean createdContact=contact==null;
        if (createdContact) {
            String name=str(values,"contact.fullName");
            if (name==null) name=Objects.toString(values.get("contact.firstName"),"")+" "+Objects.toString(values.get("contact.lastName"),"");
            if (name.isBlank()) name=email==null?phone:email;
            contact=leads.insertContact(wid,new LeadService.ContactInput(limit(name,200),str(values,"contact.company"),email,phone),null);
            mappings.writeContactFields(wid,contact,mapped);
        }
        boolean createdLead=lead==null;
        if (createdLead) {
            var attribution=decode(row.get("attribution"),Map.class);
            String title=Objects.requireNonNullElse(str(values,"lead.title"),formName);
            lead=leads.insertOpportunity(wid,contact,new LeadService.Create(contact,null,service,limit(title,300),enquiry,
                limit(Objects.toString(attribution.get("platform"),null),100),limit(Objects.toString(attribution.get("campaignName"),null),200)),"META",null);
            db.update("""
                update lead set intake_channel='FACEBOOK_LEAD_ADS',intake_asset_id=?,first_touch=?::jsonb,
                unassigned_reason='Facebook Instant Form awaiting assignment' where workspace_id=? and id=?
                """,row.get("page_id"),row.get("attribution").toString(),wid,lead);
            mappings.writeLeadFields(wid,lead,mapped);
        }
        UUID actor=(UUID)row.get("resolved_by");
        Map<String,Object> touch=Map.of("submissionId",id,"formName",formName,"channel","FACEBOOK_LEAD_ADS",
            "campaign",Objects.toString(decode(row.get("attribution"),Map.class).get("campaignName"),"Unknown"),
            "summary",(createdLead?"Lead captured through Facebook Instant Form: ":"Facebook Instant Form linked to existing lead: ")+formName);
        db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
            values(?,?,'FACEBOOK_FORM_SUBMITTED',?,'Facebook Instant Form',?::jsonb)
            """,wid,lead,actor,encode(touch));
        db.update("""
            update facebook_lead_submission set previous_status=status,status='COMPLETED',contact_id=?,lead_id=?,
                processed_at=clock_timestamp(),failure_category=null,failure_reason=null,version=version+1
                where workspace_id=? and id=?
            """,contact,lead,wid,id);
        iam.audit(wid,actor,createdContact?"CONTACT_CREATED":"CONTACT_LINKED","contact",contact,Map.of("submissionId",id),null);
        iam.audit(wid,actor,createdLead?"LEAD_CREATED":"LEAD_LINKED","lead",lead,Map.of("submissionId",id),null);
        if (createdLead) inbound.finish(wid,lead,id.toString());
        event(wid,id,actor,"MAPPED","COMPLETED",null);
        metrics.counter("leadsrelay.facebook.opportunities","result",createdLead?"created":"linked").increment();
        latency(id,"processing","processed_at-received_at");
    }

    record Resolution(Long version,String reason,UUID contactId,boolean newContact,UUID leadId,boolean newOpportunity,
                      UUID serviceId,Map<String,List<String>> answers,boolean discardUnidentifiedAnswers) {
        Resolution(Long version,String reason,UUID contactId,boolean newContact,UUID leadId,boolean newOpportunity,
                UUID serviceId,Map<String,List<String>> answers) {
            this(version,reason,contactId,newContact,leadId,newOpportunity,serviceId,answers,false);
        }
    }

    @Transactional
    public void act(String token,UUID wid,UUID id,String action,Resolution decision) {
        var actor=reviewer(token,wid);
        if (decision.version()==null || decision.reason()==null || decision.reason().isBlank()
            || !FacebookAnswers.valid(decision.reason(),1000)) throw bad("Supply the current version and a reason (up to 1000 characters).");
        var items=db.queryForList("select id from webhook_item where workspace_id=? and id=? and provider='FACEBOOK_LEAD_ADS' and billing_blocked_at is null and not billing_expired for update",wid,id);
        if (items.isEmpty()) throw hidden();
        var row=lock(wid,id);
        if (!decision.version().equals(row.get("version")) || !Set.of("REVIEW_REQUIRED","RETRY_SCHEDULED").contains(row.get("status")))
            throw new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","This submission changed. Refresh its details.");
        if (!Set.of("dismiss","retry","reprocess","resolve").contains(action)) throw hidden();
        boolean dismiss=action.equals("dismiss");
        boolean retrieved=row.get("retrieved_at")!=null;
        if ((!retrieved && (action.equals("reprocess")||action.equals("resolve"))) || (retrieved && action.equals("retry")))
            throw bad(retrieved?"The answers are available. Reprocess this submission.":"Retry retrieval before mapping this submission.");
        var state=dismiss?"DISMISSED":retrieved?"RETRIEVED":"RECEIVED";
        if (!dismiss && !Boolean.TRUE.equals(db.queryForObject("select enabled from integration_connection where workspace_id=? and id=?",
                Boolean.class,wid,row.get("connection_id")))) throw bad("Reconnect this Page before retrying.");
        Resolution prior=decode(row.get("resolution"),Resolution.class);
        if (action.equals("resolve")) {
            if (decision.contactId()!=null && decision.newContact() || decision.leadId()!=null && (decision.newContact()||decision.newOpportunity()))
                throw bad("Choose just one contact and opportunity resolution.");
            UUID selected=decision.contactId();
            if (selected!=null && !access.canAccessContact(actor,selected)) throw hidden();
            if (decision.leadId()!=null) {
                if (!access.canAccessLead(actor,decision.leadId())) throw hidden();
                UUID owner=db.queryForObject("select contact_id from lead where workspace_id=? and id=?",UUID.class,wid,decision.leadId());
                if (selected!=null && !selected.equals(owner)) throw bad("The selected lead belongs to a different contact.");
                selected=owner;
            }
            var overrides=new LinkedHashMap<String,List<String>>();
            if (prior.answers()!=null) overrides.putAll(prior.answers());
            if (decision.answers()!=null) {
                if (decision.answers().size()>250) throw bad("Too many corrections.");
                decision.answers().forEach((k,v)->{
                    if (!FacebookAnswers.valid(k,255)||k.isBlank()||v==null||v.size()>100
                        || v.stream().anyMatch(s->!FacebookAnswers.valid(s,10000))) throw bad("A corrected answer is invalid.");
                    overrides.put(k,v);
                });
            }
            prior=new Resolution(null,null,selected,decision.newContact(),decision.leadId(),decision.newOpportunity(),decision.serviceId(),overrides,
                decision.discardUnidentifiedAnswers() || prior.discardUnidentifiedAnswers());
            Map<String,Object> changes=new LinkedHashMap<>();
            changes.put("status",state);changes.put("correlationId",id);
            changes.put("contactId",selected);changes.put("leadId",decision.leadId());changes.put("serviceId",decision.serviceId());
            changes.put("newContact",decision.newContact());changes.put("newOpportunity",decision.newOpportunity());
            changes.put("discardUnidentifiedAnswers",decision.discardUnidentifiedAnswers());
            changes.put("correctedQuestionCount",overrides.size());
            iam.audit(wid,actor.user().id(),"FACEBOOK_RESOLUTION_RECORDED","facebook_submission",id,changes,decision.reason());
        }
        db.update("""
            update facebook_lead_submission set previous_status=status,status=?,version=version+1,resolution=?::jsonb,
                resolved_by=?,resolved_at=clock_timestamp(),resolution_reason=?,failure_category=null,failure_reason=null
            where workspace_id=? and id=?
            """,state,encode(prior),actor.user().id(),decision.reason(),wid,id);
        db.update("""
            update webhook_item set state=?::integration_state,attempt_count=0,next_attempt_at=current_timestamp,
                processing_started_at=null,completed_at=case when ? then current_timestamp else null end,failure_reason=null
            where workspace_id=? and id=?
            """,dismiss?"COMPLETED":"PENDING",dismiss,wid,id);
        event(wid,id,actor.user().id(),action.toUpperCase(Locale.ROOT),state,decision.reason());
    }

    List<Map<String,Object>> candidates(UUID wid,String email,String phone) {
        return db.queryForList("""
            select id,display_name,normalized_email=? as email_match,normalized_phone=? as phone_match,
                ((normalized_email is not null and cast(? as text) is not null and normalized_email<>?) or
                 (normalized_phone is not null and cast(? as text) is not null and normalized_phone<>?)) as conflict
            from contact where workspace_id=? and (normalized_email=? or normalized_phone=?) order by id limit 50
            """,LeadService.email(email),LeadService.phone(phone),LeadService.email(email),LeadService.email(email),
            LeadService.phone(phone),LeadService.phone(phone),wid,LeadService.email(email),LeadService.phone(phone));
    }

    IamService.Access reviewer(String token,UUID wid) {
        var actor=iam.require(token,wid,"MANAGE_SALES");
        if (!Set.of("WORKSPACE_ADMIN","SALES_MANAGER").contains(actor.role()) || !actor.permissions().contains("VIEW_SALES_DATA"))
            throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Submission review requires sales management and sales data access.");
        return actor;
    }
    private boolean resolutionStillAuthorized(UUID wid,UUID user,Resolution resolution) {
        var memberships=db.queryForList("select id from workspace_membership where workspace_id=? and user_id=? and status='ACTIVE' for share",UUID.class,wid,user);
        if (memberships.isEmpty()) return false;
        var actor=iam.requireMembership(wid,memberships.getFirst(),null);
        return Set.of("SALES_MANAGER","WORKSPACE_ADMIN").contains(actor.role())
            && actor.permissions().containsAll(Set.of("VIEW_SALES_DATA","MANAGE_SALES"))
            && (resolution.contactId()==null || access.canAccessContact(actor,resolution.contactId()))
            && (resolution.leadId()==null || access.canAccessLead(actor,resolution.leadId()));
    }
    record PrivacyRequest(long version,String reason) {}

    @Transactional
    public void redactAnswers(String token,UUID wid,UUID id,PrivacyRequest request) {
        var actor=reviewer(token,wid);
        if (!"WORKSPACE_ADMIN".equals(actor.role())) throw new ApiException(HttpStatus.FORBIDDEN,"FORBIDDEN","Administrator access is required.");
        if (!FacebookAnswers.valid(request.reason(),1000) || request.reason().isBlank()) throw bad("Provide a privacy case reference.");
        if (db.queryForList("select id from webhook_item where workspace_id=? and id=? and provider='FACEBOOK_LEAD_ADS' for update",wid,id).isEmpty()) throw hidden();
        var row=lock(wid,id);
        if (!Objects.equals(row.get("version"),request.version())) throw new ApiException(HttpStatus.CONFLICT,"STALE_VERSION","Refresh this submission.");
        String state="COMPLETED".equals(row.get("status"))?"COMPLETED":"DISMISSED";
        db.update("""
            update facebook_lead_submission set previous_status=status,status=?,answers='{}',raw_ciphertext=null,
                mapped_values='{}',answer_errors='[]',validation_errors='[]',disclaimer_responses='[]',resolution='{}',version=version+1,
                resolved_by=?,resolved_at=clock_timestamp(),resolution_reason=?,failure_reason=null,failure_category=null
            where workspace_id=? and id=?
            """,state,actor.user().id(),request.reason(),wid,id);
        db.update("update webhook_item set state='COMPLETED',completed_at=current_timestamp,processing_started_at=null,failure_reason=null where workspace_id=? and id=?",wid,id);
        event(wid,id,actor.user().id(),"ANSWERS_REDACTED",state,request.reason());
    }
    private Map<String,Object> lock(UUID wid,UUID id) {
        return db.queryForList("select * from facebook_lead_submission where workspace_id=? and id=? for update",wid,id)
            .stream().findFirst().orElseThrow(FacebookSubmissionService::hidden);
    }
    private void event(UUID wid,UUID id,UUID actor,String action,String status,String reason) {
        iam.audit(wid,actor,"FACEBOOK_"+action,"facebook_submission",id,Map.of("status",status,"correlationId",id),reason);
        metrics.counter("leadsrelay.facebook.submission.events","action",action).increment();
    }
    private void latency(UUID id,String operation,String durationExpression) {
        Double ms=db.queryForObject("select extract(epoch from ("+durationExpression+"))*1000 from facebook_lead_submission where id=?",Double.class,id);
        if (ms!=null && ms>=0) metrics.timer("leadsrelay.facebook.duration","operation",operation)
            .record(Duration.ofMillis(ms.longValue()));
    }
    @Scheduled(cron="${app.facebook-retention-cron:0 0 */6 * * *}",zone="UTC")
    void expireRawResponses() {
        db.update("update facebook_lead_submission set raw_ciphertext=null where raw_ciphertext is not null and retrieved_at<current_timestamp-(? * interval '1 day')",rawRetentionDays);
    }
    @SuppressWarnings("unchecked")
    Map<String,List<String>> answerMap(Object value) { return new LinkedHashMap<>(decode(value,Map.class)); }
    <T> T decode(Object value,Class<T> type) {
        try {return json.readerFor(type).with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(value.toString());}
        catch(JsonProcessingException e){throw new IllegalStateException("Unreadable submission data",e);}
    }
    String encode(Object value) {
        try {return json.writeValueAsString(value);} catch(JsonProcessingException e){throw new IllegalStateException("Invalid submission data",e);}
    }
    static String str(Map<String,Object> m,String key) {return LeadService.blank(Objects.toString(m.get(key),null));}
    private static String limit(String s,int max) {return s==null||s.length()<=max?s:s.substring(0,max);}
    static ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
    static ApiException bad(String message){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message);}
}
