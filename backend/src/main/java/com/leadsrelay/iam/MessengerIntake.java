package com.leadsrelay.iam;

import static com.leadsrelay.iam.MessengerWebhookService.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class MessengerIntake {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final InboundLeads leads;
    private final MessengerOutboundService outbound;
    private final MessengerMedia media;

    MessengerIntake(JdbcTemplate db, ObjectMapper json, InboundLeads leads, MessengerOutboundService outbound,
                    MessengerMedia media) {
        this.db=db;
        this.json=json;
        this.leads=leads;
        this.outbound=outbound;
        this.media=media;
    }

    /** Called with the shared connection/participant advisory lock held. */
    void capture(UUID wid, UUID connection, String page, String psid, Kind kind, JsonNode event,
                 Instant time, Instant receipt) {
        boolean echo=kind==Kind.ECHO;
        JsonNode message=event.path("message");
        String mid=(kind==Kind.POSTBACK ? event.path("postback") : message).path("mid").asText("");
        if (mid.isBlank()) mid="event:"+hash(event.toString());
        if (Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from conversation_message where connection_id=? and provider_message_id=?)
            """,Boolean.class,connection,mid))) return;

        var at=time.atOffset(ZoneOffset.UTC);
        var received=receipt.atOffset(ZoneOffset.UTC);
        var content=content(kind,event);
        var referral=referral(event,page,time);
        var contact=identity(wid,connection,psid,at);
        var existing=db.query("""
            select id,lead_id,link_state,first_touch::text,first_touch_at
            from conversation where workspace_id=? and connection_id=? and external_thread_id=? for update
            """,(r,n)->new Thread(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),
                r.getString(4),r.getObject(5,OffsetDateTime.class)),wid,connection,psid).stream().findFirst().orElse(null);
        boolean enquiry=kind==Kind.MESSAGE || kind==Kind.POSTBACK;
        boolean qualifies=enquiry || (kind==Kind.REFERRAL && existing!=null
            && "SHORTLINK".equals(referral.path("source").asText()) && "OPEN_THREAD".equals(referral.path("type").asText()));
        UUID conversation=existing==null?UUID.randomUUID():existing.id;
        // A separate referral can precede the first message or arrive late in a different batch.
        boolean touchEvent=enquiry || kind==Kind.REFERRAL;
        boolean earlier=touchEvent && (existing==null || existing.at==null || at.isBefore(existing.at)
            || (at.isEqual(existing.at) && !referral.isEmpty() && !parse(existing.touch).has("source")));
        JsonNode touch=earlier ? referral.deepCopy().put("channel",PROVIDER).put("page_id",page)
            : parse(existing==null?null:existing.touch);
        var choice=choose(wid,contact,existing,enquiry,content.body,page,touch);
        if (existing==null) db.update("""
            insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,contact_id)
            values(?,?,?,?,?,?,?)
            """,conversation,wid,connection,PROVIDER,psid,psid,contact);
        db.update("""
            update conversation set lead_id=?,link_state=?,link_reason=case when ? then ? else link_reason end,updated_at=clock_timestamp(),
                latest_customer_at=greatest(latest_customer_at,?::timestamptz)
            where workspace_id=? and id=?
            """,choice.lead,choice.state,enquiry,choice.reason,qualifies?(time.isAfter(receipt)?received:at):null,wid,conversation);
        if (earlier) {
            String marketing=touch.path("marketing_channel").asText(null), campaign=touch.path("campaign").asText(null);
            db.update("""
                update conversation set first_touch=?::jsonb,first_touch_at=?,marketing_channel=?,campaign=?
                where workspace_id=? and id=?
                """,touch.toString(),at,marketing,campaign,wid,conversation);
            if (existing!=null && existing.touch!=null && choice.lead!=null)
                db.update("""
                    update lead set first_touch=?::jsonb,marketing_channel=?,campaign=?
                    where workspace_id=? and id=? and intake_channel=? and intake_asset_id=? and first_touch=?::jsonb
                    """,touch.toString(),marketing,campaign,wid,choice.lead,PROVIDER,page,existing.touch);
        }

        UUID id=UUID.randomUUID();
        var metadata=json.createObjectNode().put("event",kind.name());
        if (message.has("quick_reply")) metadata.set("quick_reply",message.get("quick_reply"));
        if (event.has("postback")) metadata.put("payload",event.path("postback").path("payload").asText());
        if (message.has("sticker_id")) metadata.set("sticker_id",message.get("sticker_id"));
        db.update("""
            insert into conversation_message(id,workspace_id,conversation_id,connection_id,provider,provider_message_id,
                direction,content_type,body,provider_occurred_at,received_at,lead_id,sender_external_id,recipient_external_id,
                reply_to_provider_message_id,referral,provider_content,external_reply,delivery_state,unavailable_attachment)
            values(?,?,?,?,?,?,?::message_direction,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?)
            """,id,wid,conversation,connection,PROVIDER,mid,echo?"OUTBOUND":"INBOUND",content.type,content.body,
            at,received,choice.review==null?choice.lead:null,echo?page:psid,echo?psid:page,
            text(message.path("reply_to").path("mid"),255),referral.isEmpty()?null:referral.toString(),
            metadata.toString(),echo,echo?"SENT":null,content.type.equals("UNSUPPORTED"));
        media.enqueue(wid,conversation,id,connection,message);
        if (echo) {
            outbound.externalEcho(wid,connection,psid,mid);
            return;
        }
        if (kind==Kind.MESSAGE || kind==Kind.OPTOUT)
            outbound.inboundPreference(wid,connection,conversation,contact,id,kind==Kind.OPTOUT?"STOP":content.body,time);
        if (choice.review!=null) leads.review(wid,conversation,id,contact,choice.review,choice.reason,List.of());
        else if (enquiry && choice.lead!=null)
            db.update("""
                insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details,occurred_at)
                values(?,?,'CUSTOMER_MESSAGE_RECEIVED','Customer',
                    jsonb_build_object('conversationId',?::uuid,'messageId',?::uuid,'channel','FACEBOOK_MESSENGER'),?)
                """,wid,choice.lead,conversation,id,at);
        if (enquiry) db.update("update integration_connection set last_inbound_at=clock_timestamp() where id=?",connection);
    }

    private UUID identity(UUID wid,UUID connection,String psid,OffsetDateTime time) {
        var matched=db.query("""
            update contact_channel_identity set first_interaction_at=least(first_interaction_at,?),
                last_interaction_at=greatest(last_interaction_at,?)
            where workspace_id=? and connection_id=? and external_participant_id=? returning contact_id
            """,(r,n)->r.getObject(1,UUID.class),time,time,wid,connection,psid);
        if (!matched.isEmpty()) return matched.getFirst();
        UUID contact=UUID.randomUUID();
        String fallback="Messenger customer · "+contact.toString().substring(0,6);
        db.update("insert into contact(id,workspace_id,display_name,channel_only) values(?,?,?,true)",contact,wid,fallback);
        db.update("""
            insert into contact_channel_identity(workspace_id,connection_id,contact_id,external_participant_id,
                display_name,profile_state,first_interaction_at,last_interaction_at)
            values(?,?,?,?,?,'PENDING',?,?)
            """,wid,connection,contact,psid,fallback,time,time);
        return contact;
    }

    private record Thread(UUID id, UUID lead, String state, String touch, OffsetDateTime at) {}
    private record Choice(UUID lead,String state,String review,String reason) {}

    private Choice choose(UUID wid,UUID contact,Thread existing,boolean enquiry,String body,String page,JsonNode touch) {
        UUID previous=existing==null?null:existing.lead;
        if (!enquiry) return new Choice(previous,existing==null?"CONTACT_ONLY":existing.state,null,null);
        var opportunities=db.query("""
            select id,status in ('WON','LOST') from lead where workspace_id=? and contact_id=? order by id for share
            """,(r,n)->Map.entry(r.getObject(1,UUID.class),r.getBoolean(2)),wid,contact);
        var open=opportunities.stream().filter(l->!l.getValue()).map(Map.Entry::getKey).toList();
        if (previous!=null && open.contains(previous)) return new Choice(previous,"LINKED",null,null);
        if (open.size()==1) return new Choice(open.getFirst(),"LINKED",null,null);
        if (open.size()>1) return new Choice(previous,"AMBIGUOUS","OPPORTUNITY_AMBIGUITY",
                "Multiple open opportunities. Select one or create a separate opportunity.");
        if (!opportunities.isEmpty()) return new Choice(previous,"AMBIGUOUS","CLOSED_OPPORTUNITY",
                "The previous opportunity is closed. Review this enquiry before linking it.");
        return new Choice(leads.messenger(wid,contact,null,null,body,page,touch),"LINKED",null,null);
    }

    private ObjectNode referral(JsonNode event,String page,Instant time) {
        var data=json.createObjectNode();
        JsonNode raw=event.path("referral");
        if (!raw.isObject()) raw=event.path("postback").path("referral");
        if (!raw.isObject()) raw=event.path("message").path("referral");
        if (!raw.isObject() || raw.isEmpty()) return data;
        // Original metadata remains in the encrypted webhook item. Expose a safe projection only.
        data.put("page_id",page).put("timestamp",time.toString());
        for (String field:List.of("source","type","ref","ad_id","campaign_id","adset_id","campaign","headline")) {
            String value=text(raw.path(field),field.equals("campaign")?200:1000);
            if (value!=null) data.put(field,value);
        }
        if (raw.hasNonNull("campaign_name")) data.put("campaign",text(raw.path("campaign_name"),200));
        if (!data.has("adset_id") && raw.hasNonNull("ad_set_id")) data.put("adset_id",text(raw.path("ad_set_id"),255));
        String title=text(raw.path("ads_context_data").path("ad_title"),300);
        if (title!=null) data.put("headline",title);
        if (data.has("ad_id") || "ADS".equals(data.path("source").asText())) data.put("marketing_channel","Facebook Ads");
        return data;
    }

    private record Content(String type,String body) {}
    private Content content(Kind kind,JsonNode event) {
        if (kind==Kind.POSTBACK) return new Content("POSTBACK",Objects.requireNonNullElse(
            text(event.path("postback").path("title"),1000),"Button selected"));
        if (kind==Kind.REFERRAL) return new Content("REFERRAL","Messenger referral");
        if (kind==Kind.OPTIN) return new Content("OPTIN","Messenger opt-in received");
        if (kind==Kind.OPTOUT) return new Content("OPTOUT","Customer opted out of Messenger");
        var msg=event.path("message");
        String body=text(msg.path("text"),65536);
        String type=msg.path("attachments").path(0).path("type").asText("").toUpperCase(Locale.ROOT);
        if (msg.has("quick_reply")) return new Content("QUICK_REPLY",Objects.requireNonNullElse(body,"Quick reply"));
        if (msg.has("sticker_id")) return new Content("STICKER",Objects.requireNonNullElse(body,"Sticker"));
        if (Set.of("IMAGE","AUDIO","VIDEO","FILE","STICKER").contains(type))
            return new Content(type,Objects.requireNonNullElse(body,"Messenger "+type.toLowerCase(Locale.ROOT)));
        if (Set.of("SHARE","FALLBACK","TEMPLATE","LOCATION").contains(type))
            return new Content("SHARE",Objects.requireNonNullElse(
                text(msg.path("attachments").path(0).path("title"),1000),"Shared content"));
        if (body!=null) return new Content("TEXT",body);
        return new Content("UNSUPPORTED","This Messenger content cannot be displayed.");
    }

    private JsonNode parse(String raw) {
        try { return raw==null?json.createObjectNode():json.readTree(raw); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("Invalid stored attribution."); }
    }

    static String text(JsonNode node,int limit) {
        if (!node.isTextual() && !node.isIntegralNumber()) return null;
        String value=node.asText().replace("\0","");
        if (value.isBlank()) return null;
        return value.codePointCount(0,value.length())<=limit?value:value.substring(0,value.offsetByCodePoints(0,limit));
    }
}
