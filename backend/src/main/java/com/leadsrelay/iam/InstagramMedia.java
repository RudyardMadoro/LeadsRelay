package com.leadsrelay.iam;

import static com.leadsrelay.iam.MessengerIntake.text;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class InstagramMedia {
    static final Set<String> KINDS=Set.of("IMAGE","VIDEO","AUDIO","FILE","STICKER","IG_POST","IG_REEL",
        "REEL","SHARE","STORY_MENTION","STORY_REPLY","IG_STORY");
    private static final Set<String> DOWNLOADABLE=Set.of("IMAGE","VIDEO","AUDIO","FILE","STICKER");
    private final JdbcTemplate db;
    private final CredentialCipher cipher;

    InstagramMedia(JdbcTemplate db,CredentialCipher cipher) {
        this.db=db;
        this.cipher=cipher;
    }

    static String label(String kind) {
        return switch(kind) {
            case "IG_POST","SHARE" -> "Shared Instagram post";
            case "IG_REEL","REEL" -> "Shared reel";
            case "STORY_MENTION" -> "Story mention";
            case "IG_STORY","STORY_REPLY" -> "Instagram story";
            default -> "Instagram "+kind.toLowerCase(Locale.ROOT);
        };
    }

    void enqueue(UUID wid,UUID conversation,UUID id,UUID connection,JsonNode message,String type) {
        var attachments=message.path("attachments");
        var story=message.path("reply_to").path("story");
        String reference=text(story.path("id"),255);
        if (reference==null) reference=text(message.path("sticker_id"),255);
        String state="UNSUPPORTED".equals(type)?"UNSUPPORTED":"AVAILABLE";
        int count=0;
        boolean pending=false;
        boolean hasPost=false;
        for (var part:attachments) if ("ig_post".equals(part.path("type").asText())) hasPost=true;
        for (var part:attachments) {
            String kind=part.path("type").asText("").toUpperCase(Locale.ROOT);
            if (hasPost && "SHARE".equals(kind)) continue;
            if (!KINDS.contains(kind)) kind="UNSUPPORTED";
            var payload=part.path("payload");
            String providerId=null;
            for (String key:List.of("attachment_id","ig_post_media_id","reel_video_id","media_id","id")) {
                providerId=text(payload.path(key),255);
                if (providerId!=null) break;
            }
            if (reference==null && !DOWNLOADABLE.contains(kind)) reference=providerId;
            String url=payload.path("url").asText("");
            String name=MessengerMedia.filename(payload.path("name").asText(part.path("title").asText(label(kind))));
            OffsetDateTime expires=expiry(payload.path("expires_at"));
            String status;
            if ("UNSUPPORTED".equals(kind) || "UNSUPPORTED".equals(type)) status="UNSUPPORTED";
            else if (expires!=null && !expires.isAfter(OffsetDateTime.now())) status="EXPIRED";
            // Shared posts, reels and ephemeral stories are references. Never cache their remote content.
            else if (!DOWNLOADABLE.contains(kind) || !MessengerDownload.allowed(url)) status="UNAVAILABLE";
            else status="PENDING";
            boolean fetch="PENDING".equals(status);
            pending|=fetch;
            if (count==0 && !message.hasNonNull("text")) state=fetch?"PROCESSING":status;
            db.update("""
                insert into private_attachment(workspace_id,conversation_id,message_id,connection_id,media_id,
                    original_filename,download_ciphertext,media_kind,state,provider_attachment_id,expires_at)
                values(?,?,?,?,?,?,?,?,?,?,?)
                """,wid,conversation,id,connection,"part-"+(++count),name,fetch?cipher.encrypt(url):null,
                kind,status,providerId,expires);
        }
        if (count==0 && "STICKER".equals(type)) state="UNAVAILABLE";
        db.update("""
            update conversation_message set content_state=?,reference_id=?,media_state=?,unavailable_attachment=?
            where workspace_id=? and id=?
            """,state,reference,count==0?"NONE":pending?"PENDING":"UNAVAILABLE",
            !pending && !"AVAILABLE".equals(state),wid,id);
    }

    private static OffsetDateTime expiry(JsonNode node) {
        try {
            if (node.isNumber()) return Instant.ofEpochSecond(node.asLong()).atOffset(ZoneOffset.UTC);
            if (node.isTextual()) return OffsetDateTime.parse(node.textValue());
        } catch (DateTimeException ignored) { /* Unknown expiry must not be inferred. */ }
        return null;
    }
}
