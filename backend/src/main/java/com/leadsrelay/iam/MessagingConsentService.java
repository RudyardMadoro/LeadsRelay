package com.leadsrelay.iam;

import static com.leadsrelay.iam.RecipientDirectory.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MessagingConsentService {
    private static final Set<String> SOURCES = Set.of("WEBSITE","FACEBOOK","TELEPHONE","IN_PERSON","WRITTEN","EXISTING_CUSTOMER","OTHER");
    private final JdbcTemplate db;
    private final IamService iam;
    private final RecipientDirectory directory;
    private final LeadAccessPolicy policy;
    private final Clock clock;

    MessagingConsentService(JdbcTemplate db, IamService iam, RecipientDirectory directory, LeadAccessPolicy policy, Clock clock) {
        this.db=db;
        this.iam=iam;
        this.directory=directory;
        this.policy=policy;
        this.clock=clock;
    }

    record Evidence(UUID leadId, @Size(max=100) String phone, @Size(max=2) String countryCode,
                    @Size(max=16) String normalizedPhone, @NotBlank String preference, @NotBlank String scope,
                    @NotBlank String source, @NotNull Instant evidenceAt, @NotBlank @Size(max=1000) String reason) {}

    // Opt-in belongs to the chosen contact and phone. A withdrawal applies
    // even when a second contact or another business number is used.
    String latest(UUID contact, String participant, String scope) {
        return db.query("""
            select case when p.scope='WHATSAPP_UTILITY' and p.preference='OPT_IN' then 'UTILITY_ONLY'
                        else p.preference end
            from contact c join contact_messaging_preference_event p on p.workspace_id=c.workspace_id
            where c.id=? and (p.scope=? or (?='WHATSAPP_ALL' and p.scope='WHATSAPP_UTILITY'))
              and ((p.recipient_phone=? and (p.contact_id=c.id or p.preference='OPT_OUT'))
                  or (p.recipient_phone is null and p.contact_id=c.id and p.preference='OPT_OUT'))
            order by p.evidence_at desc,(p.preference='OPT_OUT') desc,p.created_at desc,p.id desc limit 1
            """,(r,n)->r.getString(1),contact,scope,scope,participant).stream().findFirst().orElse(null);
    }

    // Messenger and Instagram opt-outs follow the scoped thread even if a manager re-links its contact.
    String latestThreadPreference(UUID wid, UUID connection, UUID conversation, String scope) {
        return db.query("""
            select preference from contact_messaging_preference_event
            where workspace_id=? and connection_id=? and conversation_id=? and scope=?
            order by evidence_at desc,(preference='OPT_OUT') desc,created_at desc,id desc limit 1
            """,(r,n)->r.getString(1),wid,connection,conversation,scope).stream().findFirst().orElse(null);
    }

    void inboundWithdrawal(UUID wid,UUID connection,UUID conversation,UUID contact,UUID message,String body,Instant occurred,
                           String channel,String scope) {
        if(body==null||!Set.of("stop","unsubscribe","cancel","end","quit")
                .contains(body.toLowerCase(Locale.ROOT).replaceAll("[^a-z]",""))) return;
        OffsetDateTime at=occurred.atOffset(ZoneOffset.UTC);
        int inserted=db.update("""
            insert into contact_messaging_preference_event(workspace_id,contact_id,connection_id,conversation_id,
                message_id,preference,scope,source,evidence_at,withdrawn_at,reason)
            values(?,?,?,?,?,'OPT_OUT',?,'INBOUND_KEYWORD',?,?,?)
            on conflict(message_id,preference,scope) where message_id is not null do nothing
            """,wid,contact,connection,conversation,message,scope,at,at,
            "Customer withdrew "+("INSTAGRAM".equals(channel)?"Instagram":"Messenger")+" permission");
        if(inserted==1) db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details,occurred_at)
            select workspace_id,lead_id,'MESSAGING_PREFERENCE_CHANGED','Customer',
                jsonb_build_object('channel',channel,'scope',?::text,'source','INBOUND_KEYWORD',
                                   'preference','OPT_OUT','conversationId',id),?
            from conversation where workspace_id=? and id=? and channel=? and lead_id is not null
            """,scope,at,wid,conversation,channel);
    }

    @Transactional
    Map<String,Object> save(IamService.Access a, UUID contact, UUID lead, Evidence evidence) {
        if (!SOURCES.contains(evidence.source())) throw bad("Select how the customer gave or withdrew permission.");
        var selected=directory.select(a,lead,contact,evidence.phone(),evidence.countryCode(),true);
        var phone=selected.phone();
        String participant=phone.participant();
        if (evidence.normalizedPhone()!=null && !phone.normalizedPhone().equals(evidence.normalizedPhone()))
            throw bad("The recipient number changed. Review the contact and permission again.");
        if (phone.countryCode()!=null && selected.recipient().phone()!=null && !selected.recipient().phone().startsWith("+"))
            db.update("""
                update contact set country_code=? where workspace_id=? and id=? and country_code is null and phone=?
                """,phone.countryCode(),a.workspaceId(),contact,selected.recipient().phone());
        return record(a,contact,selected.recipient().leadId(),null,null,participant,evidence.preference(),evidence.scope(),
            evidence.source(),evidence.evidenceAt(),evidence.reason());
    }

    @Transactional
    Map<String,Object> record(IamService.Access a, UUID contact, UUID lead, UUID connection, UUID conversation,
                              String participant, String preference, String scope, String source, Instant evidenceAt, String reason) {
        if ("REPORTING_VIEWER".equals(a.role()) || !policy.canAccessContact(a,contact)
            || (lead!=null && !policy.canAccessLead(a,lead))) throw hidden();
        String channel="INSTAGRAM_ALL".equals(scope)?"INSTAGRAM":"MESSENGER_ALL".equals(scope)?"FACEBOOK_MESSENGER":"WHATSAPP";
        boolean scoped=!"WHATSAPP".equals(channel) && connection!=null && conversation!=null &&
            Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from conversation where workspace_id=? and id=? and connection_id=?
                    and channel=? and contact_id=? and external_participant_id=?)
                """,Boolean.class,a.workspaceId(),conversation,connection,channel,contact,participant));
        if (participant==null || participant.isBlank()) throw bad("Choose a valid recipient.");
        if (preference==null || !Set.of("OPT_IN","OPT_OUT").contains(preference)
            || scope==null || !scoped && !Set.of("WHATSAPP_ALL","WHATSAPP_UTILITY","WHATSAPP_MARKETING").contains(scope)
            || ("WHATSAPP_UTILITY".equals(scope) && !"OPT_IN".equals(preference)))
            throw bad("Choose a valid messaging permission and purpose.");
        if (source==null || (!SOURCES.contains(source) && !"STAFF_RECORDED".equals(source))
            || LeadService.blank(reason)==null || reason.length()>1000)
            throw bad("Record the source and supporting evidence for this decision.");
        if (evidenceAt==null || evidenceAt.isAfter(clock.instant()))
            throw bad("Enter the date and time permission was obtained or withdrawn. It cannot be in the future.");
        UUID wid=a.workspaceId();
        db.query("select pg_advisory_xact_lock(hashtextextended(?::text || ':consent:' || ?,0))",
            (org.springframework.jdbc.core.ResultSetExtractor<Void>)r->null,wid,scoped?"messenger:"+conversation:participant);
        String effectiveScope="WHATSAPP_UTILITY".equals(scope) ? "WHATSAPP_ALL" : scope;
        if ("OPT_IN".equals(preference) && "OPT_OUT".equals(scoped ? latestThreadPreference(wid,connection,conversation,scope) : latest(contact,participant,effectiveScope))
            && !a.permissions().contains("MANAGE_SALES"))
            throw new ApiException(HttpStatus.FORBIDDEN,"CONSENT_WITHDRAWN",
                "This recipient opted out. A sales manager must review any new permission.");
        UUID id=UUID.randomUUID();
        OffsetDateTime at=evidenceAt.atOffset(ZoneOffset.UTC);
        db.update("""
            insert into contact_messaging_preference_event(id,workspace_id,contact_id,connection_id,conversation_id,
                preference,scope,source,evidence_at,actor_user_id,reason,recipient_phone,withdrawn_at)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,id,wid,contact,connection,conversation,preference,scope,source,at,a.user().id(),reason.trim(),scoped?null:participant,
            "OPT_OUT".equals(preference)?at:null);
        var details=new LinkedHashMap<String,Object>();
        details.put("preference",preference);
        details.put("scope",scope);
        details.put("source",source);
        details.put("channel",channel);
        details.put("evidenceAt",evidenceAt.toString());
        details.put("id",id);
        if (conversation!=null) details.put("conversationId",conversation);
        if (lead!=null) {
            details.put("leadId",lead);
            db.update("""
                insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
                values(?,?,'MESSAGING_PREFERENCE_CHANGED',?,?,jsonb_strip_nulls(jsonb_build_object(
                    'id',?::uuid,'preference',?::text,'scope',?::text,'source',?::text,'channel',?::text,
                    'conversationId',?::uuid,'evidenceAt',?::timestamptz)))
                """,wid,lead,a.user().id(),a.user().name(),id,preference,scope,source,channel,conversation,at);
        }
        iam.audit(wid,a.user().id(),"MESSAGING_PREFERENCE_CHANGED","contact",contact,details,null);
        return details;
    }
}
