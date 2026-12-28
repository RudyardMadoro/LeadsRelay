package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Keep only the latest changes, including those received before their target message. */
@Service
class InstagramUpdates {
    private final JdbcTemplate db;
    private final CredentialCipher cipher;

    InstagramUpdates(JdbcTemplate db,CredentialCipher cipher) {
        this.db=db;
        this.cipher=cipher;
    }

    void record(UUID wid,UUID connection,String participant,String mid,InstagramWebhookService.Kind kind,
                JsonNode event,OffsetDateTime at) {
        db.update("""
            insert into instagram_message_update(workspace_id,connection_id,participant_id,mid)
            values(?,?,?,?) on conflict do nothing
            """,wid,connection,participant,mid);
        switch (kind) {
            case DELETE -> db.update("""
                update instagram_message_update set deleted=true,edit_ciphertext=null,reaction=null
                where workspace_id=? and connection_id=? and participant_id=? and mid=?
                """,wid,connection,participant,mid);
            case EDIT -> {
                var edit=event.path("message_edit");
                int number=Math.max(0,edit.path("num_edit").asInt());
                db.update("""
                    update instagram_message_update set edited_at=?,edit_number=?,edit_ciphertext=?
                    where workspace_id=? and connection_id=? and participant_id=? and mid=? and not deleted
                      and (edited_at is null or (edit_number,edited_at)<(?,?))
                    """,at,number,cipher.encrypt(MessengerIntake.text(edit.path("text"),65536)),
                    wid,connection,participant,mid,number,at);
            }
            case REACTION -> {
                var reaction=event.path("reaction");
                String emoji=MessengerIntake.text(reaction.path("emoji"),64);
                if (emoji==null) emoji=MessengerIntake.text(reaction.path("reaction"),64);
                db.update("""
                    update instagram_message_update set reaction_at=?,reaction=?
                    where workspace_id=? and connection_id=? and participant_id=? and mid=? and not deleted
                      and (reaction_at is null or reaction_at<?)
                    """,at,"unreact".equals(reaction.path("action").asText())?null:emoji,wid,connection,participant,mid,at);
            }
            default -> throw new IllegalArgumentException("Unsupported message change.");
        }
        apply(wid,connection,participant,mid);
    }

    void apply(UUID wid,UUID connection,String participant,String mid) {
        var rows=db.queryForList("""
            select u.deleted,u.edited_at,u.edit_ciphertext,u.reaction,m.id,m.outbound_send_id
            from instagram_message_update u
            join conversation_message m on m.workspace_id=u.workspace_id and m.connection_id=u.connection_id
              and m.provider_message_id=u.mid and m.provider='INSTAGRAM'
            join conversation c on c.id=m.conversation_id and c.workspace_id=u.workspace_id
              and c.external_participant_id=u.participant_id and c.connection_id=u.connection_id
            where u.workspace_id=? and u.connection_id=? and u.participant_id=? and u.mid=? for update of u,m
            """,wid,connection,participant,mid);
        if (rows.isEmpty()) return;
        var row=rows.getFirst();
        var id=row.get("id");
        if (Boolean.TRUE.equals(row.get("deleted"))) {
            db.update("delete from private_attachment where workspace_id=? and message_id=?",wid,id);
            db.update("""
                update conversation_message set content_state='DELETED',body='This message was unsent.',
                    content_type='DELETED',media_state='NONE',media_caption=null,media_filename=null,media_id=null,
                    provider_checksum=null,media_mime_type=null,unavailable_attachment=false,provider_content='{}',
                    reaction=null,edited_at=null,reference_id=null,referral=null,reply_to_provider_message_id=null
                where workspace_id=? and id=?
                """,wid,id);
            if (row.get("outbound_send_id")!=null)
                db.update("""
                    update outbound_send set body='This message was unsent.',rendered_preview=null
                    where workspace_id=? and id=? and kind='FREE_FORM'
                    """,wid,row.get("outbound_send_id"));
            return;
        }
        String edit=(String)row.get("edit_ciphertext");
        db.update("""
            update conversation_message set reaction=?,edited_at=?,body=coalesce(?,body)
            where workspace_id=? and id=? and content_state<>'DELETED'
            """,row.get("reaction"),row.get("edited_at"),edit==null?null:cipher.decrypt(edit),wid,id);
        if (edit!=null) db.update("""
            update instagram_message_update set edit_ciphertext=null
            where workspace_id=? and connection_id=? and participant_id=? and mid=?
            """,wid,connection,participant,mid);
    }
}
