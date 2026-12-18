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
    private final MessagingConsentService consent;
    private final boolean dispatchEnabled;private final int maxAttempts;private final Duration window;private final Duration templateCache;

    record Reply(String requestId,String kind,String text,String templateName,String language,Map<String,String> parameters,
                 String templateVersion) {
        Reply(String requestId,String kind,String text,String templateName,String language,Map<String,String> parameters) {
            this(requestId,kind,text,templateName,language,parameters,null);
        }
    }
    record Context(UUID conversation,UUID contact,UUID lead,UUID connection,String participant,String provider,String asset,String waba,
                   String encryptedToken,String environment,boolean enabled,String verification,boolean subscribed,boolean testReady,
                   boolean productionReady,String businessNumber,Instant latestInbound) {}
    private record Work(Context context,String kind,String body,String templateName,String language,Map<String,String> parameters,
                        UUID correlation,String templateFingerprint) {}
    private record TemplateChoice(String id,String name,String language,String category,String status,String parameterFormat,
                                  List<Map<String,Object>> components,boolean supported,String unsupportedReason,OffsetDateTime syncedAt) {}

    WhatsAppOutboundService(JdbcTemplate db,IamService iam,LeadAccessPolicy accessPolicy,MetaGraphClient meta,CredentialCipher credentials,
        ObjectMapper json,TransactionTemplate tx,Clock clock,MessagingConsentService consent,
        @Value("${app.outbound-dispatch-enabled:false}")boolean dispatchEnabled,
        @Value("${app.outbound-max-attempts:5}")int maxAttempts,
        @Value("${app.whatsapp-service-window-hours:24}")long windowHours,
        @Value("${app.meta-template-cache-minutes:15}")long templateCacheMinutes){
        this.db=db;this.iam=iam;this.accessPolicy=accessPolicy;this.meta=meta;this.credentials=credentials;this.json=json;this.tx=tx;this.clock=clock;
        this.consent=consent;
        this.dispatchEnabled=dispatchEnabled;this.maxAttempts=maxAttempts;this.window=Duration.ofHours(Math.min(24,windowHours));this.templateCache=Duration.ofMinutes(templateCacheMinutes);
    }

    Map<String,Object> eligibility(String token,UUID wid,UUID conversation,boolean refreshTemplates){
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");
        return eligibility(access,context(access,conversation),refreshTemplates);
    }

    Map<String,Object> eligibility(IamService.Access access,Context c,boolean refresh) {
        String error=null;
        if(healthy(c)&&(refresh||templatesStale(c.connection))) {
            try { refreshTemplates(c); }
            catch(MetaGraphClient.GraphFailure e) { error=e.getMessage(); }
            catch(IllegalStateException e) { error="Ask an administrator to reconnect WhatsApp to refresh templates."; }
        }
        return eligibility(access,c,error);
    }

    private Map<String,Object> eligibility(IamService.Access access,Context c,String templateError) {
        Instant now=clock.instant(), expires=c.latestInbound==null?null:c.latestInbound.plus(window);
        boolean open=expires!=null&&!now.isBefore(c.latestInbound)&&now.isBefore(expires);
        String all=consent.latest(c.contact,c.participant,"WHATSAPP_ALL");
        String marketing=consent.latest(c.contact,c.participant,"WHATSAPP_MARKETING");
        boolean optedOut="OPT_OUT".equals(all), generalConsent="OPT_IN".equals(all)||"UTILITY_ONLY".equals(all);
        if("UTILITY_ONLY".equals(all)) marketing="OPT_OUT";
        boolean canWrite=!"REPORTING_VIEWER".equals(access.role());
        boolean linked=c.lead!=null&&accessPolicy.canAccessLead(access,c.lead);
        boolean contactOnly=c.lead==null&&"WORKSPACE_ADMIN".equals(access.role())&&(c.conversation==null||
            Boolean.TRUE.equals(db.queryForObject("select link_state='CONTACT_ONLY' from conversation where workspace_id=? and id=?",
                Boolean.class,access.workspaceId(),c.conversation)));
        boolean validRecipient=c.conversation==null||recipientMatches(access.workspaceId(),c);
        boolean canRecord=canWrite&&validRecipient&&(linked||c.lead==null)&&c.contact!=null&&accessPolicy.canAccessContact(access,c.contact);
        var reasons=new ArrayList<String>();
        if(!canWrite) reasons.add("Your role cannot send messages.");
        if(!linked&&!contactOnly) reasons.add(c.lead==null?"Link this conversation to an opportunity before replying.":"Claim this lead or request access before sending.");
        if(!validRecipient) reasons.add("The recipient number has changed. Start a conversation with the current number.");
        if(optedOut) reasons.add("This recipient has opted out of WhatsApp messages.");
        if(!dispatchEnabled) reasons.add("Outbound dispatch is paused by the operator");
        if(!healthy(c)) reasons.add(connectionReason(c));
        boolean base=reasons.isEmpty();
        if(templateError!=null) reasons.add(templateError);
        List<Map<String,Object>> templates=templateMaps(c,marketing,generalConsent,optedOut);
        boolean approved=templates.stream().anyMatch(x->Boolean.TRUE.equals(x.get("eligible")));
        if(!generalConsent&&!optedOut) reasons.add("Record the customer's WhatsApp permission before sending an approved template.");
        if(generalConsent&&!approved&&healthy(c)&&templateError==null)
            reasons.add("No eligible approved templates. Refresh templates or check their approval and permitted purpose in WhatsApp Manager.");
        if(!open) reasons.add(c.latestInbound==null
            ?"The customer has not messaged this number yet. Use an approved template to start the conversation."
            :"The 24-hour customer service window is closed. Resume with an approved template.");
        boolean waiting=!open&&base&&generalConsent&&c.conversation!=null&&Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from outbound_send s join conversation_message m
                on m.workspace_id=s.workspace_id and m.outbound_send_id=s.id where s.workspace_id=? and s.conversation_id=?
                and s.kind='TEMPLATE' and s.state in ('ACCEPTED','SENT','DELIVERED','READ')
                and m.provider_occurred_at>coalesce(?::timestamptz,'-infinity'::timestamptz))
            """,Boolean.class,access.workspaceId(),c.conversation,c.latestInbound==null?null:offset(c.latestInbound)));
        return map("conversationId",c.conversation,"connectionId",c.connection,"sendingNumber",c.businessNumber,"latestCustomerMessageAt",c.latestInbound,
            "windowExpiresAt",expires,"windowOpen",open,"freeFormAllowed",base&&open,"templateAllowed",base&&approved&&templateError==null,
            "templateRequired",base&&!open,"optedOut",optedOut,"consentRecorded",generalConsent,"dispatchPaused",!dispatchEnabled,
            "canRecordConsent",canRecord,"canReconsent",canRecord&&access.permissions().contains("MANAGE_SALES"),"waitingForResponse",waiting,"reasons",reasons,"templates",templates);
    }

    private boolean recipientMatches(UUID wid,Context c) {
        return Boolean.TRUE.equals(db.queryForObject("""
            select (t.lead_id is null or exists(select 1 from lead l where l.id=t.lead_id and l.workspace_id=t.workspace_id
                      and l.contact_id=t.contact_id and t.link_state='LINKED'))
               and case when i.id is null then t.initiated_by is null
                        else i.contact_id=t.contact_id and i.confirmation_source<>'REPLACED_NUMBER' end
            from conversation t left join contact_channel_identity i on i.workspace_id=t.workspace_id
                and i.connection_id=t.connection_id and i.external_participant_id=t.external_participant_id
            where t.workspace_id=? and t.id=?
            """,Boolean.class,wid,c.conversation));
    }

    @Transactional
    Map<String,Object> queue(String token,UUID wid,UUID conversation,Reply input){
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");
        Context c=context(access,conversation);
        String requestId=text(input.requestId);
        if(requestId==null||requestId.length()>120) throw bad("A client request ID of at most 120 characters is required");
        String kind=Objects.requireNonNullElse(text(input.kind),"FREE_FORM").toUpperCase(Locale.ROOT);
        if(!Set.of("FREE_FORM","TEMPLATE").contains(kind)) throw bad("Choose FREE_FORM or TEMPLATE");
        Map<String,String> parameters=cleanParameters(input.parameters);
        String body=text(input.text),templateName=text(input.templateName),language=text(input.language);
        String fingerprint=fingerprint(c.conversation,kind,body,templateName,language,parameters);
        if(input.templateVersion!=null) fingerprint=sha256(fingerprint+"|"+input.templateVersion);
        var repeated=existingSend(wid,requestId,access.membershipId(),fingerprint);
        if(repeated.isPresent()) return repeated.get();

        Map<String,Object> current=eligibility(access,c,null);
        String preview,category=null,templateFingerprint=null;
        if("FREE_FORM".equals(kind)) {
            if(body==null) throw bad("Enter a reply");
            if(body.length()>4096) throw bad("WhatsApp text replies are limited to 4096 characters");
            if(templateName!=null||language!=null||!parameters.isEmpty()) throw bad("Remove template fields from a free-form message.");
            if(!Boolean.TRUE.equals(current.get("freeFormAllowed"))) throw blocked(firstReason(current));
            preview=body;
        } else {
            if(body!=null) throw bad("Use the approved template without changing its text.");
            if(templateName==null||language==null) throw bad("Choose an approved template and language");
            if(!Boolean.TRUE.equals(current.get("templateAllowed"))) throw blocked(firstReason(current));
            TemplateChoice template=findTemplate(c.connection,templateName,language);
            validateTemplateEligibility(c,template);
            preview=preview(template,parameters);
            category=template.category;
            templateFingerprint=templateFingerprint(template);
            if(input.templateVersion!=null&&!input.templateVersion.equals(templateFingerprint))
                throw blocked("This template changed. Refresh the templates and review the new preview before sending.");
        }
        UUID id=UUID.randomUUID(),correlation=UUID.randomUUID();
        int inserted=db.update("""
            insert into outbound_send(id,workspace_id,conversation_id,connection_id,lead_id,contact_id,rep_membership_id,
              client_request_id,request_fingerprint,correlation_id,kind,body,template_name,template_language,template_category,
              template_parameters,rendered_preview,recipient_phone,template_fingerprint)
            values(?,?,?,?,?,?,?,?,?,?,?::outbound_message_kind,?,?,?,?,?::jsonb,?,?,?)
            on conflict(workspace_id,client_request_id) do nothing
            """,id,wid,c.conversation,c.connection,c.lead,c.contact,access.membershipId(),requestId,fingerprint,correlation,
                kind,body,templateName,language,category,string(parameters),preview,c.participant,templateFingerprint);
        if(inserted==0) return existingSend(wid,requestId,access.membershipId(),fingerprint).orElseThrow(this::hidden);
        Instant now=clock.instant();
        db.update("""
            insert into conversation_message(workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,
              content_type,body,provider_occurred_at,received_at,rep_membership_id,delivery_state,lead_id,provider_content,outbound_send_id)
            values(?,?,?,'WHATSAPP_CLOUD',?,'OUTBOUND',?,?,?,?,?,'QUEUED',?,?::jsonb,?)
            """,wid,c.conversation,c.connection,"pending:"+id,"TEMPLATE".equals(kind)?"TEMPLATE":"TEXT",preview,offset(now),offset(now),
                access.membershipId(),c.lead,string(map("kind",kind,"templateName",templateName,"language",language)),id);
        db.update("update conversation set updated_at=current_timestamp where workspace_id=? and id=?",wid,c.conversation);
        var details=map("outboundSendId",id,"conversationId",c.conversation,"kind",kind,"correlationId",correlation,
            "channel","WHATSAPP","templateName",templateName,"language",language);
        activity(wid,c.lead,"OUTBOUND_MESSAGE_QUEUED",access.user().id(),access.user().name(),details,now);
        iam.audit(wid,access.user().id(),"OUTBOUND_MESSAGE_QUEUED","outbound_send",id,details,null);
        return send(id);
    }

    private Optional<Map<String,Object>> existingSend(UUID wid,String requestId,UUID actor,String fingerprint) {
        return db.query("select id,rep_membership_id,request_fingerprint from outbound_send where workspace_id=? and client_request_id=?",
            (r,n)->{
                if(!actor.equals(r.getObject(2))||!fingerprint.equals(r.getString(3)))
                    throw new ApiException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","That request ID was already used for a different message.");
                return send(r.getObject(1,UUID.class));
            },wid,requestId).stream().findFirst();
    }

    int processDue() {
        if(!dispatchEnabled) return 0;
        var abandoned=db.query("select id,attempt_count from outbound_send where state='DISPATCHING' and dispatch_started_at<current_timestamp-interval '5 minutes'",
            (r,n)->Map.entry(r.getObject(1,UUID.class),r.getInt(2)));
        for(var item:abandoned) failure(item.getKey(),item.getValue(),true,"UNCERTAIN","ABANDONED_DISPATCH",
            "The send was interrupted. Check for a status update before sending again.");
        var ids=db.query("select id from outbound_send where state in('QUEUED','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp order by created_at,id limit 20",
            (r,n)->r.getObject(1,UUID.class));
        int accepted=0;
        for(UUID id:ids) if(processOne(id)) accepted++;
        return accepted;
    }

    private record Dispatch(Work work,Map<String,Object> payload,String token) {}

    boolean processOne(UUID id) {
        if(!dispatchEnabled) return false;
        var attempts=db.query("select attempt_count from outbound_send where id=? and state in ('QUEUED','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp",
            (r,n)->r.getInt(1),id);
        if(attempts.isEmpty()) return false;
        int prior=attempts.getFirst();
        // Refresh without holding a transaction open across a Graph request. Another worker
        // can advance the send while we wait, so the claim and any failure must match this attempt.
        try {
            Work initial=loadWork(id);
            if(initial==null) return false;
            if("TEMPLATE".equals(initial.kind)) refreshTemplates(initial.context);
        } catch(ApiException e) {
            failure(id,prior,false,"BLOCKED","ACCESS_REVOKED","The original sender or recipient is no longer eligible.");
            return false;
        } catch(MetaGraphClient.GraphFailure e) {
            String state=e.transientFailure&&prior+1<maxAttempts?"RETRY_SCHEDULED":"FAILED";
            failure(id,prior,false,state,"TEMPLATE_REFRESH",e.getMessage());
            return false;
        } catch(IllegalStateException e) {
            failure(id,prior,false,"BLOCKED","CREDENTIALS","Ask an administrator to reconnect WhatsApp.");
            return false;
        }

        Dispatch dispatch=tx.execute(s->claim(id,prior));
        if(dispatch==null) return false;
        try {
            MetaGraphClient.SendResult result=meta.sendMessage(dispatch.work.context.asset,dispatch.token,dispatch.payload);
            accepted(id,result.providerMessageId());
            return true;
        } catch(MetaGraphClient.SendFailure e) {
            String state=switch(e.outcome) {
                case CONFIRMED_RETRYABLE -> prior+1<maxAttempts?"RETRY_SCHEDULED":"FAILED";
                case UNCERTAIN -> "UNCERTAIN";
                case CONFIRMED_FAILURE -> "FAILED";
            };
            failure(id,prior+1,true,state,e.providerCode,e.getMessage());
        } catch(Exception e) {
            failure(id,prior+1,true,"UNCERTAIN","DISPATCH_EXCEPTION","The outcome is uncertain. Check for a status update before sending again.");
        }
        return false;
    }

    private Dispatch claim(UUID id,int prior) {
        var rows=db.query("""
            select workspace_id,rep_membership_id from outbound_send where id=? and attempt_count=?
              and state in('QUEUED','RETRY_SCHEDULED') and next_attempt_at<=current_timestamp for update skip locked
            """,(r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},id,prior);
        if(rows.isEmpty()) return null;
        try {
            Work work=loadWork(id);
            if(work==null) return null;
            IamService.Access access=iam.requireMembership(rows.getFirst()[0],rows.getFirst()[1],"VIEW_SALES_DATA");
            var current=eligibility(access,work.context,null);
            boolean isTemplate="TEMPLATE".equals(work.kind);
            if(!Boolean.TRUE.equals(current.get(isTemplate?"templateAllowed":"freeFormAllowed")))
                throw blocked(firstReason(current));
            TemplateChoice template=null;
            if(isTemplate) {
                template=findTemplate(work.context.connection,work.templateName,work.language);
                validateTemplateEligibility(work.context,template);
                if(work.templateFingerprint!=null&&!work.templateFingerprint.equals(templateFingerprint(template)))
                    throw blocked("The approved template changed. Review its current text before sending again.");
                preview(template,work.parameters);
            }
            var dispatch=new Dispatch(work,payload(work,template),credentials.decrypt(work.context.encryptedToken));
            db.update("update outbound_send set state='DISPATCHING',attempt_count=attempt_count+1,dispatch_started_at=current_timestamp,updated_at=current_timestamp,version=version+1 where id=?",id);
            return dispatch;
        } catch(ApiException e) {
            failure(id,prior,false,"BLOCKED","ELIGIBILITY_CHANGED",e.getMessage());
        } catch(IllegalStateException e) {
            failure(id,prior,false,"BLOCKED","CREDENTIALS","Ask an administrator to reconnect WhatsApp.");
        }
        return null;
    }

    private Work loadWork(UUID id) {
        return db.query("""
            select s.* from outbound_send s where s.id=? and s.state in ('QUEUED','RETRY_SCHEDULED')
            """,(r,n)->{
                IamService.Access access=iam.requireMembership(r.getObject("workspace_id",UUID.class),r.getObject("rep_membership_id",UUID.class),"VIEW_SALES_DATA");
                Context c=context(access,r.getObject("conversation_id",UUID.class));
                if(!Objects.equals(c.contact,r.getObject("contact_id"))||!Objects.equals(c.lead,r.getObject("lead_id"))
                    ||!Objects.equals(c.connection,r.getObject("connection_id"))
                    ||r.getString("recipient_phone")!=null&&!Objects.equals(c.participant,r.getString("recipient_phone")))
                    throw blocked("The conversation or recipient changed. Review it before sending again.");
                return new Work(c,r.getString("kind"),r.getString("body"),r.getString("template_name"),
                    r.getString("template_language"),stringMap(r.getString("template_parameters")),r.getObject("correlation_id",UUID.class),
                    r.getString("template_fingerprint"));
            },id).stream().findFirst().orElse(null);
    }

    private void accepted(UUID id,String providerId) {
        tx.executeWithoutResult(s->{
            var rows=db.query("select connection_id,correlation_id from outbound_send where id=? for update",
                (r,n)->new UUID[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class)},id);
            if(rows.isEmpty()) return;
            // A delivery or failure callback may precede the HTTP response. Retain that evidence.
            db.update("""
                update outbound_send set provider_message_id=coalesce(provider_message_id,?),
                provider_accepted_at=coalesce(provider_accepted_at,current_timestamp),
                state=case when state in('DISPATCHING','QUEUED','RETRY_SCHEDULED','UNCERTAIN') then 'ACCEPTED'::outbound_send_state else state end,
                dispatch_started_at=null,failure_code=case when state='FAILED' then failure_code end,
                failure_reason=case when state='FAILED' then failure_reason end,review_required=false,
                updated_at=current_timestamp,version=version+1 where id=?
                """,providerId,id);
            db.update("update conversation_message set provider_message_id=?,delivery_state=case when delivery_state in('QUEUED','UNCERTAIN') then 'ACCEPTED' else delivery_state end where outbound_send_id=?",providerId,id);
            reconcile(id,rows.getFirst()[0],providerId,rows.getFirst()[1]);
        });
        log.info("outbound.accepted send={} provider=WHATSAPP_CLOUD",id);
    }

    private void failure(UUID id,int expectedAttempt,boolean dispatched,String state,String code,String reason) {
        tx.executeWithoutResult(s->{
            String expected=dispatched?"state='DISPATCHING'":"state in ('QUEUED','RETRY_SCHEDULED')";
            int attempt=dispatched?expectedAttempt:expectedAttempt+1;
            boolean retry="RETRY_SCHEDULED".equals(state);
            int changed=db.update("""
                update outbound_send set state=?::outbound_send_state,attempt_count=?,
                  next_attempt_at=current_timestamp+(? * interval '1 second'),dispatch_started_at=null,
                  failure_code=?,failure_reason=?,review_required=?,updated_at=current_timestamp,version=version+1
                where id=? and attempt_count=? and
                """+expected,state,attempt,retry?1L<<Math.min(attempt,8):0,code,safe(reason),"UNCERTAIN".equals(state),id,expectedAttempt);
            if(changed==0) return;
            db.update("update conversation_message set delivery_state=? where outbound_send_id=?",retry?"QUEUED":state,id);
            if(!retry) statusActivity(id,state,code,clock.instant());
            log.warn("outbound.outcome send={} state={} code={}",id,state,code);
        });
    }

    private void statusActivity(UUID send,String state,String code,Instant occurred) {
        var row=db.queryForMap("""
            select s.workspace_id,s.lead_id,s.conversation_id,s.contact_id,s.connection_id,s.template_name,
              s.template_language,m.user_id,u.display_name,coalesce(s.recipient_phone,c.external_participant_id) as participant
            from outbound_send s join workspace_membership m on m.workspace_id=s.workspace_id and m.id=s.rep_membership_id
            join app_user u on u.id=m.user_id join conversation c on c.workspace_id=s.workspace_id and c.id=s.conversation_id
            where s.id=?
            """,send);
        UUID wid=(UUID)row.get("workspace_id"),lead=(UUID)row.get("lead_id");
        var details=map("outboundSendId",send,"state",state,"failureCode",code,"channel","WHATSAPP",
            "conversationId",row.get("conversation_id"),"templateName",row.get("template_name"),"language",row.get("template_language"));
        activity(wid,lead,"OUTBOUND_MESSAGE_STATUS",(UUID)row.get("user_id"),(String)row.get("display_name"),details,occurred);
        if("FAILED".equals(state)&&"131050".equals(code)) {
            db.update("""
                insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,
                recipient_phone,preference,scope,source,evidence_at,withdrawn_at,reason)
                values(?,?,?,?,?,'OPT_OUT','WHATSAPP_MARKETING','WHATSAPP_PROVIDER',?,?,'WhatsApp reported a marketing opt-out')
                """,wid,row.get("contact_id"),row.get("connection_id"),row.get("conversation_id"),row.get("participant"),
                offset(occurred),offset(occurred));
            activity(wid,lead,"MESSAGING_PREFERENCE_CHANGED",null,"WhatsApp",map("preference","OPT_OUT","scope","WHATSAPP_MARKETING",
                "source","WHATSAPP_PROVIDER","conversationId",row.get("conversation_id")),occurred);
        }
    }

    void handleStatus(UUID wid,UUID connection,Map<String,Object> providerStatus){
        String providerId=text(providerStatus.get("id")),status=Objects.requireNonNullElse(text(providerStatus.get("status")),"unknown").toUpperCase(Locale.ROOT);
        if(providerId==null||!Set.of("SENT","DELIVERED","READ","FAILED").contains(status))return;
        Instant occurred=epoch(providerStatus.get("timestamp"));
        UUID correlation=uuid(providerStatus.get("biz_opaque_callback_data"));
        Map<String,Object> failure=firstMap(providerStatus.get("errors"));
        String rawCode=text(failure.get("code"));
        String code=rawCode!=null&&rawCode.matches("[0-9]{1,10}")?rawCode:null;
        String reason="FAILED".equals(status)?MetaGraphClient.failureMessage(code):null;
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
    private void applyStatus(UUID send,String providerId,String incoming,Instant occurred,String code,String reason) {
        var rows=db.query("select state::text from outbound_send where id=? for update",(r,n)->r.getString(1),send);
        if(rows.isEmpty()||!advances(rows.getFirst(),incoming)) return;
        db.update("""
            update outbound_send set provider_message_id=coalesce(provider_message_id,?),state=?::outbound_send_state,
              provider_status_at=?,failure_code=?,failure_reason=?,review_required=false,dispatch_started_at=null,
              updated_at=current_timestamp,version=version+1 where id=?
            """,providerId,incoming,offset(occurred),code,"FAILED".equals(incoming)?safe(reason):null,send);
        db.update("update conversation_message set provider_message_id=?,delivery_state=? where outbound_send_id=?",providerId,incoming,send);
        statusActivity(send,incoming,code,occurred);
    }
    private boolean advances(String current,String incoming){if("READ".equals(current)||"FAILED".equals(current))return false;if("DELIVERED".equals(current))return "READ".equals(incoming);if("FAILED".equals(incoming))return !Set.of("DELIVERED","READ").contains(current);return rank(incoming)>rank(current);}
    private int rank(String state){return switch(state){case"ACCEPTED"->1;case"SENT"->2;case"DELIVERED"->3;case"READ"->4;default->0;};}

    void recordInboundPreference(UUID wid,UUID contact,UUID connection,UUID conversation,UUID message,String body,Instant occurred) {
        String participant=db.queryForObject("select external_participant_id from conversation where workspace_id=? and id=?",String.class,wid,conversation);
        db.update("""
            insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,message_id,
                recipient_phone,preference,scope,source,evidence_at,reason)
            values(?,?,?,?,?,?,'OPT_IN','WHATSAPP_SERVICE','INBOUND_CUSTOMER_MESSAGE',?,'Customer initiated or continued the WhatsApp conversation')
            on conflict(message_id,preference,scope) where message_id is not null do nothing
            """,wid,contact,connection,conversation,message,participant,offset(occurred));
        String normalized=body==null?"":body.toLowerCase(Locale.ROOT).replaceAll("[^a-z]","");
        if(!OPT_OUT_WORDS.contains(normalized)) return;
        int inserted=db.update("""
            insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,message_id,
                recipient_phone,preference,scope,source,evidence_at,withdrawn_at,reason)
            values(?,?,?,?,?,?,'OPT_OUT','WHATSAPP_ALL','INBOUND_KEYWORD',?,?,'Customer sent an explicit opt-out keyword')
            on conflict(message_id,preference,scope) where message_id is not null do nothing
            """,wid,contact,connection,conversation,message,participant,offset(occurred),offset(occurred));
        if(inserted==1) {
            UUID lead=db.queryForObject("select lead_id from conversation where workspace_id=? and id=?",UUID.class,wid,conversation);
            activity(wid,lead,"MESSAGING_PREFERENCE_CHANGED",null,"Customer",map("preference","OPT_OUT",
                "scope","WHATSAPP_ALL","source","INBOUND_KEYWORD","conversationId",conversation,"channel","WHATSAPP"),occurred);
        }
    }

    @Transactional
    Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason) {
        return recordPreference(token,wid,conversation,preference,scope,reason,null,null);
    }

    @Transactional
    Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason,String source,Instant evidenceAt) {
        IamService.Access access=iam.require(token,wid,"VIEW_SALES_DATA");
        Context c=context(access,conversation);
        if("REPORTING_VIEWER".equals(access.role())||!accessPolicy.canAccessContact(access,c.contact)) throw hidden();
        if(!recipientMatches(wid,c)) throw blocked("The recipient number has changed. Review this contact first.");
        return consent.record(access,c.contact,c.lead,c.connection,c.conversation,c.participant,preference,scope,
            source==null?"STAFF_RECORDED":source,evidenceAt==null?clock.instant():evidenceAt,reason);
    }

    Context context(IamService.Access access,UUID conversation) {
        return db.query("""
            select c.id,c.contact_id,c.lead_id,c.connection_id,c.external_participant_id,ic.provider,ic.external_asset_id,ic.waba_id,
              ic.secret_ciphertext,ic.environment::text,ic.enabled,ic.verification_state,ic.webhook_subscribed,ic.test_ready,
              ic.production_ready,ic.business_display_number,
              (select max(m.provider_occurred_at) from conversation_message m where m.workspace_id=c.workspace_id
               and m.conversation_id=c.id and m.direction='INBOUND' and m.provider_occurred_at<=?
               and m.content_type not in ('SYSTEM','REACTION','UNSUPPORTED','UNKNOWN')
               and not (m.provider_content @> '{"missingTimestamp":true}'::jsonb)
               and (m.sender_external_id is null or m.sender_external_id=c.external_participant_id))
            from conversation c join integration_connection ic on ic.id=c.connection_id and ic.workspace_id=c.workspace_id
            where c.workspace_id=? and c.id=? and
            """+accessPolicy.conversationPredicate(access,"c"),(r,n)->new Context(r.getObject(1,UUID.class),r.getObject(2,UUID.class),
                r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getString(5),r.getString(6),r.getString(7),r.getString(8),
                r.getString(9),r.getString(10),r.getBoolean(11),r.getString(12),r.getBoolean(13),r.getBoolean(14),r.getBoolean(15),
                Objects.requireNonNullElse(r.getString(16),r.getString(7)),
                r.getObject(17,OffsetDateTime.class)==null?null:r.getObject(17,OffsetDateTime.class).toInstant()),
            offset(clock.instant()),access.workspaceId(),conversation).stream().findFirst().orElseThrow(this::hidden);
    }

    boolean healthy(Context c) {
        return "WHATSAPP_CLOUD".equals(c.provider)&&c.enabled&&"VERIFIED".equals(c.verification)&&c.subscribed
            &&text(c.asset)!=null&&text(c.waba)!=null&&text(c.encryptedToken)!=null
            &&("PRODUCTION".equals(c.environment)?c.productionReady:"SANDBOX".equals(c.environment)&&c.testReady);
    }

    String connectionReason(Context c) {
        if(!"WHATSAPP_CLOUD".equals(c.provider)) return "This conversation is not connected to WhatsApp Cloud API.";
        if(Set.of("RESTRICTED","LOCKED","SUSPENDED","BANNED").contains(Objects.toString(c.verification,"")))
            return "The WhatsApp Business account is restricted or locked. Check WhatsApp Manager.";
        if(!c.enabled) return "The WhatsApp connection is disabled. Ask an administrator to reconnect it.";
        if(!"VERIFIED".equals(c.verification)||text(c.encryptedToken)==null) return "Ask an administrator to reverify the WhatsApp credentials.";
        if(!c.subscribed) return "The WhatsApp webhook subscription is not verified.";
        return "The WhatsApp connection is not ready for this environment.";
    }

    private boolean templatesStale(UUID connection){OffsetDateTime synced=db.queryForObject("select max(synced_at) from whatsapp_template_cache where connection_id=?",OffsetDateTime.class,connection);return synced==null||synced.toInstant().isBefore(clock.instant().minus(templateCache));}
    private void refreshTemplates(Context c) {
        if(!healthy(c)) throw new MetaGraphClient.GraphFailure(connectionReason(c),false);
        List<MetaGraphClient.Template> values=meta.templates(c.waba,credentials.decrypt(c.encryptedToken));
        if(values==null) throw new MetaGraphClient.GraphFailure("WhatsApp templates are unavailable. Try refreshing later.",true);
        tx.executeWithoutResult(s->{
            UUID wid=db.query("select workspace_id from integration_connection where id=? and waba_id=? and enabled for update",
                (r,n)->r.getObject(1,UUID.class),c.connection,c.waba).stream().findFirst()
                .orElseThrow(()->new MetaGraphClient.GraphFailure("The WhatsApp account changed. Refresh the connection.",false));
            OffsetDateTime synced=offset(clock.instant());
            db.update("""
                update whatsapp_template_cache set status='STALE',supported=false,
                unsupported_reason='Template was not returned by the latest provider refresh',synced_at=? where connection_id=?
                """,synced,c.connection);
            for(MetaGraphClient.Template t:values) {
                String reason=unsupported(t.components(),t.parameterFormat());
                db.update("""
                    insert into whatsapp_template_cache(workspace_id,connection_id,provider_template_id,name,language,category,
                    status,parameter_format,components,supported,unsupported_reason,synced_at) values(?,?,?,?,?,?,?,?,?::jsonb,?,?,?)
                    on conflict(connection_id,name,language) do update set provider_template_id=excluded.provider_template_id,
                    category=excluded.category,status=excluded.status,parameter_format=excluded.parameter_format,
                    components=excluded.components,supported=excluded.supported,unsupported_reason=excluded.unsupported_reason,
                    synced_at=excluded.synced_at
                    """,wid,c.connection,t.id(),t.name(),t.language(),t.category(),t.status(),t.parameterFormat(),
                        string(t.components()),reason==null,reason,synced);
            }
        });
    }

    private TemplateChoice templateRow(java.sql.ResultSet r,int row) throws java.sql.SQLException {
        return new TemplateChoice(r.getString("provider_template_id"),r.getString("name"),r.getString("language"),r.getString("category"),
            r.getString("status"),r.getString("parameter_format"),jsonList(r.getString("components")),r.getBoolean("supported"),
            r.getString("unsupported_reason"),r.getObject("synced_at",OffsetDateTime.class));
    }

    private TemplateChoice findTemplate(UUID connection,String name,String language) {
        return db.query("select * from whatsapp_template_cache where connection_id=? and name=? and language=?",
            this::templateRow,connection,name,language).stream().findFirst()
            .orElseThrow(()->bad("The selected template and language are not available on this WhatsApp account."));
    }

    private String templateFingerprint(TemplateChoice t) {
        return sha256(string(List.of(t.id,t.category,t.parameterFormat,t.components)));
    }

    private void validateTemplateEligibility(Context c,TemplateChoice template) {
        String all=consent.latest(c.contact,c.participant,"WHATSAPP_ALL");
        String marketing=consent.latest(c.contact,c.participant,"WHATSAPP_MARKETING");
        String reason=templateReason(template,"OPT_IN".equals(all)||"UTILITY_ONLY".equals(all),"OPT_OUT".equals(all),
            "UTILITY_ONLY".equals(all)?"OPT_OUT":marketing);
        if(reason!=null) throw blocked(reason);
    }

    private String templateReason(TemplateChoice t,boolean permitted,boolean optedOut,String marketing) {
        if(optedOut) return "Recipient opted out of WhatsApp messages.";
        if(!permitted) return "Recorded WhatsApp consent is required.";
        if(t.syncedAt==null||t.syncedAt.toInstant().isBefore(clock.instant().minus(templateCache)))
            return "Template status is stale; refresh templates before sending";
        if(!"APPROVED".equals(t.status)) return "Template status is "+t.status+". Choose an approved template.";
        if(!t.supported) return Objects.requireNonNullElse(t.unsupportedReason,"Unsupported WhatsApp template.");
        if(!Set.of("UTILITY","MARKETING").contains(t.category)) return "Use an approved utility or marketing template for sales conversations.";
        if("MARKETING".equals(t.category)&&"OPT_OUT".equals(marketing)) return "WhatsApp marketing permission is missing or withdrawn.";
        return unsupported(t.components,t.parameterFormat);
    }

    private List<Map<String,Object>> templateMaps(Context c,String marketing,boolean permitted,boolean optedOut) {
        return db.query("select * from whatsapp_template_cache where connection_id=? order by name,language",(r,n)->{
            TemplateChoice t=templateRow(r,n);
            String reason=templateReason(t,permitted,optedOut,marketing);
            List<Part> parts=parts(t);
            var fields=new LinkedHashMap<String,Map<String,Object>>();
            var order=new ArrayList<String>();
            var skeleton=new StringJoiner("\n");
            for(Part part:parts) {
                skeleton.add(part.text);
                Matcher matcher=part.matcher();
                while(matcher.find()) {
                    String label=matcher.group(1),key=part.key(label);
                    order.add(key);
                    fields.putIfAbsent(key,map("key",key,"component",part.type,"label",label));
                }
            }
            return map("name",t.name,"language",t.language,"category",t.category,"status",t.status,"parameterFormat",t.parameterFormat,
                "templateVersion",templateFingerprint(t),
                "preview",skeleton.toString(),"parameters",List.copyOf(fields.values()),"parameterOrder",order,
                "eligible",reason==null,"reason",reason,"syncedAt",t.syncedAt);
        },c.connection);
    }

    private String unsupported(List<Map<String,Object>> components,String format) {
        if(!"POSITIONAL".equals(format)&&!"NAMED".equals(format)) return "Unsupported template parameter format.";
        boolean body=false;
        for(var component:components) {
            String type=Objects.toString(component.get("type"),"").toUpperCase(Locale.ROOT);
            if("BUTTONS".equals(type)) {
                if(!(component.get("buttons") instanceof List<?> buttons)||buttons.isEmpty()) return "Missing button definitions.";
                for(Object item:buttons) {
                    if(!(item instanceof Map<?,?> button)||text(button.get("text"))==null) return "Missing button label.";
                    switch(Objects.toString(button.get("type"),"")) {
                        case "URL" -> {
                            String url=text(button.get("url"));
                            if(url==null||(url.contains("{{")&&(!url.endsWith("{{1}}")||url.indexOf("{{")!=url.length()-5)))
                                return "Only static URLs and a single dynamic URL suffix are supported.";
                        }
                        case "PHONE_NUMBER" -> { if(text(button.get("phone_number"))==null) return "Missing phone button number."; }
                        case "QUICK_REPLY" -> { }
                        default -> { return "Unsupported WhatsApp button type."; }
                    }
                }
                continue;
            }
            if(!Set.of("HEADER","BODY","FOOTER").contains(type)) return "Unsupported template component.";
            if("HEADER".equals(type)&&!"TEXT".equalsIgnoreCase(Objects.toString(component.get("format"),"TEXT")))
                return "Only text headers are supported.";
            String value=text(component.get("text"));
            if(value==null) return "Missing template text.";
            Pattern variables="NAMED".equals(format)?NAMED:POSITIONAL;
            if(variables.matcher(value).replaceAll("").contains("{{")||"FOOTER".equals(type)&&value.contains("{{"))
                return "Unsupported template variable format.";
            if("BODY".equals(type)) body=true;
        }
        return body?null:"A template body is required.";
    }

    // The same component representation drives field discovery, preview and provider parameters.
    // Positional variables restart at 1 for each header, body and dynamic button.
    private record Part(String type,String text,boolean named,Integer button,String subtype) {
        Matcher matcher() { return (named?NAMED:POSITIONAL).matcher(text); }
        String key(String label) { return named?label:type+"."+label; }
    }

    private List<Part> parts(TemplateChoice t) {
        var parts=new ArrayList<Part>();
        for(var component:t.components) {
            String type=Objects.toString(component.get("type"),"").toLowerCase(Locale.ROOT);
            if("buttons".equals(type)&&component.get("buttons") instanceof List<?> buttons) {
                for(int i=0;i<buttons.size();i++) {
                    if(!(buttons.get(i) instanceof Map<?,?> b)) continue;
                    String subtype=Objects.toString(b.get("type"),"").toLowerCase(Locale.ROOT);
                    String label=Objects.toString(b.get("text"),"");
                    if("url".equals(subtype)) label+=" · "+Objects.toString(b.get("url"),"");
                    if("phone_number".equals(subtype)) label+=" · "+Objects.toString(b.get("phone_number"),"");
                    parts.add(new Part("button."+i,label,false,i,subtype));
                }
            } else if(text(component.get("text"))!=null) {
                parts.add(new Part(type,component.get("text").toString(),"NAMED".equals(t.parameterFormat),null,null));
            }
        }
        return parts;
    }

    private String preview(TemplateChoice t,Map<String,String> values) {
        var out=new StringJoiner("\n");
        var unused=new LinkedHashSet<>(values.keySet());
        for(Part part:parts(t)) {
            String rendered=part.matcher().replaceAll(m->{
                String key=part.key(m.group(1)),value=text(values.get(key));
                if(value==null) throw bad("Missing template parameters: "+key);
                if(value.length()>1024||value.matches("(?s).*[\\r\\n\\t].*"))
                    throw bad("Use a single line of up to 1024 characters for "+key+".");
                if(part.button!=null&&(value.contains(" ")||value.contains("://")))
                    throw bad("Enter only the URL suffix for the button.");
                unused.remove(key);
                return Matcher.quoteReplacement(value);
            });
            out.add(rendered);
        }
        if(!unused.isEmpty()) throw bad("Unknown template parameters. Refresh the template and check its fields.");
        return out.toString();
    }

    private Map<String,Object> payload(Work work,TemplateChoice template) {
        var payload=map("messaging_product","whatsapp","recipient_type","individual","to",work.context.participant,
            "biz_opaque_callback_data",work.correlation.toString());
        if("FREE_FORM".equals(work.kind)) {
            payload.put("type","text");
            payload.put("text",map("preview_url",false,"body",work.body));
            return payload;
        }
        payload.put("type","template");
        var value=map("name",template.name,"language",map("code",template.language));
        var components=new ArrayList<Map<String,Object>>();
        for(Part part:parts(template)) {
            var parameters=new ArrayList<Map<String,Object>>();
            if("quick_reply".equals(part.subtype)) {
                parameters.add(map("type","payload","payload",part.text));
            } else {
                Matcher matcher=part.matcher();
                var seen=new HashSet<String>();
                while(matcher.find()) {
                    String token=matcher.group(1),key=part.key(token);
                    if(!seen.add(key)) continue;
                    parameters.add(map("type","text","text",work.parameters.get(key),"parameter_name",part.named?token:null));
                }
            }
            if(!parameters.isEmpty()) components.add(part.button==null
                ?map("type",part.type,"parameters",parameters)
                :map("type","button","sub_type",part.subtype,"index",part.button.toString(),"parameters",parameters));
        }
        if(!components.isEmpty()) value.put("components",components);
        payload.put("template",value);
        return payload;
    }

    private Map<String,Object> send(UUID id){return db.query("select s.id,s.client_request_id,s.request_fingerprint,s.correlation_id,s.kind::text,s.rendered_preview,s.state::text,s.provider_message_id,s.provider_accepted_at,s.provider_status_at,s.failure_code,s.failure_reason,s.review_required,s.created_at,u.display_name,s.template_name,s.template_language from outbound_send s join workspace_membership m on m.id=s.rep_membership_id and m.workspace_id=s.workspace_id join app_user u on u.id=m.user_id where s.id=?",(r,n)->map("id",r.getObject(1),"clientRequestId",r.getString(2),"requestFingerprint",r.getString(3),"correlationId",r.getObject(4),"kind",r.getString(5),"preview",r.getString(6),"state",r.getString(7),"providerMessageId",r.getString(8),"providerAcceptedAt",r.getObject(9),"providerStatusAt",r.getObject(10),"failureCode",r.getString(11),"failureReason",r.getString(12),"reviewRequired",r.getBoolean(13),"createdAt",r.getObject(14),"sentBy",r.getString(15),"templateName",r.getString(16),"templateLanguage",r.getString(17)),id).stream().findFirst().orElseThrow(this::hidden);}
    private String fingerprint(UUID conversation,String kind,String body,String template,String language,Map<String,String> parameters){return sha256(conversation+"|"+kind+"|"+Objects.toString(body,"")+"|"+Objects.toString(template,"")+"|"+Objects.toString(language,"")+"|"+string(new TreeMap<>(parameters)));}
    private void activity(UUID wid,UUID lead,String type,UUID actor,String label,Map<String,Object> details,Instant occurred){if(lead==null)return;db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details,occurred_at) values(?,?,?::lead_activity_type,?,?,?::jsonb,?)",wid,lead,type,actor,label,string(details),offset(occurred));}
    private String firstReason(Map<String,Object> eligibility){Object reasons=eligibility.get("reasons");return reasons instanceof List<?> l&&!l.isEmpty()?Objects.toString(l.getFirst()):"This reply is not eligible";}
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
