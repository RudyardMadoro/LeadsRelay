package com.leadsrelay.iam;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Common service selection and review queue for inbox-based intake. */
@Service
class InboundLeads {
    private final JdbcTemplate db;
    private final LeadService leads;

    InboundLeads(JdbcTemplate db, LeadService leads) {
        this.db=db;
        this.leads=leads;
    }

    UUID defaultService(UUID wid) {
        return db.query("select id from workspace_service where workspace_id=? and active order by created_at,id limit 1",
                (r,n)->r.getObject(1,UUID.class),wid).stream().findFirst().orElseGet(()->
            db.queryForObject("""
                insert into workspace_service(workspace_id,name) values(?,'Inbound enquiries')
                on conflict(workspace_id,lower(name)) where active do update set name=workspace_service.name
                returning id
                """,UUID.class,wid));
    }

    void review(UUID wid,UUID conversation,UUID message,UUID contact,String type,String reason,List<UUID> candidates) {
        db.update("""
            insert into inbound_review_item(workspace_id,conversation_id,message_id,contact_id,review_type,reason,candidate_contact_ids)
            values(?,?,?,?,?,?,?) on conflict(message_id) do nothing
            """,wid,conversation,message,contact,type,reason,candidates.toArray(UUID[]::new));
    }

    UUID messenger(UUID wid,UUID contact,UUID service,String title,String body,String page,JsonNode touch) {
        var input=new LeadService.Create(contact,null,service==null?defaultService(wid):service,
            Objects.requireNonNullElse(LeadService.blank(title),"Facebook Messenger enquiry"),body,
            touch.path("marketing_channel").asText(null),touch.path("campaign").asText(null));
        UUID lead=leads.insertOpportunity(wid,contact,input,"META",null);
        db.update("""
            update lead set intake_channel='FACEBOOK_MESSENGER',intake_asset_id=?,first_touch=?::jsonb,
                unassigned_reason='Inbound Messenger enquiry awaiting assignment' where workspace_id=? and id=?
            """,page,touch.toString(),wid,lead);
        db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details)
            values(?,?,'LEAD_CREATED','Integration',jsonb_build_object('stage','NEW','intakeSource','META','channel','FACEBOOK_MESSENGER'))
            """,wid,lead);
        return lead;
    }
}
