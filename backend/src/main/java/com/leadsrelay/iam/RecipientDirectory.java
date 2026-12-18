package com.leadsrelay.iam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RecipientDirectory {
    private final JdbcTemplate db;
    private final IamService iam;
    private final LeadAccessPolicy policy;

    RecipientDirectory(JdbcTemplate db, IamService iam, LeadAccessPolicy policy) {
        this.db = db;
        this.iam = iam;
        this.policy = policy;
    }

    record Recipient(UUID contactId, UUID leadId, String name, String companyName, String phone, String title,
                     String service, String stage, String owner, boolean hasConversation) {
        Recipient withPhone(String selected) {
            return new Recipient(contactId,leadId,name,companyName,selected,title,service,stage,owner,hasConversation);
        }
    }
    record Selection(Recipient recipient, List<String> phones, RecipientPhone phone) {}

    IamService.Access access(String token, UUID wid) {
        var a = iam.require(token, wid, "VIEW_SALES_DATA");
        if ("REPORTING_VIEWER".equals(a.role())) throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
            "You do not have permission to initiate conversations.");
        return a;
    }

    private String from(IamService.Access a) {
        // Filter real opportunities before pagination. A contact without any
        // opportunity can only be returned under the existing contact policy.
        return """
            from contact c
            left join lead l on l.workspace_id=c.workspace_id and l.contact_id=c.id
            left join workspace_service s on s.workspace_id=l.workspace_id and s.id=l.service_id
            left join lead_assignment la on la.workspace_id=l.workspace_id and la.lead_id=l.id
                and la.assignment_role='PRIMARY' and la.ended_at is null
            left join workspace_membership wm on wm.workspace_id=la.workspace_id and wm.id=la.membership_id
            left join app_user u on u.id=wm.user_id
            where c.workspace_id=? and ((l.id is not null and (%s)) or (l.id is null and (%s)))
            """.formatted(policy.leadPredicate(a,"l"), policy.contactPredicate(a,"c"));
    }

    private List<Recipient> rows(IamService.Access a, String suffix, Object... args) {
        return db.query("""
            select c.id,l.id,c.display_name,c.company_name,c.phone,l.title,s.name,l.status::text,u.display_name,
                exists(select 1 from conversation t where t.workspace_id=c.workspace_id and t.contact_id=c.id
                    and t.lead_id is not distinct from l.id and (%s))
            """.formatted(policy.conversationPredicate(a,"t")) + from(a) + suffix,
            (r,n) -> new Recipient(r.getObject(1,UUID.class), r.getObject(2,UUID.class), r.getString(3), r.getString(4),
                r.getString(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),r.getBoolean(10)), args);
    }

    Map<String,Object> search(IamService.Access a, String search, UUID contactId, int page, int size) {
        int limit = Math.clamp(size,1,50), index = Math.max(page,0);
        String q = Objects.toString(search,"").strip();
        String digits = q.matches("[+0-9() .-]+") ? q.replaceAll("\\D","") : "";
        String filter = """
            and (?::uuid is null or c.id=?)
            and (strpos(lower(concat_ws(' ',c.display_name,l.title,c.company_name,c.email,c.phone,s.name)),lower(?))>0
              or (?<>'' and (strpos(c.normalized_phone,?)>0 or exists(
                select 1 from contact_channel_identity ci join integration_connection ic
                  on ic.workspace_id=ci.workspace_id and ic.id=ci.connection_id
                where ci.workspace_id=c.workspace_id and ci.contact_id=c.id and ic.provider='WHATSAPP_CLOUD'
                  and ci.verified and ci.confirmation_source<>'REPLACED_NUMBER' and strpos(ci.external_participant_id,?)>0))))
            """;
        Object[] args = {a.workspaceId(),contactId,contactId,q,digits,digits,digits};
        long total = db.queryForObject("select count(*) " + from(a) + filter, Long.class, args);
        Object[] paged = Arrays.copyOf(args,args.length+2);
        paged[args.length] = limit;
        paged[args.length+1] = (long)index * limit;
        var items = rows(a,filter+" order by lower(c.display_name),c.id,l.updated_at desc,l.id limit ? offset ?",paged);
        return Map.of("items",items,"page",index,"size",limit,"total",total);
    }

    Selection select(IamService.Access a, UUID lead, UUID contact, String requested, String country, boolean lock) {
        if (lead==null && contact==null) throw bad("Select a lead or contact.");
        var matches = rows(a," and (?::uuid is null or l.id=?) and (?::uuid is null or c.id=?) limit 2",
            a.workspaceId(),lead,lead,contact,contact);
        if (matches.isEmpty()) throw hidden();
        if (matches.size()>1) throw bad("Select the relevant opportunity for this contact.");
        Recipient item = matches.getFirst();
        var profile = db.queryForMap("""
            select c.phone,coalesce(c.country_code,c.country) as country_code,w.default_country_code from contact c join workspace w on w.id=c.workspace_id
            where c.workspace_id=? and c.id=?
            """ + (lock ? " for update of c" : ""),a.workspaceId(),item.contactId());
        String primary = (String)profile.get("phone");
        String contactCountry = (String)profile.get("country_code"), workspaceCountry = (String)profile.get("default_country_code");
        var verified = db.queryForList("""
            select distinct '+' || ci.external_participant_id from contact_channel_identity ci
            join integration_connection ic on ic.workspace_id=ci.workspace_id and ic.id=ci.connection_id
            where ci.workspace_id=? and ci.contact_id=? and ci.verified and ci.confirmation_source<>'REPLACED_NUMBER'
                and ic.provider='WHATSAPP_CLOUD' and ci.external_participant_id ~ '^[0-9]{7,15}$' order by 1
            """,String.class,a.workspaceId(),item.contactId());
        // Provider-captured contacts may store a bare international wa_id.
        if (primary!=null && verified.contains("+"+primary)) primary="+"+primary;
        var phones = new LinkedHashSet<String>();
        if (primary!=null) phones.add(primary);
        var normalized = RecipientPhone.resolve(primary,contactCountry,workspaceCountry,country);
        for (String other : verified) if (!other.equals(normalized.normalizedPhone())) phones.add(other);
        String selected = LeadService.blank(requested);
        if (selected!=null && selected.equals(profile.get("phone"))) selected=primary;
        if (selected!=null && verified.contains(selected)) phones.add(selected);
        if (selected!=null && !phones.contains(selected)) throw bad("The contact's phone number changed. Refresh the recipient.");
        if (selected==null && !phones.isEmpty()) selected=phones.getFirst();
        return new Selection(item.withPhone(selected),List.copyOf(phones),
            RecipientPhone.resolve(selected,contactCountry,workspaceCountry,country));
    }

    @Transactional
    Map<String,String> editPhone(IamService.Access a, UUID contact, String raw, String country) {
        if (!policy.canAccessContact(a,contact)) throw hidden();
        var old = db.queryForMap("""
            select c.phone,coalesce(c.country_code,c.country) as country_code,w.default_country_code from contact c join workspace w on w.id=c.workspace_id
            where c.workspace_id=? and c.id=? for update of c
            """,a.workspaceId(),contact);
        String workspaceCountry=(String)old.get("default_country_code");
        var next = RecipientPhone.resolve(raw,country,workspaceCountry,null);
        String participant = next.participant();
        String previous = (String)old.get("phone");
        var prior = RecipientPhone.resolve(previous,(String)old.get("country_code"),workspaceCountry,null);
        String priorDigits=prior.error()==null ? prior.participant() : LeadService.phone(previous);
        if (priorDigits!=null && !participant.equals(priorDigits)) {
            // Keep old inbound routing and history while stopping pending sends to the replaced number.
            db.update("""
                update contact_channel_identity ci set confirmation_source='REPLACED_NUMBER'
                from integration_connection ic where ci.connection_id=ic.id and ci.workspace_id=ic.workspace_id
                and ic.provider='WHATSAPP_CLOUD' and ci.workspace_id=? and ci.contact_id=? and ci.external_participant_id=?
                """,a.workspaceId(),contact,priorDigits);
        }
        db.update("update contact set phone=?,normalized_phone=?,country_code=?,updated_at=current_timestamp where workspace_id=? and id=?",
            next.normalizedPhone(),next.normalizedPhone(),next.countryCode(),a.workspaceId(),contact);
        iam.audit(a.workspaceId(),a.user().id(),"CONTACT_PHONE_CHANGED","contact",contact,Map.of("channel","WHATSAPP"),null);
        return Map.of("phone",next.normalizedPhone());
    }

    static ApiException hidden() {
        return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","The recipient is unavailable or you do not have access.");
    }
    static ApiException bad(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST,"VALIDATION_FAILED",message);
    }
}
