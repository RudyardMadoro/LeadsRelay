package com.leadsrelay.iam;

import static com.leadsrelay.iam.MessengerReplyPolicy.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Instagram-specific evidence and targeting for the Page-based Messenger Platform outbox. */
@Service
class InstagramOutboundService {
    static final String CHANNEL="INSTAGRAM";
    static final String SCOPE="INSTAGRAM_ALL";
    static final Map<String,String> TYPES=Map.of(
        "image/jpeg","IMAGE", "image/png","IMAGE", "image/gif","IMAGE", "video/mp4","VIDEO",
        "audio/mp4","AUDIO", "audio/x-m4a","AUDIO", "audio/wav","AUDIO", "application/pdf","FILE");

    private final JdbcTemplate db;
    private final MessengerDelivery delivery;
    private final InstagramUpdates updates;
    private final MessagingConsentService consent;

    InstagramOutboundService(JdbcTemplate db,MessengerDelivery delivery,InstagramUpdates updates,MessagingConsentService consent) {
        this.db=db;
        this.delivery=delivery;
        this.updates=updates;
        this.consent=consent;
    }

    static void validateText(String body) {
        if(body==null||body.isBlank()||body.indexOf('\0')>=0||body.codePointCount(0,body.length())>=1000
                ||!StandardCharsets.UTF_8.newEncoder().canEncode(body)||body.getBytes(StandardCharsets.UTF_8).length>1000)
            throw bad("Enter an Instagram reply under 1,000 characters and at most 1,000 UTF-8 bytes.");
    }

    // A client can identify a visible local message only. Resolve the MID on the same authorised thread.
    String replyTarget(UUID wid,OutboundStore.Route route,UUID id,String mid) {
        if(id==null&&mid==null) return null;
        if(!route.instagram()) throw bad("Reply references are unavailable for this channel.");
        return db.query("""
            select provider_message_id from conversation_message
            where workspace_id=? and connection_id=? and conversation_id=? and provider='INSTAGRAM'
              and (id=? or provider_message_id=?) and content_state<>'DELETED'
              and provider_message_id not like 'pending:%' and content_type not in ('POSTBACK','REFERRAL')
              and (direction='INBOUND' or delivery_state in ('ACCEPTED','SENT','READ'))
            """,(r,n)->r.getString(1),wid,route.connection(),route.conversation(),id,mid)
            .stream().findFirst().orElseThrow(()->blocked("The original message is unavailable. Remove the reply reference."));
    }

    void inboundPreference(UUID wid,UUID connection,UUID conversation,UUID contact,UUID message,String body,Instant occurred) {
        consent.inboundWithdrawal(wid,connection,conversation,contact,message,body,occurred,CHANNEL,SCOPE);
    }

    @Transactional
    void accept(UUID wid,UUID connection,String participant,UUID send,String mid) {
        delivery.accept(wid,connection,participant,send,mid);
        updates.apply(wid,connection,participant,mid);
    }

    void handleReceipt(UUID wid,UUID connection,String participant,JsonNode event,Instant occurred) {
        delivery.instagramRead(wid,connection,participant,event.path("read").path("mid").asText(""),occurred);
    }

    boolean reconcileEcho(UUID wid,UUID connection,String participant,JsonNode event,Instant occurred) {
        String mid=event.path("message").path("mid").asText("");
        if(!delivery.instagramEcho(wid,connection,participant,mid,occurred)) return false;
        updates.apply(wid,connection,participant,mid);
        return true;
    }

    void externalEcho(UUID wid,UUID connection,String participant,String mid) {
        delivery.external(wid,connection,participant,mid);
    }
}
