package com.leadsrelay.iam;

import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** One standard-window policy used for the composer, enqueue, uploads and final dispatch. */
@Service
class MessengerReplyPolicy {
    static final String CHANNEL="FACEBOOK_MESSENGER";
    private static final Map<String,String> TYPES=Map.of(
        "image/jpeg","IMAGE","image/png","IMAGE","image/gif","IMAGE","image/webp","IMAGE",
        "video/mp4","VIDEO","audio/mpeg","AUDIO","audio/ogg","AUDIO","application/pdf","FILE");
    private final JdbcTemplate db;
    private final LeadAccessPolicy access;
    private final MessengerPageService pages;
    private final InstagramAccountService instagram;
    private final MessagingConsentService consent;
    private final Clock clock;
    private final boolean enabled;
    private final boolean mediaEnabled;
    private final boolean instagramMediaEnabled;
    private final long maxBytes;

    MessengerReplyPolicy(JdbcTemplate db,LeadAccessPolicy access,MessengerPageService pages,InstagramAccountService instagram,
                         MessagingConsentService consent,Clock clock,
                         @Value("${app.outbound-dispatch-enabled:false}") boolean enabled,
                         @Value("${app.messenger-attachments-enabled:true}") boolean mediaEnabled,
                         @Value("${app.instagram-attachments-enabled:true}") boolean instagramMediaEnabled,
                         @Value("${app.meta-media-max-bytes:26214400}") long maxBytes) {
        this.db=db;
        this.access=access;
        this.pages=pages;
        this.instagram=instagram;
        this.consent=consent;
        this.clock=clock;
        this.enabled=enabled;
        this.maxBytes=Math.min(maxBytes,25L*1024*1024);
        this.mediaEnabled=mediaEnabled&&this.maxBytes>0;
        this.instagramMediaEnabled=instagramMediaEnabled&&this.maxBytes>0;
    }

    record Context(OutboundStore.Route route,String name,Instant latest,boolean linked,boolean verified,boolean mediaGranted) {
        String scope() { return route.instagram()?InstagramOutboundService.SCOPE:"MESSENGER_ALL"; }
    }

    Context context(IamService.Access actor,UUID conversation) {
        return db.query("""
            select c.connection_id,c.lead_id,c.contact_id,i.external_asset_id,c.external_participant_id,
                i.display_name,c.latest_customer_at,
                c.link_state='LINKED' and l.id is not null and l.status not in('WON','LOST') as linked,
                exists(select 1 from contact_channel_identity x where x.workspace_id=c.workspace_id
                    and x.connection_id=c.connection_id and x.external_participant_id=c.external_participant_id
                    and x.contact_id=c.contact_id and x.verified) as verified,
                i.provider,i.linked_page_id,i.required_permissions @> ?::text[] as media_granted
            from conversation c join integration_connection i on i.id=c.connection_id and i.workspace_id=c.workspace_id
            left join lead l on l.id=c.lead_id and l.workspace_id=c.workspace_id and l.contact_id=c.contact_id
            where c.workspace_id=? and c.id=? and c.channel=i.provider and i.provider in ('FACEBOOK_MESSENGER','INSTAGRAM')
              and
            """+access.conversationPredicate(actor,"c"),(r,n)->new Context(
                new OutboundStore.Route(conversation,r.getObject(1,UUID.class),r.getObject(2,UUID.class),
                    r.getObject(3,UUID.class),r.getString(10),r.getString(10),r.getString(4),r.getString(5),r.getString(11)),r.getString(6),
                r.getTimestamp(7)==null?null:r.getTimestamp(7).toInstant(),r.getBoolean(8),r.getBoolean(9),r.getBoolean(12)),
            InstagramAccountClient.MEDIA_PERMISSIONS.toArray(String[]::new),
            actor.workspaceId(),conversation).stream().findFirst().orElseThrow(()->new ApiException(
                HttpStatus.NOT_FOUND,"NOT_FOUND","Resource not found"));
    }

    // Keep the credential internal. Only the allow-listed public fields are returned to the composer.
    static final class Decision {
        final Map<String,Object> view;
        private final String credential;
        private final List<String> reasons;

        Decision(Map<String,Object> view,String credential,List<String> reasons) {
            this.view=view;
            this.credential=credential;
            this.reasons=reasons;
        }

        String require(boolean attachment) {
            if(!reasons.isEmpty()) throw blocked(reasons.getFirst());
            if(attachment&&!Boolean.TRUE.equals(view.get("attachmentAllowed")))
                throw blocked("Attachments are unavailable. Check the account permissions or send a text reply.");
            return credential;
        }
    }

    String credential(UUID wid,OutboundStore.Route route) {
        return route.instagram()?instagram.credential(wid,route.connection()):pages.credential(wid,route.connection());
    }

    void recordFailure(UUID wid,OutboundStore.Route route,String category) {
        if(route.instagram()) instagram.recordFailure(wid,route.connection(),category);
        else pages.recordFailure(wid,route.connection(),category);
    }

    Decision evaluate(IamService.Access actor,Context c) {
        var route=c.route;
        boolean ig=route.instagram();
        UUID wid=actor.workspaceId();
        Instant now=clock.instant(),expires=c.latest==null?null:c.latest.plus(Duration.ofHours(24));
        boolean open=expires!=null&&!now.isBefore(c.latest)&&now.isBefore(expires);
        boolean writer=!"REPORTING_VIEWER".equals(actor.role())&&route.lead()!=null&&access.canAccessLead(actor,route.lead());
        boolean recipient=c.verified&&route.participant().matches("[0-9]{1,255}")&&!route.participant().equals(route.asset());
        var preference=consent.latestThreadPreference(wid,route.connection(),route.conversation(),c.scope());
        boolean optedOut="OPT_OUT".equals(preference);
        List<String> reasons=new ArrayList<>();
        if(!c.linked) reasons.add("Link this conversation to an active lead before replying.");
        if(!writer) reasons.add("You do not have permission to reply. Claim the lead or ask its owner for access.");
        if(!recipient) reasons.add("Review the business account and customer identity before replying.");
        if(optedOut) reasons.add("This customer has opted out of messaging on this account.");
        if(!enabled) reasons.add("Outbound dispatch is paused by the operator.");
        String credential=null;
        try { credential=credential(wid,route); }
        catch(FacebookPageGraph.Failure|IllegalStateException ignored) { /* No provider detail in client output. */ }
        if(credential==null||credential.isBlank()||ig&&(route.linkedPageId()==null||!route.linkedPageId().matches("[0-9]{1,255}")))
            reasons.add(ig?"Reconnect this Instagram account to send messages.":
                "Facebook Page authorisation is required. Ask an administrator to validate the Page and messaging permissions.");
        if(!open) reasons.add(c.latest==null?"Wait for the customer to message this account before replying.":
            ig?"The Instagram messaging window has expired. Wait for another customer message.":
                "The Messenger reply window has expired. Wait for another customer message.");
        boolean canRecord=writer&&recipient&&route.contact()!=null&&access.canAccessContact(actor,route.contact());
        var view=new LinkedHashMap<String,Object>();
        view.put("conversationId",route.conversation());
        view.put("connectionId",route.connection());
        view.put("sendingNumber",c.name);
        view.put("pageName",c.name);
        view.put("latestCustomerMessageAt",c.latest);
        view.put("windowExpiresAt",expires);
        view.put("windowOpen",open);
        view.put("waitingForResponse",!open);
        view.put("dispatchPaused",!enabled);
        view.put("freeFormAllowed",reasons.isEmpty());
        view.put("attachmentAllowed",reasons.isEmpty()&&(ig?instagramMediaEnabled&&c.mediaGranted:mediaEnabled));
        view.put("attachmentTypes",new TreeSet<>((ig?InstagramOutboundService.TYPES:TYPES).keySet()));
        view.put("maxAttachmentBytes",sizeLimit(ig,false));
        if(ig) view.put("maxImageBytes",sizeLimit(true,true));
        view.put("templateAllowed",false);
        view.put("templateRequired",false);
        view.put("templates",List.of());
        view.put("optedOut",optedOut);
        view.put("consentRecorded","OPT_IN".equals(preference));
        view.put("canRecordConsent",canRecord);
        view.put("canReconsent",canRecord&&actor.permissions().contains("MANAGE_SALES"));
        view.put("reasons",reasons);
        return new Decision(view,credential,reasons);
    }

    private long sizeLimit(boolean ig,boolean image) {
        return ig?Math.min(maxBytes,image?8_000_000L:25_000_000L):maxBytes;
    }

    OutboundStore.Attachment validate(OutboundStore.Route route,String filename,String mime,byte[] bytes) {
        var types=route.instagram()?InstagramOutboundService.TYPES:TYPES;
        if(bytes==null||bytes.length==0||bytes.length>sizeLimit(route.instagram(),mime!=null&&mime.startsWith("image/")))
            throw bad("Select a non-empty attachment within this channel's size limit.");
        if(mime==null||!types.containsKey(mime)||!MessengerMedia.validate(bytes,mime))
            throw bad("Select a supported attachment whose content matches its file type.");
        String name=MessengerMedia.filename(filename);
        return new OutboundStore.Attachment(types.get(mime),name==null||name.isBlank()?"attachment":name,mime,bytes);
    }

    static ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message); }
    static ApiException blocked(String message) { return new ApiException(HttpStatus.CONFLICT,"SEND_NOT_ELIGIBLE",message); }
}
