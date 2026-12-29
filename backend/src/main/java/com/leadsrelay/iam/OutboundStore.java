package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The durable outbox, optimistic attempt guards and monotonic evidence shared by messaging channels. */
@Component
class OutboundStore {
    private static final Logger log=LoggerFactory.getLogger(OutboundStore.class);
    private final JdbcTemplate db;
    private final IamService iam;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Clock clock;

    OutboundStore(JdbcTemplate db, IamService iam, ObjectMapper json, TransactionTemplate tx, Clock clock) {
        this.db=db;
        this.iam=iam;
        this.json=json;
        this.tx=tx;
        this.clock=clock;
    }

    record Route(UUID conversation, UUID connection, UUID lead, UUID contact, String channel, String provider,
                 String asset, String participant, String linkedPageId) {
        Route(UUID conversation, UUID connection, UUID lead, UUID contact, String channel, String provider,
              String asset, String participant) {
            this(conversation,connection,lead,contact,channel,provider,asset,participant,null);
        }
        boolean instagram() { return "INSTAGRAM".equals(provider); }
    }
    record Content(String kind, String body, String preview, String templateName, String language, String category,
                   Map<String,String> parameters, String templateVersion) {}
    record Attachment(String type, String filename, String mime, byte[] bytes) {}

    // Call inside the same transaction as the channel's eligibility decision.
    Map<String,Object> enqueue(IamService.Access access, Route c, String requestId, String fingerprint,
                               Content content, Attachment media) {
        return enqueue(access,c,requestId,fingerprint,content,media,null);
    }

    Map<String,Object> enqueue(IamService.Access access, Route c, String requestId, String fingerprint,
                               Content content, Attachment media, String replyToMid) {
        UUID wid=access.workspaceId(),id=UUID.randomUUID(),correlation=UUID.randomUUID(),message=UUID.randomUUID();
        if (Boolean.TRUE.equals(db.queryForObject("""
            select exists(select from conversation c join workspace w on w.id=c.workspace_id
                where c.workspace_id=? and c.id=? and not (c.channel::text=any(w.enabled_channels)))
            """,Boolean.class,wid,c.conversation))) throw MessengerReplyPolicy.bad("This channel is disabled in workspace settings.");
        String kind=content.kind,templateName=content.templateName,language=content.language;
        int inserted=db.update("""
            insert into outbound_send(id,workspace_id,conversation_id,connection_id,lead_id,contact_id,rep_membership_id,
              client_request_id,request_fingerprint,correlation_id,kind,body,template_name,template_language,template_category,
              template_parameters,rendered_preview,recipient_phone,template_fingerprint,recipient_external_id,sending_asset_id,linked_page_id)
            values(?,?,?,?,?,?,?,?,?,?,?::outbound_message_kind,?,?,?,?,?::jsonb,?,?,?,?,?,?)
            on conflict(workspace_id,client_request_id) do nothing
            """,id,wid,c.conversation,c.connection,c.lead,c.contact,access.membershipId(),requestId,fingerprint,correlation,
                kind,content.body,templateName,language,content.category,string(content.parameters),content.preview,
                "WHATSAPP".equals(c.channel)?c.participant:null,content.templateVersion,c.participant,c.asset,c.linkedPageId);
        if(inserted==0) return existingSend(wid,requestId,access.membershipId(),fingerprint).orElseThrow(this::hidden);
        Instant now=clock.instant();
        String type=media!=null?media.type:"TEMPLATE".equals(kind)?"TEMPLATE":"TEXT";
        db.update("""
            insert into conversation_message(id,workspace_id,conversation_id,connection_id,provider,provider_message_id,direction,
              content_type,body,provider_occurred_at,received_at,rep_membership_id,delivery_state,lead_id,provider_content,
              outbound_send_id,sender_external_id,recipient_external_id,media_state,media_filename,media_mime_type,
              reply_to_provider_message_id)
            values(?,?,?,?,?,?,'OUTBOUND',?,?,?,?,?,'QUEUED',?,?::jsonb,?,?,?,?,?,?,?)
            """,message,wid,c.conversation,c.connection,c.provider,"pending:"+id,type,content.preview,offset(now),offset(now),
                access.membershipId(),c.lead,string(map("kind",kind,"templateName",templateName,"language",language)),id,
                c.asset,c.participant,media==null?"NONE":"AVAILABLE",media==null?null:media.filename,media==null?null:media.mime,replyToMid);
        if(media!=null) {
            db.update("""
                insert into private_attachment(workspace_id,conversation_id,message_id,connection_id,media_id,
                    original_filename,content_type,size_bytes,content,state,available_at)
                values(?,?,?,?,?,?,?,?,?,'AVAILABLE',current_timestamp)
                """,wid,c.conversation,message,c.connection,"upload:"+id,media.filename,media.mime,media.bytes.length,media.bytes);
        }
        db.update("update conversation set updated_at=current_timestamp where workspace_id=? and id=?",wid,c.conversation);
        var details=map("outboundSendId",id,"conversationId",c.conversation,"kind",kind,"correlationId",correlation,
            "channel",c.channel,"templateName",templateName,"language",language);
        activity(wid,c.lead,"OUTBOUND_MESSAGE_QUEUED",access.user().id(),access.user().name(),details,now);
        iam.audit(wid,access.user().id(),"OUTBOUND_MESSAGE_QUEUED","outbound_send",id,details,null);
        return send(id);
    }

    Optional<Map<String,Object>> existingSend(UUID wid,String requestId,UUID actor,String fingerprint) {
        return db.query("select id,rep_membership_id,request_fingerprint from outbound_send where workspace_id=? and client_request_id=?",
            (r,n)->{
                if(!actor.equals(r.getObject(2))||!fingerprint.equals(r.getString(3)))
                    throw new ApiException(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","That request ID was already used for a different message.");
                return send(r.getObject(1,UUID.class));
            },wid,requestId).stream().findFirst();
    }

    void accepted(UUID id,String providerId) {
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
            db.update("update conversation_message set provider_message_id=?,delivery_state=case when delivery_state in('QUEUED','DISPATCHING','UNCERTAIN') then 'ACCEPTED' else delivery_state end where outbound_send_id=?",providerId,id);
            reconcile(id,rows.getFirst()[0],providerId,rows.getFirst()[1]);
        });
        log.info("outbound.accepted send={}",id);
    }

    void failure(UUID id,int expectedAttempt,boolean dispatched,String state,String code,String reason) {
        failure(id,expectedAttempt,dispatched,state,code,reason,0);
    }

    void failure(UUID id,int expectedAttempt,boolean dispatched,String state,String code,String reason,long retryAfterSeconds) {
        tx.executeWithoutResult(s->{
            String expected=dispatched?"state='DISPATCHING'":"state in ('QUEUED','RETRY_SCHEDULED')";
            int attempt=dispatched?expectedAttempt:expectedAttempt+1;
            boolean retry="RETRY_SCHEDULED".equals(state);
            int changed=db.update("""
                update outbound_send set state=?::outbound_send_state,attempt_count=?,
                  next_attempt_at=current_timestamp+(? * interval '1 second'),dispatch_started_at=null,
                  failure_code=?,failure_reason=?,review_required=?,updated_at=current_timestamp,version=version+1
                where id=? and attempt_count=? and
                """+expected,state,attempt,retry?Math.max(1L<<Math.min(attempt,8),retryAfterSeconds):0,code,safe(reason),"UNCERTAIN".equals(state),id,expectedAttempt);
            if(changed==0) return;
            db.update("update conversation_message set delivery_state=? where outbound_send_id=?",retry?"QUEUED":state,id);
            if(!retry) statusActivity(id,state,code,clock.instant());
            log.warn("outbound.outcome send={} state={} code={}",id,state,code);
        });
    }

    private void statusActivity(UUID send,String state,String code,Instant occurred) {
        var row=db.queryForMap("""
            select s.workspace_id,s.lead_id,s.conversation_id,s.contact_id,s.connection_id,s.template_name,
              c.channel,s.template_language,m.user_id,u.display_name,coalesce(s.recipient_phone,c.external_participant_id) as participant
            from outbound_send s join workspace_membership m on m.workspace_id=s.workspace_id and m.id=s.rep_membership_id
            join app_user u on u.id=m.user_id join conversation c on c.workspace_id=s.workspace_id and c.id=s.conversation_id
            where s.id=?
            """,send);
        UUID wid=(UUID)row.get("workspace_id"),lead=(UUID)row.get("lead_id");
        var details=map("outboundSendId",send,"state",state,"failureCode",code,"channel",row.get("channel"),
            "conversationId",row.get("conversation_id"),"templateName",row.get("template_name"),"language",row.get("template_language"));
        activity(wid,lead,"OUTBOUND_MESSAGE_STATUS",(UUID)row.get("user_id"),(String)row.get("display_name"),details,occurred);
        if("WHATSAPP".equals(row.get("channel"))&&"FAILED".equals(state)&&"131050".equals(code)) {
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

    private void reconcile(UUID send,UUID connection,String providerId,UUID correlation) {
        var updates=db.query("""
            select u.id,u.status,u.provider_occurred_at,u.failure_code,u.failure_reason,u.provider_message_id
            from outbound_status_update u join outbound_send s on s.id=? and s.workspace_id=u.workspace_id
            where u.connection_id=? and u.outbound_send_id is null
            and (u.provider_message_id=? or u.correlation_id=?)
            and (u.recipient_external_id is null or u.recipient_external_id=s.recipient_external_id)
            order by u.provider_occurred_at,u.id
            """,(r,n)->new Object[]{r.getObject(1,UUID.class),r.getString(2),r.getObject(3,OffsetDateTime.class).toInstant(),
                    r.getString(4),r.getString(5),r.getString(6)},send,connection,providerId,correlation);
        for(Object[] u:updates) {
            db.update("update outbound_status_update set outbound_send_id=?,matched_at=current_timestamp where id=?",send,u[0]);
            applyStatus(send,(String)u[5],(String)u[1],(Instant)u[2],(String)u[3],(String)u[4]);
        }
    }

    void applyStatus(UUID send,String providerId,String incoming,Instant occurred,String code,String reason) {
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

    private Map<String,Object> send(UUID id){return db.query("select s.id,s.client_request_id,s.request_fingerprint,s.correlation_id,s.kind::text,s.rendered_preview,s.state::text,s.provider_message_id,s.provider_accepted_at,s.provider_status_at,s.failure_code,s.failure_reason,s.review_required,s.created_at,u.display_name,s.template_name,s.template_language from outbound_send s join workspace_membership m on m.id=s.rep_membership_id and m.workspace_id=s.workspace_id join app_user u on u.id=m.user_id where s.id=?",(r,n)->map("id",r.getObject(1),"clientRequestId",r.getString(2),"requestFingerprint",r.getString(3),"correlationId",r.getObject(4),"kind",r.getString(5),"preview",r.getString(6),"state",r.getString(7),"providerMessageId",r.getString(8),"providerAcceptedAt",r.getObject(9),"providerStatusAt",r.getObject(10),"failureCode",r.getString(11),"failureReason",r.getString(12),"reviewRequired",r.getBoolean(13),"createdAt",r.getObject(14),"sentBy",r.getString(15),"templateName",r.getString(16),"templateLanguage",r.getString(17)),id).stream().findFirst().orElseThrow(this::hidden);}
    private void activity(UUID wid,UUID lead,String type,UUID actor,String label,Map<String,Object> details,Instant occurred){if(lead==null)return;db.update("insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details,occurred_at) values(?,?,?::lead_activity_type,?,?,?::jsonb,?)",wid,lead,type,actor,label,string(details),offset(occurred));}
    private OffsetDateTime offset(Instant value){return OffsetDateTime.ofInstant(value,ZoneOffset.UTC);}
    private String safe(String value){if(value==null)return null;String clean=value.replaceAll("(?i)(access[_ -]?token|app[_ -]?secret)[^,; ]*","[redacted]");return clean.length()>1000?clean.substring(0,1000):clean;}
    private String string(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> map(Object... values){var out=new LinkedHashMap<String,Object>();for(int i=0;i<values.length;i+=2)if(values[i+1]!=null)out.put((String)values[i],values[i+1]);return out;}
    private ApiException hidden(){return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found");}
}
