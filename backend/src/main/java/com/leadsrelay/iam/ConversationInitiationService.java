package com.leadsrelay.iam;

import static com.leadsrelay.iam.RecipientDirectory.*;
import com.leadsrelay.iam.WhatsAppOutboundService.Context;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ConversationInitiationService {
    private final JdbcTemplate db;
    private final IamService iam;
    private final LeadAccessPolicy policy;
    private final RecipientDirectory recipients;
    private final MessagingConsentService consent;
    private final WhatsAppOutboundService outbound;

    ConversationInitiationService(JdbcTemplate db, IamService iam, LeadAccessPolicy policy, RecipientDirectory recipients,
                                  MessagingConsentService consent, WhatsAppOutboundService outbound) {
        this.db=db;
        this.iam=iam;
        this.policy=policy;
        this.recipients=recipients;
        this.consent=consent;
        this.outbound=outbound;
    }

    record Target(String channel, UUID leadId, UUID contactId, UUID connectionId, String phone, String countryCode,
                  boolean refreshTemplates) {}
    private record Asset(Context context, String displayName, boolean hasThread) {}
    private record Match(UUID id, String conflict) {}
    private static final String CONTACT_CONFLICT =
        "This number has a conflicting contact match. Ask a manager to review the identity before messaging.";
    private static final String LEAD_CONFLICT =
        "This thread is linked to another opportunity or needs review. Open it if available or ask a manager to review the link.";

    private Selection recipient(IamService.Access a, Target target, boolean lock) {
        if (!"WHATSAPP".equals(target.channel())) throw bad("Choose a supported messaging channel.");
        return recipients.select(a,target.leadId(),target.contactId(),target.phone(),target.countryCode(),lock);
    }

    Map<String,Object> resolve(IamService.Access a, Target target) {
        Selection selected=recipient(a,target,false);
        Recipient r=selected.recipient();
        RecipientPhone phone=selected.phone();
        String participant=phone.error()==null ? phone.participant() : null;
        var response=new LinkedHashMap<String,Object>();
        response.put("recipient",r);
        response.put("phones",selected.phones());
        response.put("countries",RecipientPhone.COUNTRIES);
        response.put("canEdit",true);
        response.put("canReconsent",a.permissions().contains("MANAGE_SALES"));
        response.put("fields",fields(a,r));
        if (phone.countryCode()!=null) response.put("countryCode",phone.countryCode());
        if (phone.error()!=null) response.put("phoneError",phone.error());
        else response.put("normalizedPhone",phone.normalizedPhone());
        String preference=participant==null ? null : consent.latest(r.contactId(),participant,"WHATSAPP_ALL");
        boolean utility="UTILITY_ONLY".equals(preference);
        response.put("consent",utility ? "OPT_IN" : Objects.requireNonNullElse(preference,"UNKNOWN"));
        if (utility || "OPT_IN".equals(preference)) response.put("purpose",utility ? "WHATSAPP_UTILITY" : "WHATSAPP_ALL");
        response.put("marketingOptOut",participant!=null && "OPT_OUT".equals(consent.latest(r.contactId(),participant,"WHATSAPP_MARKETING")));

        List<Asset> assets=assets(a,r,participant);
        response.put("connections",assets.stream().map(asset -> {
            Context c=asset.context();
            boolean ready=outbound.healthy(c);
            return Map.of("id",c.connection(),"displayName",asset.displayName(),"number",c.businessNumber(),
                "status",ready ? "Connected" : outbound.connectionReason(c),"eligible",ready);
        }).toList());
        if (assets.isEmpty() && target.connectionId()==null) return response;
        Context c=connection(assets,target.connectionId());
        response.put("connectionId",c.connection());
        if (participant==null) return response;
        Match match=match(a,c,false);
        if (match.id()!=null) response.put("conversationId",match.id());
        if (match.conflict()!=null) {
            response.put("conflict",match.conflict());
            if (match.id()!=null && r.leadId()!=null && a.permissions().contains("MANAGE_SALES")) {
                var current=db.queryForMap("""
                    select t.lead_id,l.title,t.link_state,exists(select 1 from inbound_review_item i
                        where i.workspace_id=t.workspace_id and i.conversation_id=t.id and i.state='PENDING') as pending
                    from conversation t left join lead l on l.id=t.lead_id and l.workspace_id=t.workspace_id
                    where t.workspace_id=? and t.id=? and t.contact_id=? and (%s)
                    """.formatted(policy.conversationPredicate(a,"t")),a.workspaceId(),match.id(),r.contactId());
                if (Boolean.TRUE.equals(current.get("pending"))) response.put("reviewPending",true);
                else if (Set.of("CONTACT_ONLY","LINKED").contains(current.get("link_state"))
                    && !r.leadId().equals(current.get("lead_id"))) {
                    response.put("canLink",true);
                    response.put("currentLeadId",current.get("lead_id"));
                    response.put("currentTitle",current.get("title"));
                }
            }
        }
        else {
            Context context=match.id()==null ? c : outbound.context(a,match.id());
            response.put("eligibility",outbound.eligibility(a,context,target.refreshTemplates()));
        }
        return response;
    }

    private List<Asset> assets(IamService.Access a, Recipient r, String participant) {
        var assets=db.query("""
            select ic.id,ic.provider,ic.external_asset_id,ic.waba_id,ic.secret_ciphertext,ic.environment::text,ic.enabled,
                ic.verification_state,ic.webhook_subscribed,ic.test_ready,ic.production_ready,ic.business_display_number,ic.display_name,
                exists(select 1 from conversation c where c.workspace_id=ic.workspace_id and c.connection_id=ic.id
                    and c.external_thread_id=? and c.contact_id=? and c.lead_id is not distinct from ?::uuid) as has_thread
            from integration_connection ic where ic.workspace_id=? and ic.provider='WHATSAPP_CLOUD'
            order by ic.created_at,ic.id
            """,(rs,n)->new Asset(new Context(null,r.contactId(),r.leadId(),rs.getObject(1,UUID.class),participant,
                rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getBoolean(7),
                rs.getString(8),rs.getBoolean(9),rs.getBoolean(10),rs.getBoolean(11),
                Objects.requireNonNullElse(rs.getString(12),"Number unavailable"),null),rs.getString(13),rs.getBoolean(14)),
            participant,r.contactId(),r.leadId(),a.workspaceId());
        assets.sort(Comparator.comparing((Asset x) -> !outbound.healthy(x.context())).thenComparing(x -> !x.hasThread()));
        return assets;
    }

    private Context connection(List<Asset> assets, UUID id) {
        return assets.stream().map(Asset::context).filter(c->id==null || c.connection().equals(id)).findFirst()
            .orElseThrow(()->new ApiException(HttpStatus.FORBIDDEN,"INVALID_CONNECTION",
                "Choose an authorised WhatsApp sending number in this workspace."));
    }

    private Match match(IamService.Access a, Context c, boolean lock) {
        var identities=db.queryForList("""
            select contact_id,confirmation_source from contact_channel_identity
            where workspace_id=? and connection_id=? and external_participant_id=?
            """,a.workspaceId(),c.connection(),c.participant());
        if (!identities.isEmpty() && (!c.contact().equals(identities.getFirst().get("contact_id"))
            || "REPLACED_NUMBER".equals(identities.getFirst().get("confirmation_source"))))
            return new Match(null,CONTACT_CONFLICT);

        var threads=db.queryForList("""
            select t.id,t.contact_id,t.lead_id,t.link_state,t.external_participant_id,t.external_thread_id,
                (%s) as visible
            from conversation t where t.workspace_id=? and t.connection_id=? and t.channel='WHATSAPP'
                and (t.external_thread_id=? or t.external_participant_id=?)
            """.formatted(policy.conversationPredicate(a,"t")) + (lock ? " for update of t" : ""),
            a.workspaceId(),c.connection(),c.participant(),c.participant());
        if (!threads.isEmpty()) {
            var t=threads.getFirst();
            if (threads.size()!=1 || !c.contact().equals(t.get("contact_id"))
                || !c.participant().equals(t.get("external_participant_id")) || !c.participant().equals(t.get("external_thread_id")))
                return new Match(null,CONTACT_CONFLICT);
            if (!Boolean.TRUE.equals(t.get("visible"))) return new Match(null,LEAD_CONFLICT);
            boolean same=Objects.equals(c.lead(),t.get("lead_id"))
                && (c.lead()==null ? "CONTACT_ONLY" : "LINKED").equals(t.get("link_state"));
            return new Match((UUID)t.get("id"),same ? null : LEAD_CONFLICT);
        }
        if (identities.isEmpty() && duplicatePhone(a.workspaceId(),c.contact(),c.participant()))
            return new Match(null,CONTACT_CONFLICT);
        return new Match(null,null);
    }

    private boolean duplicatePhone(UUID wid, UUID contact, String participant) {
        // Check national spellings as well as E.164. Never return another
        // contact's details to a representative as part of this check.
        String tail=participant.substring(Math.max(0,participant.length()-7));
        return db.query("""
            select c.phone,coalesce(c.country_code,c.country),w.default_country_code from contact c join workspace w on w.id=c.workspace_id
            where c.workspace_id=? and c.id<>? and right(c.normalized_phone,7)=?
            """,(ResultSetExtractor<Boolean>)rs->{
                String region=RecipientPhone.resolve("+"+participant,null,null,null).countryCode();
                while (rs.next()) {
                    String raw=rs.getString(1);
                    if (participant.equals(LeadService.phone(raw)) || ("+"+participant).equals(
                        RecipientPhone.resolve(raw,rs.getString(2),rs.getString(3),region).normalizedPhone())) return true;
                }
                return false;
            },wid,contact,tail);
    }

    @Transactional
    Map<String,Object> initiate(String token, UUID wid, Target target, String normalizedPhone, UUID expectedConversation,
                                WhatsAppOutboundService.Reply reply) {
        var a=recipients.access(token,wid);
        if (target.contactId()==null || target.connectionId()==null) throw bad("Confirm the recipient and sending number.");
        Selection selected=recipient(a,target,true);
        String participant=selected.phone().participant();
        if (!selected.phone().normalizedPhone().equals(normalizedPhone))
            throw bad("The recipient number changed. Review the international number before sending.");
        Recipient r=selected.recipient();
        Context c=connection(assets(a,r,participant),target.connectionId());
        // Share the exact transaction lock with WhatsAppService.ingestMessage.
        // A webhook and an agent cannot independently create the same identity.
        lockIdentity(db,c.connection(),participant);
        Match match=match(a,c,true);
        if (match.conflict()!=null) throw conflict(match.conflict());
        UUID conversation=match.id();
        if (!Objects.equals(expectedConversation,conversation)) {
            boolean retry=conversation!=null && Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from outbound_send where workspace_id=? and conversation_id=?
                    and rep_membership_id=? and client_request_id=?)
                """,Boolean.class,wid,conversation,a.membershipId(),reply.requestId()));
            if (!retry) throw conflict("The conversation changed while you were composing. Refresh to review the existing thread.");
        }
        if (!outbound.healthy(c)) throw conflict(outbound.connectionReason(c));
        db.update("""
            insert into contact_channel_identity(workspace_id,connection_id,contact_id,external_participant_id,verified,
                confirmation_source,confirmed_by) values(?,?,?,?,false,'OUTBOUND_RECIPIENT',?)
            on conflict(connection_id,external_participant_id) do nothing
            """,wid,c.connection(),r.contactId(),participant,a.user().id());
        if (conversation==null) conversation=create(a,c,reply);
        if (selected.phone().countryCode()!=null && r.phone()!=null && !r.phone().startsWith("+"))
            db.update("update contact set country_code=? where workspace_id=? and id=? and country_code is null and phone=?",
                selected.phone().countryCode(),wid,r.contactId(),r.phone());
        // Eligibility, consent, parameters and the selected template are checked
        // inside queue. Any rejection rolls back identity, thread and activity.
        var send=outbound.queue(token,wid,conversation,reply);
        return Map.of("conversationId",conversation,"id",send.get("id"),"state",send.get("state"));
    }

    static void lockIdentity(JdbcTemplate db, UUID connection, String participant) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?::text || ':' || ?,0))",
            (ResultSetExtractor<Void>)rs->null,connection,participant);
    }

    private UUID create(IamService.Access a, Context c, WhatsAppOutboundService.Reply reply) {
        UUID conversation=UUID.randomUUID();
        db.update("""
            insert into conversation(id,workspace_id,connection_id,channel,external_thread_id,external_participant_id,
                contact_id,lead_id,link_state,initiated_by)
            values(?,?,?,'WHATSAPP',?,?,?,?,?,?)
            """,conversation,a.workspaceId(),c.connection(),c.participant(),c.participant(),c.contact(),c.lead(),
            c.lead()==null ? "CONTACT_ONLY" : "LINKED",a.user().id());
        var details=new LinkedHashMap<String,Object>();
        details.put("channel","WHATSAPP");
        details.put("connectionId",c.connection());
        details.put("contactId",c.contact());
        if (reply.templateName()!=null) details.put("templateName",reply.templateName());
        if (c.lead()!=null) {
            details.put("leadId",c.lead());
            db.update("""
                insert into lead_activity(workspace_id,lead_id,event_type,actor_user_id,actor_label,details)
                values(?,?,'CONVERSATION_INITIATED',?,?,jsonb_build_object('channel','WHATSAPP',
                    'conversationId',?::uuid,'connectionId',?::uuid,'templateName',?::text))
                """,a.workspaceId(),c.lead(),a.user().id(),a.user().name(),conversation,c.connection(),reply.templateName());
        }
        iam.audit(a.workspaceId(),a.user().id(),"CONVERSATION_INITIATED","conversation",conversation,details,null);
        return conversation;
    }

    private Map<String,String> fields(IamService.Access a, Recipient r) {
        var fields=new LinkedHashMap<String,String>();
        String first=db.queryForObject("select first_name from contact where workspace_id=? and id=?",String.class,a.workspaceId(),r.contactId());
        fields.put("first_name",Objects.requireNonNullElse(LeadService.blank(first),r.name().strip().split("\\s+",2)[0]));
        fields.put("full_name",r.name());
        if (r.companyName()!=null) fields.put("company_name",r.companyName());
        if (r.service()!=null) fields.put("service",r.service());
        fields.put("representative",a.user().name());
        fields.put("workspace_name",db.queryForObject("select name from workspace where id=?",String.class,a.workspaceId()));
        if (r.leadId()!=null) db.query("""
            select d.label,v.value #>> '{}' from lead_custom_field_value v
            join workspace_custom_field d on d.workspace_id=v.workspace_id and d.id=v.field_id
            where v.workspace_id=? and v.lead_id=? and not d.archived and jsonb_typeof(v.value) in ('string','number','boolean')
            order by d.label
            """,rs->{
                String key=rs.getString(1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+","_");
                fields.putIfAbsent(key,rs.getString(2));
            },a.workspaceId(),r.leadId());
        return fields;
    }

    private ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT,"CONVERSATION_CONFLICT",message);
    }
}
