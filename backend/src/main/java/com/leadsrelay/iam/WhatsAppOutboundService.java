package com.leadsrelay.iam;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class WhatsAppOutboundService {
    private static final Logger log=LoggerFactory.getLogger(WhatsAppOutboundService.class);
    private static final Set<String> OPT_OUT_WORDS=Set.of("stop","unsubscribe","cancel","end","quit");
    private static final Pattern POSITIONAL=Pattern.compile("\\{\\{(\\d+)}}"),NAMED=Pattern.compile("\\{\\{([a-z][a-z0-9_]*)}}",Pattern.CASE_INSENSITIVE);
    private final JdbcTemplate db;private final IamService iam;private final LeadAccessPolicy accessPolicy;private final MetaGraphClient meta;
    private final CredentialCipher credentials;private final ObjectMapper json;private final TransactionTemplate tx;private final Clock clock;
    private final boolean dispatchEnabled;private final int maxAttempts;private final Duration window;private final Duration templateCache;

    record Reply(String requestId,String kind,String text,String templateName,String language,Map<String,String> parameters) {}
    record Context(UUID conversation,UUID contact,UUID lead,UUID connection,String participant,String provider,String asset,String waba,
                   String encryptedToken,String environment,boolean enabled,String verification,boolean subscribed,boolean testReady,
                   boolean productionReady,String businessNumber,Instant latestInbound) {}
    record Work(UUID id,Context context,String kind,String body,String templateName,String language,Map<String,String> parameters,
                UUID correlation,int attempt) {}
    record TemplateChoice(String name,String language,String category,String status,String parameterFormat,List<Map<String,Object>> components,
                          boolean supported,String unsupportedReason) {}

    WhatsAppOutboundService(JdbcTemplate db,IamService iam,LeadAccessPolicy accessPolicy,MetaGraphClient meta,CredentialCipher credentials,
        ObjectMapper json,TransactionTemplate tx,Clock clock,
        @Value("${app.outbound-dispatch-enabled:false}")boolean dispatchEnabled,
        @Value("${app.outbound-max-attempts:5}")int maxAttempts,
        @Value("${app.whatsapp-service-window-hours:24}")long windowHours,
        @Value("${app.meta-template-cache-minutes:15}")long templateCacheMinutes){
        this.db=db;this.iam=iam;this.accessPolicy=accessPolicy;this.meta=meta;this.credentials=credentials;this.json=json;this.tx=tx;this.clock=clock;
        this.dispatchEnabled=dispatchEnabled;this.maxAttempts=maxAttempts;this.window=Duration.ofHours(windowHours);this.templateCache=Duration.ofMinutes(templateCacheMinutes);
    }

    Map<String,Object> eligibility(String token,UUID wid,UUID conversation,boolean refreshTemplates){
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");Context context=context(access,conversation);
        String templateError=null;if(refreshTemplates||templatesStale(context.connection))try{refreshTemplates(context);}catch(RuntimeException e){templateError="Template refresh is unavailable; cached results are shown";}
        return eligibility(access,context,templateError);
    }

    private Map<String,Object> eligibility(IamService.Access access,Context c,String templateError){
        Instant now=clock.instant(),expires=c.latestInbound==null?null:c.latestInbound.plus(window);boolean open=expires!=null&&now.isBefore(expires);
        String all=latestPreference(c.contact,"WHATSAPP_ALL"),marketing=latestPreference(c.contact,"WHATSAPP_MARKETING");
        boolean optedOut="OPT_OUT".equals(all),generalConsent="OPT_IN".equals(all),healthy=healthy(c),serviceConsent=c.latestInbound!=null;
        List<Map<String,Object>> templates=templateMaps(c,marketing,generalConsent,optedOut);boolean approved=templates.stream().anyMatch(x->Boolean.TRUE.equals(x.get("eligible")));
        var reasons=new ArrayList<String>();
        if(!dispatchEnabled)reasons.add("Outbound dispatch is paused by the operator");
        if(!healthy)reasons.add(connectionReason(c));
        if(c.lead==null)reasons.add("Link this conversation to an opportunity before replying");
        if(optedOut)reasons.add("This contact has opted out of WhatsApp messages");
        if(!serviceConsent)reasons.add("No qualifying inbound customer message establishes a service window");
        if(!open)reasons.add("The 24-hour customer-service window is closed; use an eligible approved template");
        if(!generalConsent)reasons.add("Approved templates require recorded WhatsApp consent");
        if(templateError!=null)reasons.add(templateError);
        boolean base=dispatchEnabled&&healthy&&c.lead!=null&&!optedOut;
        return map("conversationId",c.conversation,"connectionId",c.connection,"sendingNumber",c.businessNumber,"latestCustomerMessageAt",c.latestInbound,
            "windowExpiresAt",expires,"windowOpen",open,"freeFormAllowed",base&&serviceConsent&&open,"templateAllowed",base&&generalConsent&&approved,
            "templateRequired",base&&!open,"optedOut",optedOut,"consentRecorded",generalConsent,"dispatchPaused",!dispatchEnabled,
            "reasons",reasons,"templates",templates);
    }

    @Transactional
    Map<String,Object> queue(String token,UUID wid,UUID conversation,Reply input){
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");Context c=context(access,conversation);
        String requestId=text(input.requestId);if(requestId==null||requestId.length()>120)throw bad("A client request ID of at most 120 characters is required");
        String kind=Objects.requireNonNullElse(text(input.kind),"FREE_FORM").toUpperCase(Locale.ROOT);if(!Set.of("FREE_FORM","TEMPLATE").contains(kind))throw bad("Choose FREE_FORM or TEMPLATE");
        Map<String,String> parameters=cleanParameters(input.parameters);String body=null,preview,templateName=null,language=null,category=null;
        Map<String,Object> current=eligibility(access,c,null);
        if("FREE_FORM".equals(kind)){
            body=text(input.text);if(body==null)throw bad("Enter a reply");if(body.length()>4096)throw bad("WhatsApp text replies are limited to 4096 characters");
            if(!Boolean.TRUE.equals(current.get("freeFormAllowed")))throw blocked(firstReason(current));preview=body;
        }else{
            templateName=text(input.templateName);language=text(input.language);if(templateName==null||language==null)throw bad("Choose an approved template and language");
            TemplateChoice template=findTemplate(c.connection,templateName,language);validateTemplateEligibility(c,template);preview=preview(template,parameters);category=template.category;
            if(!Boolean.TRUE.equals(current.get("templateAllowed")))throw blocked(firstReason(current));
        }
        String fingerprint=fingerprint(c.conversation,kind,body,templateName,language,parameters);UUID id=UUID.randomUUID(),correlation=UUID.randomUUID();
        int inserted=db.update("insert into outbound_send(id,workspace_id,conversation_id,connection_id,lead_id,contact_id,rep_membership_id,client_request_id,request_fingerprint,correlation_id,kind,body,template_name,template_language,template_category,template_parameters,rendered_preview) values(?,?,?,?,?,?,?,?,?,?,?::outbound_message_kind,?,?,?,?,?::jsonb,?) on conflict(workspace_id,client_request_id) do nothing",
            id,wid,c.conversation,c.connection,c.lead,c.contact,access.membershipId(),requestId,fingerprint,correlation,kind,body,templateName,language,category,string(parameters),preview);
        if(inserted==0){Map<String,Object> existing=sendByRequest(wid,requestId);if(!fingerprint.equals(existing.get("requestFingerprint")))throw new ApiException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","That client request ID was already used for different reply content");return existing;}
        Instant now=clock.instant();db.update("insert into conversation_message(workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,content_type,body,provider_occurred_at,received_at,rep_membership_id,delivery_state,lead_id,provider_content,outbound_send_id) values(?,?,?,'WHATSAPP_CLOUD',?,'OUTBOUND',?,?,?,? ,?,'QUEUED',?,?::jsonb,?)",
            wid,c.conversation,c.connection,"pending:"+id,"TEMPLATE".equals(kind)?"TEMPLATE":"TEXT",preview,offset(now),offset(now),access.membershipId(),c.lead,string(map("kind",kind,"templateName",templateName,"language",language)),id);
        activity(wid,c.lead,"OUTBOUND_MESSAGE_QUEUED",access.user().id(),access.user().name(),map("outboundSendId",id,"conversationId",c.conversation,"kind",kind,"correlationId",correlation),now);
        iam.audit(wid,access.user().id(),"OUTBOUND_MESSAGE_QUEUED","outbound_send",id,map("conversationId",c.conversation,"kind",kind,"correlationId",correlation),null);
        return send(id);
    }

    int processDue(){
        if(!dispatchEnabled)return 0;
        var abandoned=db.query("select id from outbound_send where state='DISPATCHING' and dispatch_started_at<current_timestamp-interval '5 minutes'",(r,n)->r.getObject(1,UUID.class));
        for(UUID id:abandoned)markFailure(id,"UNCERTAIN","ABANDONED_DISPATCH","The send attempt was interrupted after dispatch began",true);
        var ids=db.query("select id from outbound_send where state in('QUEUED','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp order by created_at,id limit 20",(r,n)->r.getObject(1,UUID.class));
        int accepted=0;for(UUID id:ids)if(processOne(id))accepted++;return accepted;
    }

    boolean processOne(UUID id){
        if(!dispatchEnabled)return false;
        Work initial;try{initial=loadWork(id);}catch(ApiException e){markFailure(id,"BLOCKED","ACCESS_REVOKED","The original sender no longer has access",false);return false;}if(initial==null)return false;
        if("TEMPLATE".equals(initial.kind))try{refreshTemplates(initial.context);}catch(MetaGraphClient.GraphFailure e){safePreDispatchFailure(id,initial.attempt,e.getMessage(),e.transientFailure);return false;}catch(Exception e){safePreDispatchFailure(id,initial.attempt,"Template eligibility could not be refreshed",true);return false;}
        Work work=tx.execute(s->claim(id));if(work==null)return false;
        try{
            TemplateChoice template="TEMPLATE".equals(work.kind)?findTemplate(work.context.connection,work.templateName,work.language):null;
            if(template!=null)validateTemplateEligibility(work.context,template);
            Map<String,Object> payload=payload(work,template);String accessToken=credentials.decrypt(work.context.encryptedToken);
            MetaGraphClient.SendResult result=meta.sendMessage(work.context.asset,accessToken,payload);accepted(work.id,result.providerMessageId());return true;
        }catch(MetaGraphClient.SendFailure e){
            if(e.outcome==MetaGraphClient.SendOutcome.CONFIRMED_RETRYABLE&&work.attempt<maxAttempts)retry(work.id,work.attempt,e.providerCode,e.getMessage());
            else if(e.outcome==MetaGraphClient.SendOutcome.UNCERTAIN)markFailure(work.id,"UNCERTAIN",e.providerCode,e.getMessage(),true);
            else markFailure(work.id,"FAILED",e.providerCode,e.getMessage(),false);return false;
        }catch(ApiException e){markFailure(work.id,"BLOCKED","ELIGIBILITY_CHANGED",e.getMessage(),false);return false;
        }catch(Exception e){markFailure(work.id,"UNCERTAIN","DISPATCH_EXCEPTION","Provider outcome could not be established",true);return false;}
    }

    private Work claim(UUID id){
        var rows=db.query("select workspace_id,rep_membership_id from outbound_send where id=? and state in('QUEUED','RETRY_SCHEDULED') for update skip locked",(r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},id);if(rows.isEmpty())return null;
        UUID wid=rows.getFirst()[0],membership=rows.getFirst()[1];IamService.Access access;
        try{access=iam.requireMembership(wid,membership,"VIEW_SALES_DATA");}catch(ApiException e){markFailure(id,"BLOCKED","ACCESS_REVOKED","The original sender no longer has access",false);return null;}
        Work work;try{work=loadWork(id);}catch(ApiException e){markFailure(id,"BLOCKED","ACCESS_REVOKED","The original sender no longer has access",false);return null;}if(work==null)return null;Map<String,Object> eligibility=eligibility(access,work.context,null);
        boolean allowed="FREE_FORM".equals(work.kind)?Boolean.TRUE.equals(eligibility.get("freeFormAllowed")):Boolean.TRUE.equals(eligibility.get("templateAllowed"));
        if(!allowed){markFailure(id,"BLOCKED","ELIGIBILITY_CHANGED",firstReason(eligibility),false);return null;}
        if("TEMPLATE".equals(work.kind))validateTemplateEligibility(work.context,findTemplate(work.context.connection,work.templateName,work.language));
        int attempt=work.attempt+1;db.update("update outbound_send set state='DISPATCHING',attempt_count=?,dispatch_started_at=current_timestamp,updated_at=current_timestamp,version=version+1 where id=?",attempt,id);
        return new Work(work.id,work.context,work.kind,work.body,work.templateName,work.language,work.parameters,work.correlation,attempt);
    }

    private Work loadWork(UUID id){
        var rows=db.query("select s.workspace_id,s.conversation_id,s.kind::text,s.body,s.template_name,s.template_language,s.template_parameters::text,s.correlation_id,s.attempt_count,s.rep_membership_id from outbound_send s where s.id=? and s.state in('QUEUED','RETRY_SCHEDULED')",
            (r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getObject(8,UUID.class),r.getInt(9),r.getObject(10,UUID.class)},id);
        if(rows.isEmpty())return null;Object[] row=rows.getFirst();IamService.Access access=iam.requireMembership((UUID)row[0],(UUID)row[9],"VIEW_SALES_DATA");
        return new Work(id,context(access,(UUID)row[1]),(String)row[2],(String)row[3],(String)row[4],(String)row[5],stringMap((String)row[6]),(UUID)row[7],(int)row[8]);
    }

    private void accepted(UUID id,String providerId){tx.executeWithoutResult(s->{var rows=db.query("select state::text,connection_id,correlation_id from outbound_send where id=? for update",(r,n)->new Object[]{r.getString(1),r.getObject(2,UUID.class),r.getObject(3,UUID.class)},id);if(rows.isEmpty())return;String state=(String)rows.getFirst()[0];db.update("update outbound_send set provider_message_id=coalesce(provider_message_id,?),provider_accepted_at=coalesce(provider_accepted_at,current_timestamp),state=case when state in('DISPATCHING','QUEUED','RETRY_SCHEDULED','UNCERTAIN') then 'ACCEPTED'::outbound_send_state else state end,dispatch_started_at=null,failure_code=null,failure_reason=null,review_required=false,updated_at=current_timestamp,version=version+1 where id=?",providerId,id);db.update("update conversation_message set provider_message_id=?,delivery_state=case when delivery_state in('QUEUED','UNCERTAIN') then 'ACCEPTED' else delivery_state end where outbound_send_id=?",providerId,id);reconcile(id,(UUID)rows.getFirst()[1],providerId,(UUID)rows.getFirst()[2]);});log.info("outbound.accepted send={} provider=WHATSAPP_CLOUD",id);}

    private void safePreDispatchFailure(UUID id,int priorAttempt,String reason,boolean retryable){int attempt=priorAttempt+1;if(retryable&&attempt<maxAttempts)retry(id,attempt,"TEMPLATE_REFRESH",reason);else markFailure(id,"FAILED","TEMPLATE_REFRESH",reason,false);}
    private void retry(UUID id,int attempt,String code,String reason){long seconds=Math.min(300,1L<<Math.min(attempt,8));tx.executeWithoutResult(s->{db.update("update outbound_send set state='RETRY_SCHEDULED',attempt_count=greatest(attempt_count,?),next_attempt_at=current_timestamp+(? * interval '1 second'),dispatch_started_at=null,failure_code=?,failure_reason=?,updated_at=current_timestamp,version=version+1 where id=? and state not in('SENT','DELIVERED','READ','FAILED')",attempt,seconds,code,safe(reason),id);db.update("update conversation_message set delivery_state='QUEUED' where outbound_send_id=? and delivery_state not in('SENT','DELIVERED','READ','FAILED')",id);});log.warn("outbound.retry send={} attempt={} code={}",id,attempt,code);}
    private void markFailure(UUID id,String state,String code,String reason,boolean review){tx.executeWithoutResult(s->{var rows=db.query("select workspace_id,lead_id,rep_membership_id,state::text from outbound_send where id=? for update",(r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getString(4)},id);if(rows.isEmpty())return;String current=(String)rows.getFirst()[3];if(Set.of("SENT","DELIVERED","READ","FAILED").contains(current))return;db.update("update outbound_send set state=?::outbound_send_state,dispatch_started_at=null,failure_code=?,failure_reason=?,review_required=?,updated_at=current_timestamp,version=version+1 where id=?",state,code,safe(reason),review,id);db.update("update conversation_message set delivery_state=? where outbound_send_id=?",state,id);Object[] row=rows.getFirst();IamService.Access access;try{access=iam.requireMembership((UUID)row[0],(UUID)row[2],null);}catch(Exception e){access=null;}activity((UUID)row[0],(UUID)row[1],"OUTBOUND_MESSAGE_STATUS",access==null?null:access.user().id(),access==null?"System":access.user().name(),map("outboundSendId",id,"state",state,"failureCode",code),clock.instant());});log.warn("outbound.outcome send={} state={} code={}",id,state,code);}

    void handleStatus(UUID wid,UUID connection,Map<String,Object> providerStatus){
        String providerId=text(providerStatus.get("id")),status=Objects.requireNonNullElse(text(providerStatus.get("status")),"unknown").toUpperCase(Locale.ROOT);
        if(providerId==null||!Set.of("SENT","DELIVERED","READ","FAILED").contains(status))return;
        Instant occurred=epoch(providerStatus.get("timestamp"));
        UUID correlation=uuid(providerStatus.get("biz_opaque_callback_data"));
        Map<String,Object> failure=firstMap(providerStatus.get("errors"));
        String code=text(failure.get("code")),reason=failureReason(failure);
        tx.executeWithoutResult(s->{
            int inserted=db.update("insert into outbound_status_update(workspace_id,connection_id,provider_message_id,correlation_id,status,provider_occurred_at,failure_code,failure_reason) values(?,?,?,?,?,?,?,?) on conflict(connection_id,provider_message_id,status,provider_occurred_at) do nothing",wid,connection,providerId,correlation,status,offset(occurred),code,reason);
            if(inserted==0)return;
            List<UUID> matches=correlation==null
                ?db.query("select id from outbound_send where workspace_id=? and connection_id=? and provider_message_id=? order by created_at limit 1",(r,n)->r.getObject(1,UUID.class),wid,connection,providerId)
                :db.query("select id from outbound_send where workspace_id=? and connection_id=? and (provider_message_id=? or correlation_id=?) order by created_at limit 1",(r,n)->r.getObject(1,UUID.class),wid,connection,providerId,correlation);
            UUID send=matches.stream().findFirst().orElse(null);
            if(send==null)return;
            db.update("update outbound_status_update set outbound_send_id=?,matched_at=current_timestamp where connection_id=? and provider_message_id=? and status=? and provider_occurred_at=?",send,connection,providerId,status,offset(occurred));
            applyStatus(send,providerId,status,occurred,code,reason);
        });
    }

    private void reconcile(UUID send,UUID connection,String providerId,UUID correlation){var updates=db.query("select id,status,provider_occurred_at,failure_code,failure_reason,provider_message_id from outbound_status_update where connection_id=? and outbound_send_id is null and (provider_message_id=? or (? is not null and correlation_id=?)) order by provider_occurred_at,id",(r,n)->new Object[]{r.getObject(1,UUID.class),r.getString(2),r.getObject(3,OffsetDateTime.class).toInstant(),r.getString(4),r.getString(5),r.getString(6)},connection,providerId,correlation,correlation);for(Object[] u:updates){db.update("update outbound_status_update set outbound_send_id=?,matched_at=current_timestamp where id=?",send,u[0]);applyStatus(send,(String)u[5],(String)u[1],(Instant)u[2],(String)u[3],(String)u[4]);}}
    private void applyStatus(UUID send,String providerId,String incoming,Instant occurred,String code,String reason){var rows=db.query("select workspace_id,lead_id,state::text,rep_membership_id from outbound_send where id=? for update",(r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getObject(4,UUID.class)},send);if(rows.isEmpty())return;Object[] row=rows.getFirst();String current=(String)row[2];if(!advances(current,incoming))return;db.update("update outbound_send set provider_message_id=coalesce(provider_message_id,?),state=?::outbound_send_state,provider_status_at=?,failure_code=?,failure_reason=?,review_required=false,dispatch_started_at=null,updated_at=current_timestamp,version=version+1 where id=?",providerId,incoming,offset(occurred),code,"FAILED".equals(incoming)?safe(reason):null,send);db.update("update conversation_message set provider_message_id=?,delivery_state=? where outbound_send_id=?",providerId,incoming,send);IamService.Access access;try{access=iam.requireMembership((UUID)row[0],(UUID)row[3],null);}catch(Exception e){access=null;}activity((UUID)row[0],(UUID)row[1],"OUTBOUND_MESSAGE_STATUS",access==null?null:access.user().id(),access==null?"System":access.user().name(),map("outboundSendId",send,"state",incoming,"failureCode",code),occurred);}
    private boolean advances(String current,String incoming){if("READ".equals(current)||"FAILED".equals(current))return false;if("DELIVERED".equals(current))return "READ".equals(incoming);if("FAILED".equals(incoming))return !Set.of("DELIVERED","READ").contains(current);return rank(incoming)>rank(current);}
    private int rank(String state){return switch(state){case"ACCEPTED"->1;case"SENT"->2;case"DELIVERED"->3;case"READ"->4;default->0;};}

    void recordInboundPreference(UUID wid,UUID contact,UUID connection,UUID conversation,UUID message,String body,Instant occurred){
        db.update("insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,message_id,preference,scope,source,evidence_at,reason) values(?,?,?,?,?,'OPT_IN','WHATSAPP_SERVICE','INBOUND_CUSTOMER_MESSAGE',?,'Customer initiated or continued the WhatsApp conversation') on conflict(message_id,preference,scope) where message_id is not null do nothing",wid,contact,connection,conversation,message,offset(occurred));
        String normalized=body==null?"":body.toLowerCase(Locale.ROOT).replaceAll("[^a-z]","");if(!OPT_OUT_WORDS.contains(normalized))return;
        int inserted=db.update("insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,message_id,preference,scope,source,evidence_at,reason) values(?,?,?,?,?,'OPT_OUT','WHATSAPP_ALL','INBOUND_KEYWORD',?,'Customer sent an explicit opt-out keyword') on conflict(message_id,preference,scope) where message_id is not null do nothing",wid,contact,connection,conversation,message,offset(occurred));
        if(inserted==1){UUID lead=db.queryForObject("select lead_id from conversation where workspace_id=? and id=?",UUID.class,wid,conversation);if(lead!=null)activity(wid,lead,"MESSAGING_PREFERENCE_CHANGED",null,"Customer",map("preference","OPT_OUT","scope","WHATSAPP_ALL","source","INBOUND_KEYWORD"),occurred);}
    }

    @Transactional Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason){
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");Context c=context(access,conversation);String p=Objects.toString(preference,"").toUpperCase(Locale.ROOT),s=Objects.toString(scope,"").toUpperCase(Locale.ROOT);if(!Set.of("OPT_IN","OPT_OUT").contains(p))throw bad("Choose OPT_IN or OPT_OUT");if(!Set.of("WHATSAPP_ALL","WHATSAPP_MARKETING").contains(s))throw bad("Choose WHATSAPP_ALL or WHATSAPP_MARKETING");if(text(reason)==null)throw bad("Record the consent or opt-out evidence");Instant now=clock.instant();UUID id=UUID.randomUUID();db.update("insert into contact_messaging_preference_event(id,workspace_id,contact_id,connection_id,conversation_id,preference,scope,source,evidence_at,actor_user_id,reason) values(?,?,?,?,?,?,?,'STAFF_RECORDED',?,?,?)",id,wid,c.contact,c.connection,c.conversation,p,s,offset(now),access.user().id(),reason.trim());activity(wid,c.lead,"MESSAGING_PREFERENCE_CHANGED",access.user().id(),access.user().name(),map("preference",p,"scope",s,"source","STAFF_RECORDED"),now);iam.audit(wid,access.user().id(),"MESSAGING_PREFERENCE_CHANGED","contact",c.contact,map("preference",p,"scope",s,"conversationId",conversation),reason.trim());return map("id",id,"preference",p,"scope",s,"evidenceAt",now,"source","STAFF_RECORDED");
    }

    private Context context(IamService.Access access,UUID conversation){if(db.queryForObject("select count(*) from conversation c where c.workspace_id=? and c.id=? and "+accessPolicy.conversationPredicate(access,"c"),Integer.class,access.workspaceId(),conversation)==0)throw hidden();var rows=db.query("select c.id,c.contact_id,c.lead_id,c.connection_id,c.external_participant_id,ic.provider,ic.external_asset_id,ic.waba_id,ic.secret_ciphertext,ic.environment::text,ic.enabled,ic.verification_state,ic.webhook_subscribed,ic.test_ready,ic.production_ready,ic.business_display_number,(select max(m.provider_occurred_at) from conversation_message m where m.workspace_id=c.workspace_id and m.conversation_id=c.id and m.direction='INBOUND') from conversation c join integration_connection ic on ic.id=c.connection_id and ic.workspace_id=c.workspace_id where c.workspace_id=? and c.id=?",(r,n)->new Context(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getString(10),r.getBoolean(11),r.getString(12),r.getBoolean(13),r.getBoolean(14),r.getBoolean(15),Objects.requireNonNullElse(r.getString(16),r.getString(7)),r.getObject(17,OffsetDateTime.class)==null?null:r.getObject(17,OffsetDateTime.class).toInstant()),access.workspaceId(),conversation);if(rows.isEmpty())throw hidden();return rows.getFirst();}
    private boolean healthy(Context c){return "WHATSAPP_CLOUD".equals(c.provider)&&c.enabled&&"VERIFIED".equals(c.verification)&&c.subscribed&&("PRODUCTION".equals(c.environment)?c.productionReady:c.testReady);}
    private String connectionReason(Context c){if(!"WHATSAPP_CLOUD".equals(c.provider))return "This conversation is not connected to WhatsApp Cloud API";if(!c.enabled)return "The WhatsApp connection is disabled";if(!"VERIFIED".equals(c.verification))return "The WhatsApp connection must be reverified";if(!c.subscribed)return "The WhatsApp webhook subscription is not verified";return "The WhatsApp connection is not ready for this environment";}
    private String latestPreference(UUID contact,String scope){return db.query("select preference from contact_messaging_preference_event where contact_id=? and scope=? order by evidence_at desc,created_at desc,id desc limit 1",(r,n)->r.getString(1),contact,scope).stream().findFirst().orElse(null);}

    private boolean templatesStale(UUID connection){OffsetDateTime synced=db.queryForObject("select max(synced_at) from whatsapp_template_cache where connection_id=?",OffsetDateTime.class,connection);return synced==null||synced.toInstant().isBefore(clock.instant().minus(templateCache));}
    private void refreshTemplates(Context c){if(!healthy(c))throw new MetaGraphClient.GraphFailure(connectionReason(c),false);List<MetaGraphClient.Template> values=meta.templates(c.waba,credentials.decrypt(c.encryptedToken));if(values==null)values=List.of();List<MetaGraphClient.Template> templates=values;tx.executeWithoutResult(s->{db.update("update whatsapp_template_cache set status='STALE',supported=false,unsupported_reason='Template was not returned by the latest provider refresh',synced_at=current_timestamp where connection_id=?",c.connection);for(MetaGraphClient.Template t:templates){String reason=unsupported(t.components(),t.parameterFormat()),components=string(t.components());db.update("insert into whatsapp_template_cache(workspace_id,connection_id,provider_template_id,name,language,category,status,parameter_format,components,supported,unsupported_reason,synced_at) values(?,?,?,?,?,?,?,?,?::jsonb,?,?,current_timestamp) on conflict(connection_id,name,language) do update set provider_template_id=excluded.provider_template_id,category=excluded.category,status=excluded.status,parameter_format=excluded.parameter_format,components=excluded.components,supported=excluded.supported,unsupported_reason=excluded.unsupported_reason,synced_at=current_timestamp",cWorkspace(c.connection),c.connection,t.id(),t.name(),t.language(),t.category(),t.status(),t.parameterFormat(),components,reason==null,reason);}});}
    private UUID cWorkspace(UUID connection){return db.queryForObject("select workspace_id from integration_connection where id=?",UUID.class,connection);}
    private String unsupported(List<Map<String,Object>> components,String format){if(!Set.of("POSITIONAL","NAMED").contains(Objects.toString(format,"").toUpperCase(Locale.ROOT)))return "The template parameter format is unsupported";for(Map<String,Object> component:components){String type=Objects.requireNonNullElse(text(component.get("type")),"").toUpperCase(Locale.ROOT),componentFormat=Objects.requireNonNullElse(text(component.get("format")),"TEXT").toUpperCase(Locale.ROOT);if(!Set.of("HEADER","BODY","FOOTER").contains(type))return "The "+type.toLowerCase(Locale.ROOT)+" component is not supported by this pilot";if("HEADER".equals(type)&&!"TEXT".equals(componentFormat))return "Media template headers are not supported by this pilot";}return null;}
    private TemplateChoice findTemplate(UUID connection,String name,String language){return db.query("select name,language,category,status,parameter_format,components::text,supported,unsupported_reason from whatsapp_template_cache where connection_id=? and name=? and language=?",(r,n)->new TemplateChoice(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),jsonList(r.getString(6)),r.getBoolean(7),r.getString(8)),connection,name,language).stream().findFirst().orElseThrow(()->bad("The selected template and language are not available on this WhatsApp account"));}
    private void validateTemplateEligibility(Context c,TemplateChoice template){if(!"APPROVED".equals(template.status))throw blocked("Template "+template.name+" ("+template.language+") is "+template.status.toLowerCase(Locale.ROOT)+"; refresh or choose an approved template");if(!template.supported)throw blocked(Objects.requireNonNullElse(template.unsupportedReason,"This template uses an unsupported component"));String all=latestPreference(c.contact,"WHATSAPP_ALL"),marketing=latestPreference(c.contact,"WHATSAPP_MARKETING");if(!"OPT_IN".equals(all))throw blocked("Recorded WhatsApp consent is required for template messages");if("MARKETING".equals(template.category)&&"OPT_OUT".equals(marketing))throw blocked("This contact opted out of WhatsApp marketing messages");}
    private List<Map<String,Object>> templateMaps(Context c,String marketing,boolean consent,boolean allOptOut){return db.query("select name,language,category,status,parameter_format,components::text,supported,unsupported_reason,synced_at from whatsapp_template_cache where connection_id=? order by name,language",(r,n)->{TemplateChoice t=new TemplateChoice(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),jsonList(r.getString(6)),r.getBoolean(7),r.getString(8));OffsetDateTime synced=r.getObject(9,OffsetDateTime.class);boolean fresh=synced!=null&&!synced.toInstant().isBefore(clock.instant().minus(templateCache));boolean eligible=fresh&&"APPROVED".equals(t.status)&&t.supported&&consent&&!allOptOut&&!("MARKETING".equals(t.category)&&"OPT_OUT".equals(marketing));String reason=eligible?null:!fresh?"Template status is stale; refresh templates before sending":templateReason(t,consent,allOptOut,marketing);return map("name",t.name,"language",t.language,"category",t.category,"status",t.status,"parameterFormat",t.parameterFormat,"preview",previewSkeleton(t),"parameters",requiredParameters(t),"eligible",eligible,"reason",reason,"syncedAt",synced);},c.connection);}
    private String templateReason(TemplateChoice t,boolean consent,boolean out,String marketing){if(out)return "Contact opted out";if(!consent)return "Recorded WhatsApp consent is required";if(!"APPROVED".equals(t.status))return "Template status is "+t.status;if(!t.supported)return t.unsupportedReason;if("MARKETING".equals(t.category)&&"OPT_OUT".equals(marketing))return "Contact opted out of marketing";return "Template is not eligible";}

    private List<Map<String,Object>> requiredParameters(TemplateChoice t){var out=new ArrayList<Map<String,Object>>();for(Map<String,Object> c:t.components){String type=Objects.requireNonNullElse(text(c.get("type")),"").toLowerCase(Locale.ROOT),value=Objects.requireNonNullElse(text(c.get("text")),"");Matcher matcher="NAMED".equals(t.parameterFormat)?NAMED.matcher(value):POSITIONAL.matcher(value);var seen=new LinkedHashSet<String>();while(matcher.find()){String token=matcher.group(1),key="NAMED".equals(t.parameterFormat)?token:type+"."+token;if(seen.add(key))out.add(map("key",key,"component",type,"label",token));}}return out;}
    private String preview(TemplateChoice t,Map<String,String> values){List<Map<String,Object>> required=requiredParameters(t);Set<String> keys=new LinkedHashSet<>();for(Map<String,Object> p:required)keys.add((String)p.get("key"));if(!values.keySet().equals(keys)){var missing=new LinkedHashSet<>(keys);missing.removeAll(values.keySet());var extra=new LinkedHashSet<>(values.keySet());extra.removeAll(keys);if(!missing.isEmpty())throw bad("Missing template parameters: "+String.join(", ",missing));if(!extra.isEmpty())throw bad("Unknown template parameters: "+String.join(", ",extra));}StringBuilder out=new StringBuilder();for(Map<String,Object> c:t.components){String type=Objects.requireNonNullElse(text(c.get("type")),"").toLowerCase(Locale.ROOT),value=Objects.requireNonNullElse(text(c.get("text")),"");Matcher matcher="NAMED".equals(t.parameterFormat)?NAMED.matcher(value):POSITIONAL.matcher(value);StringBuffer rendered=new StringBuffer();while(matcher.find()){String token=matcher.group(1),key="NAMED".equals(t.parameterFormat)?token:type+"."+token,replacement=text(values.get(key));if(replacement==null)throw bad("Template parameter "+key+" is required");matcher.appendReplacement(rendered,Matcher.quoteReplacement(replacement));}matcher.appendTail(rendered);if(!rendered.toString().isBlank()){if(!out.isEmpty())out.append('\n');out.append(rendered);}}return out.toString();}
    private String previewSkeleton(TemplateChoice t){StringBuilder out=new StringBuilder();for(Map<String,Object> c:t.components){String value=text(c.get("text"));if(value!=null){if(!out.isEmpty())out.append('\n');out.append(value);}}return out.toString();}
    private Map<String,Object> payload(Work work,TemplateChoice template){var payload=map("messaging_product","whatsapp","recipient_type","individual","to",work.context.participant,"biz_opaque_callback_data",work.correlation.toString());if("FREE_FORM".equals(work.kind)){payload.put("type","text");payload.put("text",map("preview_url",false,"body",work.body));return payload;}payload.put("type","template");var value=map("name",template.name,"language",map("code",template.language));var components=new ArrayList<Map<String,Object>>();for(Map<String,Object> c:template.components){String type=Objects.requireNonNullElse(text(c.get("type")),"").toLowerCase(Locale.ROOT),body=text(c.get("text"));if(body==null)continue;Matcher matcher="NAMED".equals(template.parameterFormat)?NAMED.matcher(body):POSITIONAL.matcher(body);var parameters=new ArrayList<Map<String,Object>>();var seen=new HashSet<String>();while(matcher.find()){String token=matcher.group(1),key="NAMED".equals(template.parameterFormat)?token:type+"."+token;if(!seen.add(key))continue;var p=map("type","text","text",work.parameters.get(key));if("NAMED".equals(template.parameterFormat))p.put("parameter_name",token);parameters.add(p);}if(!parameters.isEmpty())components.add(map("type",type,"parameters",parameters));}if(!components.isEmpty())value.put("components",components);payload.put("template",value);return payload;}

    private Map<String,Object> send(UUID id){return db.query("select s.id,s.client_request_id,s.request_fingerprint,s.correlation_id,s.kind::text,s.rendered_preview,s.state::text,s.provider_message_id,s.provider_accepted_at,s.provider_status_at,s.failure_code,s.failure_reason,s.review_required,s.created_at,u.display_name,s.template_name,s.template_language from outbound_send s join workspace_membership m on m.id=s.rep_membership_id and m.workspace_id=s.workspace_id join app_user u on u.id=m.user_id where s.id=?",(r,n)->map("id",r.getObject(1),"clientRequestId",r.getString(2),"requestFingerprint",r.getString(3),"correlationId",r.getObject(4),"kind",r.getString(5),"preview",r.getString(6),"state",r.getString(7),"providerMessageId",r.getString(8),"providerAcceptedAt",r.getObject(9),"providerStatusAt",r.getObject(10),"failureCode",r.getString(11),"failureReason",r.getString(12),"reviewRequired",r.getBoolean(13),"createdAt",r.getObject(14),"sentBy",r.getString(15),"templateName",r.getString(16),"templateLanguage",r.getString(17)),id).stream().findFirst().orElseThrow(this::hidden);}
    private Map<String,Object> sendByRequest(UUID wid,String request){return db.query("select id from outbound_send where workspace_id=? and client_request_id=?",(r,n)->send(r.getObject(1,UUID.class)),wid,request).stream().findFirst().orElseThrow(this::hidden);}
    private String fingerprint(UUID conversation,String kind,String body,String template,String language,Map<String,String> parameters){return sha256(conversation+"|"+kind+"|"+Objects.toString(body,"")+"|"+Objects.toString(template,"")+"|"+Objects.toString(language,"")+"|"+string(new TreeMap<>(parameters)));}
    private void activity(UUID wid,UUID lead,String type,UUID actor,String label,Map<String,Object> details,Instant occurred){if(lead==null)return;db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details,occurred_at) values(?,?,?::lead_activity_type,?,?,?::jsonb,?)",wid,lead,type,actor,label,string(details),offset(occurred));}
    private String firstReason(Map<String,Object> eligibility){Object reasons=eligibility.get("reasons");return reasons instanceof List<?> l&&!l.isEmpty()?Objects.toString(l.getFirst()):"This reply is not eligible";}
    private String failureReason(Map<String,Object> e){if(e.isEmpty())return null;String value=text(mapValue(e,"error_data","details"));if(value==null)value=text(e.get("message"));if(value==null)value=text(e.get("title"));return safe(value);}
    private Object mapValue(Map<String,Object> source,String object,String key){Object v=source.get(object);return v instanceof Map<?,?> m?m.get(key):null;}
    private Map<String,String> cleanParameters(Map<String,String> input){var out=new TreeMap<String,String>();if(input!=null)for(var e:input.entrySet()){String key=text(e.getKey()),value=text(e.getValue());if(key!=null&&value!=null)out.put(key,value);}return Map.copyOf(out);}
    private Map<String,String> stringMap(String value){try{Map<String,String> parsed=json.readValue(value,new TypeReference<>(){});return parsed==null?Map.of():Map.copyOf(parsed);}catch(Exception e){return Map.of();}}
    private List<Map<String,Object>> jsonList(String value){try{List<Map<String,Object>> parsed=json.readValue(value,new TypeReference<>(){});return parsed==null?List.of():List.copyOf(parsed);}catch(Exception e){return List.of();}}
    private Map<String,Object> firstMap(Object value){if(value instanceof List<?> l&&!l.isEmpty()&&l.getFirst() instanceof Map<?,?> m){var out=new LinkedHashMap<String,Object>();m.forEach((k,v)->out.put(k.toString(),v));return out;}return Map.of();}
    private Instant epoch(Object value){try{return value==null?clock.instant():Instant.ofEpochSecond(Long.parseLong(value.toString()));}catch(Exception e){return clock.instant();}}
    private UUID uuid(Object value){try{return value==null?null:UUID.fromString(value.toString());}catch(Exception e){return null;}}
    private OffsetDateTime offset(Instant value){return OffsetDateTime.ofInstant(value,ZoneOffset.UTC);}
    private String text(Object value){return value==null||value.toString().isBlank()?null:value.toString().trim();}
    private String safe(String value){if(value==null)return null;String clean=value.replaceAll("(?i)(access[_ -]?token|app[_ -]?secret)[^,; ]*","[redacted]");return clean.length()>1000?clean.substring(0,1000):clean;}
    private String string(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private String sha256(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> map(Object... values){var out=new LinkedHashMap<String,Object>();for(int i=0;i<values.length;i+=2)if(values[i+1]!=null)out.put((String)values[i],values[i+1]);return out;}
    private ApiException bad(String message){return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message);}
    private ApiException blocked(String message){return new ApiException(HttpStatus.CONFLICT,"SEND_NOT_ELIGIBLE",message);}
    private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
}
