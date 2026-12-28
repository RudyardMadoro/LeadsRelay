package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Messenger Platform receipts are scoped to the connection and scoped customer.
 * HTTP acceptance, echoes, and read/delivery receipts can arrive in any order.
 */
@Service
class MessengerDelivery {
    private final JdbcTemplate db;
    private final OutboundStore store;
    private final String appId;

    MessengerDelivery(JdbcTemplate db, OutboundStore store, @Value("${app.meta-app-id:}") String appId) {
        this.db=db;
        this.store=store;
        this.appId=appId;
    }

    private record ThreadKey(UUID workspace,UUID connection,String psid) {}
    private record Target(UUID message,UUID send,String mid,OffsetDateTime at) {}
    private record Marks(OffsetDateTime delivered,OffsetDateTime read) {}

    @Transactional
    void accept(UUID wid,UUID connection,String psid,UUID send,String mid) {
        // Webhook processing takes this lock before looking up a thread, too.
        ConversationInitiationService.lockIdentity(db,connection,psid);
        var key=new ThreadKey(wid,connection,psid);
        var known=db.query("""
            select provider_message_id from outbound_send
            where workspace_id=? and id=? and connection_id=? and recipient_external_id=? for update
            """,(r,n)->r.getString(1),wid,send,connection,psid);
        if(known.isEmpty() || known.getFirst()!=null && !mid.equals(known.getFirst()))
            throw new IllegalStateException("Conflicting Messenger acceptance.");

        // An echo without app metadata can precede our HTTP response. Only collapse it
        // when the response confirms exactly the same MID on this Page and thread.
        var found=target(key,mid);
        if(found!=null && found.send==null) {
            db.update("delete from private_attachment where workspace_id=? and message_id=?",wid,found.message);
            db.update("delete from conversation_message where workspace_id=? and id=? and external_reply",wid,found.message);
            db.update("update conversation_message set provider_occurred_at=? where workspace_id=? and outbound_send_id=?",
                found.at,wid,send);
            evidence(key,new Target(found.message,send,mid,found.at),mid,"SENT",found.at);
        }
        store.accepted(send,mid);
        db.update("update integration_connection set last_outbound_at=clock_timestamp() where workspace_id=? and id=?",wid,connection);
        applyMarks(key,target(key,mid));
    }

    // Called inside the webhook transaction with the identity lock already held.
    // Instagram exposes a MID, but does not promise Messenger's opaque echo metadata or receipt watermarks.
    boolean instagramEcho(UUID wid,UUID connection,String participant,String mid,Instant occurred) {
        if(!valid(mid)) return false;
        var key=new ThreadKey(wid,connection,participant);
        var known=target(key,mid);
        if(known==null) return false;
        if(known.send!=null) confirmEcho(key,known.send,mid,occurred);
        return true;
    }

    void instagramRead(UUID wid,UUID connection,String participant,String mid,Instant occurred) {
        if(!valid(mid)) return;
        var key=new ThreadKey(wid,connection,participant);
        evidence(key,target(key,mid),mid,"READ",occurred.atOffset(ZoneOffset.UTC));
    }

    boolean echo(UUID wid,UUID connection,String psid,JsonNode message,Instant occurred) {
        String mid=message.path("mid").asText("");
        if(!valid(mid)) return false;
        var key=new ThreadKey(wid,connection,psid);
        var existing=target(key,mid);
        if(existing!=null && existing.send==null) return true;
        UUID send;
        if(existing!=null) send=existing.send;
        else {
            if(message.hasNonNull("app_id") && !appId.equals(message.path("app_id").asText())) return false;
            UUID correlation;
            try { correlation=UUID.fromString(message.path("metadata").asText("")); }
            catch(IllegalArgumentException ignored) { return false; }
            var ids=db.query("""
                select id from outbound_send where workspace_id=? and connection_id=? and recipient_external_id=?
                and correlation_id=? and state in ('DISPATCHING','UNCERTAIN') and provider_message_id is null for update
                """,(r,n)->r.getObject(1,UUID.class),wid,connection,psid,correlation);
            if(ids.isEmpty()) return false;
            send=ids.getFirst();
        }
        confirmEcho(key,send,mid,occurred);
        return true;
    }

    private void confirmEcho(ThreadKey key,UUID send,String mid,Instant occurred) {
        db.update("update conversation_message set provider_occurred_at=? where workspace_id=? and outbound_send_id=?",
            occurred.atOffset(ZoneOffset.UTC),key.workspace,send);
        accept(key.workspace,key.connection,key.psid,send,mid);
        evidence(key,target(key,mid),mid,"SENT",occurred.atOffset(ZoneOffset.UTC));
    }

    void receipt(UUID wid,UUID connection,String psid,JsonNode event,Instant occurred) {
        var key=new ThreadKey(wid,connection,psid);
        boolean read=event.has("read");
        String state=read?"READ":"DELIVERED";
        var data=event.path(read?"read":"delivery");
        for(JsonNode value:data.path("mids")) {
            String mid=value.asText("");
            if(valid(mid)) evidence(key,target(key,mid),mid,state,occurred.atOffset(ZoneOffset.UTC));
        }
        long watermark=data.path("watermark").asLong(0);
        if(watermark<=0 || watermark>occurred.toEpochMilli()) return;
        OffsetDateTime at=Instant.ofEpochMilli(watermark).atOffset(ZoneOffset.UTC);
        db.update("""
            insert into messenger_receipt_watermark(workspace_id,connection_id,recipient_external_id,delivered_through,read_through)
            values(?,?,?,?,?)
            on conflict(connection_id,recipient_external_id) do update set
                delivered_through=greatest(messenger_receipt_watermark.delivered_through,excluded.delivered_through),
                read_through=greatest(messenger_receipt_watermark.read_through,excluded.read_through)
            """,wid,connection,psid,read?null:at,read?at:null);

        // Never infer acceptance of an uncertain or queued request from a watermark.
        var eligible=db.query("""
            select id,outbound_send_id,provider_message_id,provider_occurred_at from conversation_message
            where workspace_id=? and connection_id=? and recipient_external_id=? and provider='FACEBOOK_MESSENGER'
              and direction='OUTBOUND' and provider_occurred_at<=?
              and (delivery_state in ('ACCEPTED','SENT') or (? and delivery_state='DELIVERED'))
            order by id
            """,this::map,wid,connection,psid,at,read);
        for(var target:eligible) evidence(key,target,target.mid,state,at);
    }

    void external(UUID wid,UUID connection,String psid,String mid) {
        var key=new ThreadKey(wid,connection,psid);
        var external=target(key,mid);
        if(external==null) return;
        var updates=db.query("""
            select status from outbound_status_update where workspace_id=? and connection_id=?
            and recipient_external_id=? and provider_message_id=? and status in ('READ','DELIVERED')
            """,(r,n)->r.getString(1),wid,connection,psid,mid);
        for(String state:updates) applyExternal(external,state);
        applyMarks(key,external);
    }

    private void applyMarks(ThreadKey key, Target target) {
        if(target==null) return;
        var marks=db.query("""
            select delivered_through,read_through from messenger_receipt_watermark
            where workspace_id=? and connection_id=? and recipient_external_id=?
            """,(r,n)->new Marks(r.getObject(1,OffsetDateTime.class),r.getObject(2,OffsetDateTime.class)),
            key.workspace,key.connection,key.psid);
        if(marks.isEmpty()) return;
        var m=marks.getFirst();
        if(m.read!=null&&!target.at.isAfter(m.read)) evidence(key,target,target.mid,"READ",m.read);
        else if(m.delivered!=null&&!target.at.isAfter(m.delivered)) evidence(key,target,target.mid,"DELIVERED",m.delivered);
    }

    private void evidence(ThreadKey key,Target target,String mid,String state,OffsetDateTime at) {
        db.update("""
            insert into outbound_status_update(workspace_id,connection_id,recipient_external_id,provider_message_id,
                outbound_send_id,status,provider_occurred_at,matched_at)
            values(?,?,?,?,?,?,?,case when ? then current_timestamp end)
            on conflict(connection_id,provider_message_id,status,provider_occurred_at) do nothing
            """,key.workspace,key.connection,key.psid,mid,target==null?null:target.send,state,at,target!=null);
        if(target==null) return;
        if(target.send!=null) store.applyStatus(target.send,mid,state,at.toInstant(),null,null);
        else applyExternal(target,state);
    }

    private void applyExternal(Target target,String state) {
        db.update("""
            update conversation_message set delivery_state=? where id=? and external_reply
            and (delivery_state='SENT' or (delivery_state='DELIVERED' and ?='READ'))
            """,state,target.message,state);
    }

    private Target target(ThreadKey key,String mid) {
        return db.query("""
            select id,outbound_send_id,provider_message_id,provider_occurred_at from conversation_message
            where workspace_id=? and connection_id=? and recipient_external_id=? and provider_message_id=?
              and provider in ('FACEBOOK_MESSENGER','INSTAGRAM') and direction='OUTBOUND' and (external_reply or outbound_send_id is not null)
              and delivery_state in ('ACCEPTED','SENT','DELIVERED','READ')
            """,this::map,key.workspace,key.connection,key.psid,mid).stream().findFirst().orElse(null);
    }

    private Target map(java.sql.ResultSet r,int row) throws java.sql.SQLException {
        return new Target(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getObject(4,OffsetDateTime.class));
    }

    private boolean valid(String mid) {
        return !mid.isBlank() && mid.length()<=255 && mid.chars().noneMatch(Character::isISOControl);
    }
}
