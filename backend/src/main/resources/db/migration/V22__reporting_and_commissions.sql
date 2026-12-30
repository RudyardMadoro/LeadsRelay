ALTER TABLE workspace
 ADD COLUMN commissions_enabled boolean NOT NULL DEFAULT false,
 ADD COLUMN show_own_commission boolean NOT NULL DEFAULT true,
 ADD COLUMN show_leaderboard boolean NOT NULL DEFAULT false,
 ADD COLUMN min_sample integer NOT NULL DEFAULT 10 CHECK(min_sample>0),
 ADD COLUMN sla_minutes integer NOT NULL DEFAULT 60 CHECK(sla_minutes>0),
 ADD COLUMN stale_hours integer NOT NULL DEFAULT 168 CHECK(stale_hours>0),
 ADD COLUMN age_hours integer[] NOT NULL DEFAULT '{24,96,192,360,744}',
 ADD COLUMN report_version bigint NOT NULL DEFAULT 0;

-- Preserve evidence before later assignment edits change reason or stage.
ALTER TABLE lead_assignment ADD COLUMN entry_reason text, ADD COLUMN entry_stage text,
 ADD COLUMN entry_tasks integer, ADD COLUMN entry_method text;
CREATE FUNCTION capture_assignment_context() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 NEW.entry_reason := NEW.reason;
 SELECT s.name INTO NEW.entry_stage FROM lead l JOIN pipeline_stage s ON s.workspace_id=l.workspace_id AND s.id=l.stage_id
 WHERE l.workspace_id=NEW.workspace_id AND l.id=NEW.lead_id;
 SELECT count(*) INTO NEW.entry_tasks FROM follow_up_task t
 WHERE t.workspace_id=NEW.workspace_id AND t.lead_id=NEW.lead_id AND t.status='OPEN';
 NEW.entry_method := coalesce(NEW.entry_method,CASE WHEN NEW.assigned_by IS NULL THEN 'AUTOMATIC' ELSE 'MANUAL' END);
 RETURN NEW;
END $$;
CREATE TRIGGER assignment_context BEFORE INSERT ON lead_assignment FOR EACH ROW EXECUTE FUNCTION capture_assignment_context();

CREATE TABLE sale_event (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id uuid NOT NULL, lead_id uuid NOT NULL,
 lead_version bigint NOT NULL, outcome text NOT NULL CHECK(outcome IN ('WON','LOST')),
 occurred_at timestamptz NOT NULL, owner_id uuid, original_id uuid, actor_id uuid REFERENCES app_user(id),
 team_id uuid, service_id uuid NOT NULL, pipeline_id uuid NOT NULL, collaborators uuid[] NOT NULL,
 deal numeric(23,4), currency varchar(3), closer_id uuid, reference text, notes text, override_reason text,
 allocations jsonb, decision text NOT NULL,
 UNIQUE(workspace_id,id), UNIQUE(workspace_id,lead_id,lead_version),
 FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
 FOREIGN KEY(workspace_id,owner_id) REFERENCES workspace_membership(workspace_id,id),
 FOREIGN KEY(workspace_id,original_id) REFERENCES workspace_membership(workspace_id,id),
 FOREIGN KEY(workspace_id,closer_id) REFERENCES workspace_membership(workspace_id,id),
 FOREIGN KEY(workspace_id,team_id) REFERENCES team(workspace_id,id),
 FOREIGN KEY(workspace_id,service_id) REFERENCES workspace_service(workspace_id,id),
 FOREIGN KEY(workspace_id,pipeline_id) REFERENCES sales_pipeline(workspace_id,id),
 CHECK(deal IS NULL OR (currency IS NOT NULL AND deal>=0))
);
CREATE TRIGGER immutable_sale BEFORE UPDATE OR DELETE ON sale_event FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();

CREATE TABLE commission_plan (
 workspace_id uuid NOT NULL REFERENCES workspace(id), id uuid NOT NULL, version integer NOT NULL,
 name text NOT NULL, active boolean NOT NULL, starts date NOT NULL, ends date,
 rules jsonb NOT NULL, created_by uuid NOT NULL REFERENCES app_user(id), created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(workspace_id,id,version), CHECK(ends IS NULL OR ends>=starts)
);
CREATE TRIGGER immutable_plan BEFORE UPDATE OR DELETE ON commission_plan FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();

CREATE TABLE commission_entry (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id uuid NOT NULL,
 sale_id uuid NOT NULL, plan_id uuid NOT NULL, plan_version integer NOT NULL,
 rep_id uuid NOT NULL, earned_at timestamptz NOT NULL, period_start date NOT NULL,
 currency varchar(3) NOT NULL, rate numeric(23,6) NOT NULL, allocation numeric(9,6) NOT NULL,
 amount numeric(23,4) NOT NULL, calculation text NOT NULL,
 status text NOT NULL CHECK(status IN ('PENDING','APPROVED','REJECTED','PAID','REVERSED')),
 approved_by uuid REFERENCES app_user(id), approved_at timestamptz,
 payment_ref text, paid_on date, parent_id uuid, reason text, operation_id uuid NOT NULL,
 reversed_at timestamptz, version bigint NOT NULL DEFAULT 0,
 UNIQUE(workspace_id,id), UNIQUE(workspace_id,operation_id,rep_id),
 FOREIGN KEY(workspace_id,parent_id) REFERENCES commission_entry(workspace_id,id),
 FOREIGN KEY(workspace_id,sale_id) REFERENCES sale_event(workspace_id,id),
 FOREIGN KEY(workspace_id,rep_id) REFERENCES workspace_membership(workspace_id,id),
 FOREIGN KEY(workspace_id,plan_id,plan_version) REFERENCES commission_plan(workspace_id,id,version),
 CHECK(allocation>0 AND allocation<=100), CHECK(parent_id IS NOT NULL OR amount>=0),
 CHECK(status<>'PAID' OR (paid_on IS NOT NULL AND payment_ref IS NOT NULL))
);
CREATE UNIQUE INDEX uq_sale_rep ON commission_entry(workspace_id,sale_id,rep_id) WHERE parent_id IS NULL;
CREATE INDEX ix_commission_tiers ON commission_entry(workspace_id,plan_id,period_start,rep_id) WHERE parent_id IS NULL;
CREATE INDEX ix_commission_rep ON commission_entry(workspace_id,rep_id,earned_at);
CREATE INDEX ix_commission_status ON commission_entry(workspace_id,status,earned_at);
CREATE TABLE commission_history (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, workspace_id uuid NOT NULL, entry_id uuid NOT NULL,
 actor_id uuid REFERENCES app_user(id), action text NOT NULL, reason text, recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(workspace_id,entry_id) REFERENCES commission_entry(workspace_id,id)
);
CREATE TRIGGER immutable_commission_history BEFORE UPDATE OR DELETE ON commission_history FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();
CREATE INDEX ix_commission_history ON commission_history(workspace_id,entry_id,id);

CREATE TABLE report_export (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id uuid NOT NULL REFERENCES workspace(id),
 actor_id uuid NOT NULL REFERENCES app_user(id), report text NOT NULL, filters jsonb NOT NULL,
 started_at timestamptz NOT NULL DEFAULT clock_timestamp(), completed_at timestamptz,
 records bigint NOT NULL DEFAULT 0, status text NOT NULL DEFAULT 'STARTED'
);
CREATE INDEX ix_lead_channel ON lead(workspace_id,intake_channel,created_at);
CREATE INDEX ix_lead_closed ON lead(workspace_id,closed_at) WHERE closed_at IS NOT NULL;
CREATE INDEX ix_sale_period ON sale_event(workspace_id,occurred_at,owner_id);
CREATE INDEX ix_assignment_period ON lead_assignment(workspace_id,started_at,membership_id);
CREATE INDEX ix_assignment_lead_history ON lead_assignment(workspace_id,lead_id,started_at);
CREATE INDEX ix_follow_up_due ON follow_up_task(workspace_id,due_at,status);
CREATE INDEX ix_send_response ON outbound_send(workspace_id,lead_id,conversation_id,provider_accepted_at);
CREATE INDEX ix_inbound_response ON conversation_message(workspace_id,lead_id,conversation_id,provider_occurred_at) WHERE direction='INBOUND';
CREATE INDEX ix_fb_lead_form ON facebook_lead_submission(workspace_id,lead_id,received_at);

CREATE VIEW report_member AS
 SELECT m.workspace_id,m.id,u.display_name AS name FROM workspace_membership m JOIN app_user u ON u.id=m.user_id;

-- A thread can be re-linked. Only messages linked to the same opportunity qualify.
CREATE VIEW report_response AS
 SELECT i.*, c.channel AS medium, o.rep_membership_id AS responder, o.provider_accepted_at AS responded,
 extract(epoch FROM o.provider_accepted_at-i.received) AS seconds
 FROM (SELECT workspace_id,lead_id,conversation_id,min(provider_occurred_at) AS received
       FROM conversation_message WHERE direction='INBOUND' AND lead_id IS NOT NULL
       AND upper(content_type) NOT IN ('SYSTEM','BOT','STATUS','REACTION','INTERNAL','ECHO')
       GROUP BY workspace_id,lead_id,conversation_id) i
 JOIN conversation c ON c.workspace_id=i.workspace_id AND c.id=i.conversation_id
 LEFT JOIN LATERAL (
   SELECT s.rep_membership_id,s.provider_accepted_at FROM outbound_send s
   WHERE s.workspace_id=i.workspace_id AND s.lead_id=i.lead_id AND s.conversation_id=i.conversation_id
   AND s.state IN ('ACCEPTED','SENT','DELIVERED','READ') AND s.provider_accepted_at>=i.received
   AND s.created_at>=i.received ORDER BY s.provider_accepted_at,s.id LIMIT 1
 ) o ON true;

-- Reconstruct stable IDs only. Unknown transitions break the duration chain.
CREATE VIEW report_stage_visit AS
 WITH events AS NOT MATERIALIZED (
   SELECT workspace_id,lead_id,occurred_at,id,details->>'newStageId' AS stage_key,
          details->>'previousStageId' AS prior_key
   FROM lead_activity WHERE event_type IN ('STAGE_CHANGED','LEAD_REOPENED','LEAD_WON','LEAD_LOST')
 ), visits AS (
   SELECT workspace_id,lead_id,occurred_at AS entered,stage_key,id,1 AS step FROM events
   UNION ALL
   SELECT l.workspace_id,l.id,l.created_at,
    CASE WHEN e.id IS NULL AND l.status='NEW' THEN l.stage_id::text ELSE e.prior_key END,l.id,0
   FROM lead l LEFT JOIN LATERAL (SELECT prior_key,id FROM events e WHERE e.workspace_id=l.workspace_id
     AND e.lead_id=l.id ORDER BY occurred_at,id LIMIT 1) e ON true
 )
 SELECT v.workspace_id,v.lead_id,entered,stage_key,
 lead(entered) OVER (PARTITION BY workspace_id,lead_id ORDER BY entered,step,id) AS exited FROM visits v;

CREATE VIEW report_assignment AS
 SELECT a.*,p.membership_id AS previous_id,p.started_at AS previous_since,
 CASE WHEN a.assignment_role='COLLABORATOR' THEN 'Collaborator'
      WHEN p.id IS NOT NULL THEN 'Transfer' ELSE 'Assignment' END AS kind,
 coalesce(a.entry_method,'Unknown') AS method
 FROM lead_assignment a LEFT JOIN LATERAL (
   SELECT id,membership_id,started_at FROM lead_assignment p
   WHERE p.workspace_id=a.workspace_id AND p.lead_id=a.lead_id AND p.assignment_role='PRIMARY'
   AND p.ended_at=a.started_at AND p.membership_id<>a.membership_id AND a.assignment_role='PRIMARY'
   ORDER BY started_at DESC,id LIMIT 1
 ) p ON true;
