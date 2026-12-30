package com.leadsrelay.iam;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Route through the persisted server-side connection. A client cannot choose an asset or change providers. */
@Service
class OutboundService {
    private final JdbcTemplate db;
    private final OutboundStore store;
    private final WhatsAppOutboundService whatsapp;
    private final MessengerOutboundService messenger;
    private final boolean dispatchEnabled;

    OutboundService(JdbcTemplate db,OutboundStore store,WhatsAppOutboundService whatsapp,
                    MessengerOutboundService messenger,@Value("${app.outbound-dispatch-enabled:false}") boolean dispatchEnabled) {
        this.db=db;
        this.store=store;
        this.whatsapp=whatsapp;
        this.messenger=messenger;
        this.dispatchEnabled=dispatchEnabled;
    }

    private boolean isMessenger(UUID wid,UUID conversation) {
        return Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from conversation c join integration_connection i
                on i.workspace_id=c.workspace_id and i.id=c.connection_id
                where c.workspace_id=? and c.id=? and i.provider in ('FACEBOOK_MESSENGER','INSTAGRAM'))
            """,Boolean.class,wid,conversation));
    }

    Map<String,Object> eligibility(String token,UUID wid,UUID conversation,boolean refresh) {
        return isMessenger(wid,conversation) ? messenger.eligibility(token,wid,conversation)
            : whatsapp.eligibility(token,wid,conversation,refresh);
    }

    Map<String,Object> queue(String token,UUID wid,UUID conversation,WhatsAppOutboundService.Reply input) {
        if(isMessenger(wid,conversation)) return messenger.queue(token,wid,conversation,input);
        if(input.replyToMessageId()!=null)
            throw MessengerReplyPolicy.bad("Reply references are unavailable for this channel.");
        return whatsapp.queue(token,wid,conversation,input);
    }

    Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason) {
        return recordPreference(token,wid,conversation,preference,scope,reason,null,null);
    }

    Map<String,Object> recordPreference(String token,UUID wid,UUID conversation,String preference,String scope,String reason,
                                        String source,Instant evidenceAt) {
        return isMessenger(wid,conversation)
            ? messenger.recordPreference(token,wid,conversation,preference,scope,reason,source,evidenceAt)
            : whatsapp.recordPreference(token,wid,conversation,preference,scope,reason,source,evidenceAt);
    }

    int processDue() {
        if(!dispatchEnabled) return 0;
        var abandoned=db.query("select id,attempt_count from outbound_send where state='DISPATCHING' and dispatch_started_at<current_timestamp-interval '5 minutes'",
            (r,n)->Map.entry(r.getObject(1,UUID.class),r.getInt(2)));
        for(var item:abandoned) store.failure(item.getKey(),item.getValue(),true,"UNCERTAIN","ABANDONED_DISPATCH",
            "The send was interrupted. Check for a status update before sending again.");
        var ids=db.query("""
            select s.id from outbound_send s join workspace w on w.id=s.workspace_id and w.lifecycle='ACTIVE' and (w.lifecycle_at is null or s.created_at>=w.lifecycle_at)
            join conversation c on c.workspace_id=s.workspace_id and c.id=s.conversation_id
            where s.state in('QUEUED','RETRY_SCHEDULED') and s.next_attempt_at<=current_timestamp
            and c.channel::text=any(w.enabled_channels) order by s.created_at,s.id limit 20
            """,
            (r,n)->r.getObject(1,UUID.class));
        int accepted=0;
        for(UUID id:ids) if(processOne(id)) accepted++;
        return accepted;
    }

    boolean processOne(UUID id) {
        if(!dispatchEnabled) return false;
        var provider=db.query("""
            select i.provider from outbound_send s join workspace w on w.id=s.workspace_id and w.lifecycle='ACTIVE' and (w.lifecycle_at is null or s.created_at>=w.lifecycle_at) join integration_connection i
            on i.workspace_id=s.workspace_id and i.id=s.connection_id where s.id=?
            and (case when i.provider='WHATSAPP_CLOUD' then 'WHATSAPP' else i.provider end)=any(w.enabled_channels)
            """,(r,n)->r.getString(1),id).stream().findFirst().orElse("");
        return switch(provider) {
            case "FACEBOOK_MESSENGER","INSTAGRAM" -> messenger.processOne(id);
            case "WHATSAPP_CLOUD" -> whatsapp.processOne(id);
            default -> false;
        };
    }
}
