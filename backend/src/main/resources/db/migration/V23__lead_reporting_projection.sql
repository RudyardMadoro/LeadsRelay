-- Exactly one row per opportunity. Never join multi-valued messages, tasks or collaborators directly.
CREATE VIEW report_lead AS
 SELECT l.id,l.workspace_id,l.queue_team_id,l.created_at,l.closed_at,l.title,l.status::text AS status,
        l.stage_id,l.pipeline_id,l.service_id,l.outcome,l.loss_reason,
        coalesce(nullif(l.intake_channel,''),l.intake_source::text) AS channel,
        l.intake_source::text AS source,l.marketing_channel AS marketing,
        coalesce(nullif(l.campaign,''),l.first_touch->>'campaignName',l.first_touch->>'campaign','Unattributed') AS campaign,
        coalesce(l.first_touch->>'campaignId',l.first_touch->>'campaign_id','Unknown') AS campaign_id,
        coalesce(l.first_touch->>'adSetId',l.first_touch->>'adset_id','Unknown') AS ad_set,
        l.first_touch->>'adSetName' AS ad_set_name,
        coalesce(l.first_touch->>'adId',l.first_touch->>'ad_id',
            CASE WHEN l.first_touch->>'source_type'='ad' THEN l.first_touch->>'source_id' END,'Unknown') AS ad,
        l.first_touch->>'adName' AS ad_name,
        coalesce(l.first_touch->>'formName',l.first_touch->>'formId',
          (SELECT f.form_name FROM facebook_lead_submission f WHERE f.workspace_id=l.workspace_id
           AND f.lead_id=l.id AND l.intake_channel='FACEBOOK_LEAD_ADS' ORDER BY f.received_at,f.id LIMIT 1),'Unknown') AS form,
        st.name AS stage,st.display_order,sp.name AS pipeline,sv.name AS service,tm.name AS team,
        a.membership_id AS owner_id,m.name AS owner,a.started_at AS assigned,
        coalesce(a.entry_method,CASE WHEN a.id IS NULL THEN 'Unassigned' ELSE 'Unknown' END) AS method,
        CASE WHEN sale.id IS NOT NULL THEN sale.owner_id WHEN l.closed_at IS NOT NULL THEN (
            SELECT h.membership_id FROM lead_assignment h WHERE h.workspace_id=l.workspace_id AND h.lead_id=l.id
            AND h.assignment_role='PRIMARY' AND h.started_at<=l.closed_at AND (h.ended_at>l.closed_at OR h.ended_at IS NULL)
            AND NOT EXISTS(SELECT 1 FROM lead_activity x WHERE x.workspace_id=l.workspace_id AND x.lead_id=l.id
              AND x.event_type='COLLABORATOR_ADDED' AND x.details->>'membershipId'=h.membership_id::text
              AND x.occurred_at=h.started_at)
            ORDER BY h.started_at DESC LIMIT 1) END AS credit,
        sale.original_id,sale.deal,sale.currency,sale.decision,sale.reference,
        CASE WHEN l.outcome='WON' AND l.closed_at>=l.created_at THEN extract(epoch FROM l.closed_at-l.created_at)/3600 END AS win_hours,
        CASE WHEN hist.last_stage=l.stage_id::text THEN hist.entry
             WHEN hist.entry IS NULL AND l.status='NEW' THEN l.created_at END AS entered,
        hist.latest,hist.contacted OR l.status='CONTACTED' OR resp.samples>0 AS contacted,
        hist.qualified OR l.status='QUALIFIED' AS qualified,
        resp.waiting,resp.elapsed,resp.samples,resp.response_seconds,
        CASE WHEN l.intake_source='MANUAL' THEN (
          SELECT extract(epoch FROM min(s.provider_accepted_at)-l.created_at)
          FROM outbound_send s WHERE s.workspace_id=l.workspace_id AND s.lead_id=l.id
          AND s.state IN ('ACCEPTED','SENT','DELIVERED','READ') AND s.provider_accepted_at>=l.created_at
        ) END AS contact_seconds,
        (SELECT min(t.due_at) FROM follow_up_task t WHERE t.workspace_id=l.workspace_id AND t.lead_id=l.id AND t.status='OPEN') AS follow_up
 FROM lead l JOIN workspace_service sv ON sv.workspace_id=l.workspace_id AND sv.id=l.service_id
 JOIN pipeline_stage st ON st.workspace_id=l.workspace_id AND st.id=l.stage_id
 JOIN sales_pipeline sp ON sp.workspace_id=l.workspace_id AND sp.id=l.pipeline_id
 LEFT JOIN team tm ON tm.workspace_id=l.workspace_id AND tm.id=l.queue_team_id
 LEFT JOIN lead_assignment a ON a.workspace_id=l.workspace_id AND a.lead_id=l.id AND a.assignment_role='PRIMARY' AND a.ended_at IS NULL
 LEFT JOIN report_member m ON m.workspace_id=l.workspace_id AND m.id=a.membership_id
 LEFT JOIN LATERAL (SELECT * FROM sale_event e WHERE e.workspace_id=l.workspace_id AND e.lead_id=l.id
   AND e.occurred_at=l.closed_at AND e.outcome=l.outcome ORDER BY lead_version DESC LIMIT 1) sale ON true
 LEFT JOIN LATERAL (
   SELECT max(occurred_at) FILTER(WHERE event_type IN ('LEAD_CREATED','CUSTOMER_MESSAGE_RECEIVED','STAGE_CHANGED','LEAD_WON',
     'LEAD_LOST','LEAD_REOPENED','INTERNAL_NOTE_ADDED','TASK_COMPLETED','FACEBOOK_FORM_SUBMITTED') OR event_type::text LIKE '%SENT%') AS latest,
    bool_or(details->>'newStage'='QUALIFIED') AS qualified,bool_or(details->>'newStage'='CONTACTED') AS contacted,
    max(occurred_at) FILTER(WHERE event_type IN ('STAGE_CHANGED','LEAD_REOPENED','LEAD_WON','LEAD_LOST')) AS entry,
    (array_agg(details->>'newStageId' ORDER BY occurred_at DESC,id DESC)
     FILTER(WHERE event_type IN ('STAGE_CHANGED','LEAD_REOPENED','LEAD_WON','LEAD_LOST')))[1] AS last_stage
   FROM lead_activity h WHERE h.workspace_id=l.workspace_id AND h.lead_id=l.id
 ) hist ON true
 LEFT JOIN LATERAL (
   SELECT bool_or(seconds IS NULL) AS waiting,sum(seconds) AS elapsed,count(seconds) AS samples,avg(seconds) AS response_seconds
   FROM report_response r WHERE r.workspace_id=l.workspace_id AND r.lead_id=l.id
 ) resp ON true;
