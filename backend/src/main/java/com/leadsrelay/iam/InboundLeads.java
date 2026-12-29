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

    private final PipelineService pipelines;
    private final RoutingService routing;

    InboundLeads(JdbcTemplate db, LeadService leads, PipelineService pipelines, RoutingService routing) {
        this.pipelines=pipelines;
        this.routing=routing;
        this.db=db;
        this.leads=leads;
    }

    void finish(UUID wid, UUID lead, String correlation) {
        pipelines.finishInbound(wid,lead);
        routing.intake(wid,lead,correlation);
    }

    boolean reviewClosed(UUID wid, UUID lead) {
        return "REVIEW".equals(pipelines.inboundMessage(wid,lead));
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

    UUID directMessage(UUID wid,UUID contact,UUID service,String title,String body,String asset,JsonNode touch,String provider) {
        boolean instagram=InstagramWebhookService.PROVIDER.equals(provider);
        String channel=instagram?"Instagram":"Facebook Messenger";
        // Instagram messages can be unsent. Keep their content exclusively on the message.
        if (instagram) body=null;
        var input=new LeadService.Create(contact,null,service==null?defaultService(wid):service,
            Objects.requireNonNullElse(LeadService.blank(title),channel+" enquiry"),body,
            touch.path("marketing_channel").asText(null),touch.path("campaign").asText(null));
        UUID lead=leads.insertOpportunity(wid,contact,input,"META",null);
        db.update("""
            update lead set intake_channel=?,intake_asset_id=?,first_touch=?::jsonb,
                unassigned_reason=? where workspace_id=? and id=?
            """,provider,asset,touch.toString(),"Inbound "+(instagram?"Instagram":"Messenger")+" enquiry awaiting assignment",wid,lead);
        db.update("""
            insert into lead_activity(workspace_id,lead_id,event_type,actor_label,details)
            values(?,?,'LEAD_CREATED','Integration',jsonb_build_object('stage','NEW','intakeSource','META','channel',?::text))
            """,wid,lead,provider);
        finish(wid,lead,lead.toString());
        return lead;
    }
}
