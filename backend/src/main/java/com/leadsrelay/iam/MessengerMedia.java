package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class MessengerMedia {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final MessengerPageClient graph;
    private final MessengerPageService pages;
    private final InstagramAccountClient instagram;
    private final InstagramAccountService accounts;
    private final CredentialCipher cipher;
    private final MessengerDownload downloads;

    MessengerMedia(JdbcTemplate db,TransactionTemplate tx,MessengerPageClient graph,MessengerPageService pages,
                   CredentialCipher cipher,MessengerDownload downloads,InstagramAccountClient instagram,InstagramAccountService accounts) {
        this.db=db;
        this.tx=tx;
        this.graph=graph;
        this.pages=pages;
        this.cipher=cipher;
        this.downloads=downloads;
        this.instagram=instagram;
        this.accounts=accounts;
    }

    static String filename(String raw) {
        if (raw==null) return "attachment";
        String name=raw.replaceAll("[^a-zA-Z0-9_ .-]","_").replaceAll("\\.{2,}","_").strip();
        return name.isEmpty() || name.equals(".") ? "attachment" : name.substring(0,Math.min(name.length(),160));
    }

    static boolean validate(byte[] bytes,String mime) {
        if (bytes==null || bytes.length<4 || mime==null) return false;
        String start=new String(bytes,0,Math.min(bytes.length,16),StandardCharsets.ISO_8859_1);
        return switch (mime) {
            case "image/jpeg" -> start.startsWith("\377\330\377");
            case "image/png" -> start.startsWith("\211PNG\r\n\032\n");
            case "image/gif" -> start.startsWith("GIF87a") || start.startsWith("GIF89a");
            case "image/webp" -> start.startsWith("RIFF") && start.startsWith("WEBP",8);
            case "video/mp4","audio/mp4","audio/x-m4a" -> start.startsWith("ftyp",4);
            case "audio/mpeg" -> start.startsWith("ID3") || (bytes[0]==-1 && (bytes[1]&0xe0)==0xe0);
            case "audio/ogg" -> start.startsWith("OggS");
            case "audio/wav" -> start.startsWith("RIFF") && start.startsWith("WAVE",8);
            case "application/pdf" -> start.startsWith("%PDF-");
            default -> false;
        };
    }

    void enqueue(UUID wid,UUID conversation,UUID id,UUID connection,JsonNode message) {
        int count=0;
        boolean pending=false;
        for (var part:message.path("attachments")) {
            String kind=part.path("type").asText("").toUpperCase(Locale.ROOT);
            if (!Set.of("IMAGE","AUDIO","VIDEO","FILE","STICKER").contains(kind)) continue;
            String url=part.path("payload").path("url").asText("");
            String name=filename(part.path("title").asText(part.path("payload").path("name").asText(kind.toLowerCase(Locale.ROOT))));
            boolean safe=MessengerDownload.allowed(url);
            pending|=safe;
            db.update("""
                insert into private_attachment(workspace_id,conversation_id,message_id,connection_id,media_id,
                    original_filename,download_ciphertext,media_kind,state,last_error)
                values(?,?,?,?,?,?,?,?,?,?)
                """,wid,conversation,id,connection,"part-"+(++count),name,safe?cipher.encrypt(url):null,kind,
                safe?"PENDING":"UNAVAILABLE",safe?null:"Missing or untrusted attachment location.");
        }
        if (count>0) db.update("update conversation_message set media_state=?,unavailable_attachment=? where id=?",
            pending?"PENDING":"UNAVAILABLE",!pending,id);
    }

    MetaGraphClient.Media fetch(String encrypted,String kind) {
        return downloads.download(cipher.decrypt(encrypted),kind);
    }

    private record Profile(UUID id,UUID wid,UUID connection,UUID contact,String psid,String fallback,boolean instagram) {}

    // Enrichment happens after capture commits. A denied profile cannot hold up an enquiry.
    void processProfiles() {
        var profiles=db.query("""
            select i.id,i.workspace_id,i.connection_id,i.contact_id,i.external_participant_id,i.display_name,c.provider
            from contact_channel_identity i join integration_connection c on c.workspace_id=i.workspace_id and c.id=i.connection_id
            where exists(select from workspace where id=i.workspace_id and lifecycle='ACTIVE') and i.profile_state='PENDING' and c.provider in ('FACEBOOK_MESSENGER','INSTAGRAM') and c.enabled
            order by i.created_at limit 5
            """,(r,n)->new Profile(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                r.getObject(4,UUID.class),r.getString(5),r.getString(6),"INSTAGRAM".equals(r.getString(7))));
        for (Profile p:profiles) {
            try {
                var details=p.instagram?instagram.get(p.psid+"?fields=name,username,profile_pic",accounts.credential(p.wid,p.connection))
                    :graph.get(p.psid+"?fields=first_name,last_name,profile_pic",pages.credential(p.wid,p.connection));
                String username=p.instagram?MessengerIntake.text(details.path("username"),100):null;
                String name=p.instagram?details.path("name").asText("").strip()
                    :(details.path("first_name").asText("")+" "+details.path("last_name").asText("")).strip();
                var avatar=picture(details.path("profile_pic").asText(""));
                String display=name.isBlank() || name.length()>200 || name.chars().anyMatch(Character::isISOControl) ? p.fallback : name;
                tx.executeWithoutResult(status->{
                    int count=db.update("""
                        update contact_channel_identity set display_name=?,profile_state=?,profile_picture=?,picture_mime=?,username=?
                        where workspace_id=? and id=? and profile_state='PENDING'
                        """,display,display.equals(p.fallback) && avatar==null && username==null?"UNAVAILABLE":"AVAILABLE",
                        avatar==null?null:avatar.bytes(),avatar==null?null:avatar.contentType(),username,p.wid,p.id);
                    if (count>0) db.update("""
                        update contact set display_name=? where workspace_id=? and id=? and channel_only and display_name=?
                        """,display,p.wid,p.contact,p.fallback);
                });
            } catch (RuntimeException denied) {
                db.update("update contact_channel_identity set profile_state='UNAVAILABLE' where id=? and profile_state='PENDING'",p.id);
            }
        }
    }

    private MetaGraphClient.Media picture(String url) {
        if (!MessengerDownload.allowed(url)) return null;
        try { return downloads.download(url,"PROFILE"); }
        catch (RuntimeException unavailable) { return null; }
    }
}
