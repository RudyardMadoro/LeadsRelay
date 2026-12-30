package com.leadsrelay.iam;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Shared private attachment worker. The adapter owns the provider-specific download. */
@Service
class InboxMedia {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IamService iam;
    private final LeadAccessPolicy access;
    private final MetaGraphClient meta;
    private final CredentialCipher credentials;
    private final MessengerMedia messenger;
    private final int maxAttempts;

    InboxMedia(JdbcTemplate db, TransactionTemplate tx, IamService iam, LeadAccessPolicy access, MetaGraphClient meta,
               CredentialCipher credentials, MessengerMedia messenger, @Value("${app.meta-media-max-attempts:5}") int maxAttempts) {
        this.db=db;
        this.tx=tx;
        this.iam=iam;
        this.access=access;
        this.meta=meta;
        this.credentials=credentials;
        this.messenger=messenger;
        this.maxAttempts=maxAttempts;
    }

    int processDue() {
        db.update("""
            update private_attachment set state='RETRY_SCHEDULED',next_attempt_at=current_timestamp,
                last_error='Recovered interrupted media retrieval'
            where state='FETCHING' and processing_started_at<current_timestamp-interval '5 minutes'
            """);
        var ids=db.query("""
            select id from private_attachment where exists(select from workspace where id=workspace_id and lifecycle='ACTIVE') and state in ('PENDING','RETRY_SCHEDULED')
                and next_attempt_at<=current_timestamp order by created_at,id limit 20
            """,(r,n)->r.getObject(1,UUID.class));
        int completed=0;
        for (UUID id:ids) if (process(id)) completed++;
        messenger.processProfiles();
        return completed;
    }

    private record Part(UUID message,String provider,String mediaId,int attempt,String kind,String credential,
                        String location,boolean enabled) {}

    private Part claim(UUID id) {
        var parts=db.query("""
            select a.message_id,c.provider,a.media_id,a.attempt_count,coalesce(a.media_kind,m.content_type),
                   c.secret_ciphertext,a.download_ciphertext,c.enabled
            from private_attachment a join conversation_message m on m.id=a.message_id and m.workspace_id=a.workspace_id
            join integration_connection c on c.id=a.connection_id and c.workspace_id=a.workspace_id
            where a.id=? and exists(select from workspace where id=a.workspace_id and lifecycle='ACTIVE') and a.state in('PENDING','RETRY_SCHEDULED') and a.next_attempt_at<=current_timestamp
            for update of a skip locked
            """,(r,n)->new Part(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getInt(4)+1,
                    r.getString(5),r.getString(6),r.getString(7),r.getBoolean(8)),id);
        if (parts.isEmpty()) return null;
        Part part=parts.getFirst();
        db.update("update private_attachment set state='FETCHING',attempt_count=?,processing_started_at=current_timestamp where id=?",
            part.attempt,id);
        return part;
    }

    private boolean process(UUID id) {
        Part part=tx.execute(s->claim(id));
        if (part==null) return false;
        try {
            if (!part.enabled) throw new MetaGraphClient.GraphFailure("Connection disabled.",true);
            var media=switch (part.provider) {
                case "FACEBOOK_MESSENGER","INSTAGRAM" -> messenger.fetch(part.location,part.kind);
                case "WHATSAPP_CLOUD" -> meta.retrieveMedia(part.mediaId,credentials.decrypt(part.credential),
                    "VOICE".equals(part.kind)?"AUDIO":part.kind);
                default -> throw new MetaGraphClient.GraphFailure("Unsupported attachment provider.",false);
            };
            tx.executeWithoutResult(s->{
                int changed=db.update("""
                    update private_attachment set content=?,content_type=?,size_bytes=?,provider_checksum=coalesce(provider_checksum,?),
                        state='AVAILABLE',available_at=current_timestamp,processing_started_at=null,last_error=null,download_ciphertext=null
                    where id=? and state='FETCHING' and attempt_count=?
                    """,media.bytes(),media.contentType(),media.size(),media.checksum(),id,part.attempt);
                if (changed>0) refresh(part.message);
            });
            return true;
        } catch (RuntimeException ex) {
            boolean retry=part.attempt<maxAttempts && (!(ex instanceof MetaGraphClient.GraphFailure f) || f.transientFailure);
            String reason=ex instanceof MetaGraphClient.GraphFailure ? ex.getMessage() : "Media retrieval failed.";
            String terminal=!"INSTAGRAM".equals(part.provider)?"UNAVAILABLE":
                ex instanceof MessengerDownload.Gone?"EXPIRED":"RETRIEVAL_FAILED";
            tx.executeWithoutResult(s->{
                int changed=db.update("""
                    update private_attachment set download_ciphertext=case when ? then download_ciphertext end,state=?,next_attempt_at=current_timestamp+(? * interval '1 second'),
                        processing_started_at=null,last_error=? where id=? and state='FETCHING' and attempt_count=?
                    """,retry,retry?"RETRY_SCHEDULED":terminal,1L<<Math.min(part.attempt,9),reason,id,part.attempt);
                if (changed>0) refresh(part.message);
            });
            return false;
        }
    }

    private void refresh(UUID id) {
        db.queryForObject("select id from conversation_message where id=? for update",UUID.class,id);
        db.update("""
            update conversation_message set media_state=parts.state,unavailable_attachment=parts.missing,
                content_state=case when provider='INSTAGRAM' and content_state='PROCESSING' then
                    case when parts.state='AVAILABLE' then 'AVAILABLE' when parts.state='UNAVAILABLE' then parts.terminal
                         else 'PROCESSING' end else content_state end,
                media_mime_type=coalesce(media_mime_type,parts.mime),provider_checksum=coalesce(provider_checksum,parts.checksum)
            from (select case when bool_or(state='AVAILABLE') then 'AVAILABLE'
                        when bool_or(state='RETRY_SCHEDULED') then 'RETRY_SCHEDULED'
                        when bool_or(state in ('PENDING','FETCHING')) then 'PENDING' else 'UNAVAILABLE' end state,
                        bool_or(state in ('UNAVAILABLE','RETRY_SCHEDULED','EXPIRED','RETRIEVAL_FAILED','UNSUPPORTED')) missing,
                        case when bool_or(state='EXPIRED') then 'EXPIRED'
                             when bool_or(state='RETRIEVAL_FAILED') then 'RETRIEVAL_FAILED' else 'UNAVAILABLE' end terminal,
                        min(content_type) mime,min(provider_checksum) checksum
                  from private_attachment where message_id=?) parts
            where id=? and content_state<>'DELETED'
            """,id,id);
    }

    ResponseEntity<byte[]> attachment(String token,UUID wid,UUID id) {
        var viewer=iam.require(token,wid,"VIEW_SALES_DATA");
        return db.query("""
            select a.content,a.content_type,a.original_filename from private_attachment a
            join conversation c on c.workspace_id=a.workspace_id and c.id=a.conversation_id
            where a.workspace_id=? and a.id=? and a.state='AVAILABLE' and (%s)
            """.formatted(access.conversationPredicate(viewer,"c")),
            (r,n)->response(r.getBytes(1),r.getString(2),MessengerMedia.filename(r.getString(3))),wid,id)
            .stream().findFirst().orElseThrow(InboxMedia::hidden);
    }

    ResponseEntity<byte[]> avatar(String token,UUID wid,UUID conversation) {
        var viewer=iam.require(token,wid,"VIEW_SALES_DATA");
        return db.query("""
            select i.profile_picture,i.picture_mime from conversation c join contact_channel_identity i
              on i.workspace_id=c.workspace_id and i.connection_id=c.connection_id
                and i.external_participant_id=c.external_participant_id and i.contact_id=c.contact_id
            where c.workspace_id=? and c.id=? and i.profile_picture is not null and (%s)
            """.formatted(access.conversationPredicate(viewer,"c")),
            (r,n)->response(r.getBytes(1),r.getString(2),null),wid,conversation)
            .stream().findFirst().orElseThrow(InboxMedia::hidden);
    }

    private static ResponseEntity<byte[]> response(byte[] data,String mime,String filename) {
        var response=ResponseEntity.ok().contentType(MediaType.parseMediaType(
            Objects.requireNonNullElse(mime,MediaType.APPLICATION_OCTET_STREAM_VALUE)))
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore());
        if (filename!=null) response.header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename).build().toString());
        return response.body(data);
    }

    private static ApiException hidden() { return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found"); }
}
