package com.leadsrelay.iam;

import static com.leadsrelay.iam.MessengerReplyPolicy.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
class MessengerOutboundService {
    private final IamService iam;
    private final JdbcTemplate db;
    private final MessengerReplyPolicy policy;
    private final MessengerPageService pages;
    private final MessengerSendClient client;
    private final MessengerDelivery delivery;
    private final MessagingConsentService consent;
    private final OutboundStore store;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int maxAttempts;

    MessengerOutboundService(IamService iam,JdbcTemplate db,MessengerReplyPolicy policy,MessengerPageService pages,
                             MessengerSendClient client,MessengerDelivery delivery,MessagingConsentService consent,
                             OutboundStore store,TransactionTemplate tx,Clock clock,
                             @Value("${app.outbound-max-attempts:5}") int maxAttempts) {
        this.iam=iam;
        this.db=db;
        this.policy=policy;
        this.pages=pages;
        this.client=client;
        this.delivery=delivery;
        this.consent=consent;
        this.store=store;
        this.tx=tx;
        this.clock=clock;
        this.maxAttempts=maxAttempts;
    }

    Map<String,Object> eligibility(String token,UUID wid,UUID conversation) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        return policy.evaluate(actor,policy.context(actor,conversation)).view;
    }

    @Transactional
    Map<String,Object> queue(String token,UUID wid,UUID conversation,WhatsAppOutboundService.Reply reply) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        var c=policy.context(actor,conversation);
        if(!"FREE_FORM".equalsIgnoreCase(reply.kind())||reply.templateName()!=null||reply.templateVersion()!=null
                ||reply.language()!=null||reply.parameters()!=null&&!reply.parameters().isEmpty())
            throw bad("Messenger replies support text or an attachment only.");
        String body=reply.text()==null?"":reply.text().strip();
        if(body.isBlank()||body.codePointCount(0,body.length())>2000||body.indexOf('\0')>=0)
            throw bad("Enter a Messenger reply of up to 2000 characters.");
        return enqueue(actor,c,reply.requestId(),body,null);
    }

    @Transactional
    Map<String,Object> queueAttachment(String token,UUID wid,UUID conversation,String requestId,MultipartFile file) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        var c=policy.context(actor,conversation);
        if(file==null||file.isEmpty()||file.getSize()>25L*1024*1024) throw bad("Choose an attachment of up to 25 MB.");
        try {
            var media=policy.validate(file.getOriginalFilename(),file.getContentType(),file.getBytes());
            return enqueue(actor,c,requestId,media.filename(),media);
        } catch(IOException ignored) { throw bad("Unable to read this attachment. Select the file again."); }
    }

    private Map<String,Object> enqueue(IamService.Access actor,Context c,String key,String body,OutboundStore.Attachment file) {
        if(key==null||key.isBlank()||key.length()>120||key.chars().anyMatch(Character::isISOControl))
            throw bad("A client request ID of at most 120 characters is required.");
        String requestId=key.trim();
        String payload=file==null?"TEXT:"+body:file.mime()+":"+FacebookWebhookService.digest(file.bytes())+":"+body;
        String fingerprint=MessengerWebhookService.hash(CHANNEL+":"+c.route().conversation()+":"+payload);
        var existing=store.existingSend(actor.workspaceId(),requestId,actor.membershipId(),fingerprint);
        if(existing.isPresent()) return existing.get();
        policy.evaluate(actor,c).require(file!=null);
        var content=new OutboundStore.Content("FREE_FORM",body,body,null,null,null,Map.of(),null);
        return store.enqueue(actor,c.route(),requestId,fingerprint,content,file);
    }

    @Transactional
    Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,
                                        String reason,String source,Instant evidenceAt) {
        var actor=iam.require(token,wid,"VIEW_SALES_DATA");
        var c=policy.context(actor,conversation);
        if(!"MESSENGER_ALL".equals(scope)||!c.verified()) throw bad("Choose a verified Messenger identity and Page.");
        var route=c.route();
        ConversationInitiationService.lockIdentity(db,route.connection(),route.participant());
        return consent.record(actor,route.contact(),route.lead(),route.connection(),conversation,route.participant(),
            preference,scope,source==null?"STAFF_RECORDED":source,evidenceAt==null?clock.instant():evidenceAt,reason);
    }

    void inboundPreference(UUID wid,UUID connection,UUID conversation,UUID contact,UUID message,String body,Instant occurred) {
        if(body==null||!Set.of("stop","unsubscribe","cancel","end","quit")
                .contains(body.toLowerCase(Locale.ROOT).replaceAll("[^a-z]",""))) return;
        OffsetDateTime at=occurred.atOffset(ZoneOffset.UTC);
        int inserted=db.update("""
            insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,
                message_id,preference,scope,source,evidence_at,withdrawn_at,reason)
            values(?,?,?,?,?,'OPT_OUT','MESSENGER_ALL','INBOUND_KEYWORD',?,?,'Customer withdrew Messenger permission')
            on conflict(message_id,preference,scope) where message_id is not null do nothing
            """,wid,contact,connection,conversation,message,at,at);
        if(inserted==1) db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details,occurred_at)
            select workspace_id,lead_id,'MESSAGING_PREFERENCE_CHANGED','Customer',
                jsonb_build_object('channel','FACEBOOK_MESSENGER','scope','MESSENGER_ALL','source','INBOUND_KEYWORD',
                                   'preference','OPT_OUT','conversationId',id),?
            from conversation where workspace_id=? and id=? and lead_id is not null
            """,at,wid,conversation);
    }

    private record Work(UUID wid,UUID membership,UUID correlation,OutboundStore.Route route,String body,String type) {}

    private Work claim(UUID id,int attempt) {
        var rows=db.query("""
            select s.workspace_id,s.rep_membership_id,s.correlation_id,s.conversation_id,s.connection_id,s.lead_id,
                s.contact_id,s.sending_asset_id,s.recipient_external_id,s.body,m.content_type
            from outbound_send s join conversation_message m on s.workspace_id=m.workspace_id and m.outbound_send_id=s.id
            where s.id=? and s.attempt_count=? and s.state in('QUEUED','RETRY_SCHEDULED')
            and s.kind='FREE_FORM' and m.provider='FACEBOOK_MESSENGER' and s.next_attempt_at<=current_timestamp
            for update of s skip locked
            """,(r,n)->new Work(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                new OutboundStore.Route(r.getObject(4,UUID.class),r.getObject(5,UUID.class),r.getObject(6,UUID.class),
                    r.getObject(7,UUID.class),CHANNEL,CHANNEL,r.getString(8),r.getString(9)),r.getString(10),r.getString(11)),
            id,attempt);
        if(rows.isEmpty()) return null;
        db.update("""
            update outbound_send set state='DISPATCHING',attempt_count=attempt_count+1,dispatch_started_at=current_timestamp,
                updated_at=current_timestamp,version=version+1 where id=?
            """,id);
        db.update("update conversation_message set delivery_state='DISPATCHING' where outbound_send_id=?",id);
        return rows.getFirst();
    }

    private String recheck(Work work) {
        var actor=iam.requireMembership(work.wid,work.membership,"VIEW_SALES_DATA");
        var current=policy.context(actor,work.route.conversation());
        if(!work.route.equals(current.route())) throw blocked("The conversation or recipient changed. Review the lead before replying.");
        return policy.evaluate(actor,current).require(!"TEXT".equals(work.type));
    }

    private OutboundStore.Attachment attachment(UUID id,Work work) {
        var data=db.query("""
            select a.original_filename,a.content_type,a.content from private_attachment a
            join conversation_message m on m.workspace_id=a.workspace_id and m.id=a.message_id
                and m.connection_id=a.connection_id and m.conversation_id=a.conversation_id
            where m.outbound_send_id=? and a.workspace_id=? and a.connection_id=? and a.conversation_id=?
                and a.state='AVAILABLE' and a.media_id=?
            """,(r,n)->policy.validate(r.getString(1),r.getString(2),r.getBytes(3)),
            id,work.wid,work.route.connection(),work.route.conversation(),"upload:"+id);
        if(data.size()!=1||!work.type.equals(data.getFirst().type())) throw blocked("The attachment is unavailable.");
        return data.getFirst();
    }

    boolean processOne(UUID id) {
        Integer prior=db.queryForObject("select attempt_count from outbound_send where id=?",Integer.class,id);
        Work work=tx.execute(s->claim(id,prior));
        if(work==null) return false;
        int attempt=prior+1;
        String token=null;
        boolean sending=false;
        try {
            String asset=work.route.asset(),attachmentId=null;
            if(!"TEXT".equals(work.type)) {
                var file=attachment(id,work);
                token=recheck(work);
                attachmentId=client.upload(asset,token,file);
            }
            // Upload can take seconds. Re-resolve membership, Page credential, customer, restrictions and window.
            token=recheck(work);
            int current=db.update("""
                update conversation_message set provider_occurred_at=?
                where outbound_send_id=? and delivery_state='DISPATCHING'
                """,clock.instant().atOffset(ZoneOffset.UTC),id);
            if(current!=1) return false;
            sending=true;
            var result=client.send(asset,token,work.route.participant(),work.correlation,work.body,work.type,attachmentId);
            delivery.accept(work.wid,work.route.connection(),work.route.participant(),id,result.providerMessageId());
            return true;
        } catch(ApiException e) {
            store.failure(id,attempt,true,"BLOCKED","ELIGIBILITY_CHANGED",
                "SEND_NOT_ELIGIBLE".equals(e.code())?e.getMessage():"The sender or attachment is no longer eligible.");
        } catch(MessengerSendClient.Failure e) {
            String state=switch(e.outcome) {
                case CONFIRMED_RETRYABLE -> attempt<maxAttempts?"RETRY_SCHEDULED":"FAILED";
                case UNCERTAIN -> "UNCERTAIN";
                case CONFIRMED_FAILURE -> "FAILED";
            };
            store.failure(id,attempt,true,state,e.providerCode,e.getMessage(),e.retryAfter);
            if(e.category!=null) markPageFailure(work,token,e.category);
        } catch(RuntimeException e) {
            if(sending) store.failure(id,attempt,true,"UNCERTAIN","UNCONFIRMED",
                "Messenger did not confirm this send. Check the Page conversation before sending again.");
            else store.failure(id,attempt,true,"FAILED","PREPARATION","Validate the Facebook Page and check the reply content.");
        }
        return false;
    }

    private void markPageFailure(Work work,String token,String category) {
        tx.executeWithoutResult(status->{
            db.queryForObject("select id from integration_connection where workspace_id=? and id=? for update",
                UUID.class,work.wid,work.route.connection());
            try {
                // An older in-flight error cannot invalidate a replacement Page credential.
                if(Objects.equals(token,pages.credential(work.wid,work.route.connection())))
                    pages.recordFailure(work.wid,work.route.connection(),category);
            } catch(FacebookPageGraph.Failure|IllegalStateException ignored) { /* Already unavailable. */ }
        });
    }

    void handleReceipt(UUID wid,UUID connection,String psid,JsonNode event,Instant occurred) {
        delivery.receipt(wid,connection,psid,event,occurred);
    }

    boolean reconcileEcho(UUID wid,UUID connection,String psid,JsonNode event,Instant occurred) {
        return delivery.echo(wid,connection,psid,event.path("message"),occurred);
    }

    void externalEcho(UUID wid,UUID connection,String psid,String mid) {
        delivery.external(wid,connection,psid,mid);
    }
}
