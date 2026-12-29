-- Existing workspaces keep their current intake and claim behaviour.
ALTER TABLE workspace
    ADD COLUMN currency CHAR(3) NOT NULL DEFAULT 'USD',
    ADD COLUMN automatic_routing BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN manual_claiming BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN intake_team_id UUID,
    ADD COLUMN fallback_team_id UUID,
    ADD COLUMN reopen_policy TEXT NOT NULL DEFAULT 'REVIEW'
        CHECK (reopen_policy IN ('REVIEW','REOPEN','KEEP_CLOSED')),
    ADD COLUMN enabled_channels TEXT[] NOT NULL DEFAULT ARRAY['WHATSAPP','FACEBOOK_MESSENGER','FACEBOOK_LEAD_ADS','INSTAGRAM'],
    ADD COLUMN settings_version BIGINT NOT NULL DEFAULT 0,
    ADD FOREIGN KEY (id,intake_team_id) REFERENCES team(workspace_id,id),
    ADD FOREIGN KEY (id,fallback_team_id) REFERENCES team(workspace_id,id);

ALTER TABLE workspace_membership
    ADD COLUMN routing_paused BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN unavailable_until TIMESTAMPTZ,
    ADD COLUMN routing_pause_reason VARCHAR(500),
    ADD COLUMN availability_version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE workspace_service
    ADD COLUMN description VARCHAR(2000),
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

CREATE TABLE service_team (
    workspace_id UUID NOT NULL, service_id UUID NOT NULL, team_id UUID NOT NULL,
    PRIMARY KEY(workspace_id, service_id, team_id),
    FOREIGN KEY(workspace_id,service_id) REFERENCES workspace_service(workspace_id,id),
    FOREIGN KEY(workspace_id,team_id) REFERENCES team(workspace_id,id)
);
CREATE TABLE service_member (
    workspace_id UUID NOT NULL, service_id UUID NOT NULL, membership_id UUID NOT NULL,
    PRIMARY KEY(workspace_id, service_id, membership_id),
    FOREIGN KEY(workspace_id,service_id) REFERENCES workspace_service(workspace_id,id),
    FOREIGN KEY(workspace_id,membership_id) REFERENCES workspace_membership(workspace_id,id)
);

-- Routable service members are the union of the named reps and active team rosters.
-- An unrestricted service is available to all active sales staff.
CREATE FUNCTION sales_eligible(wid UUID, service UUID, member UUID) RETURNS BOOLEAN
LANGUAGE sql STABLE AS $$
  SELECT EXISTS (
    SELECT FROM workspace_membership m JOIN workspace_service s ON s.workspace_id=m.workspace_id
    WHERE m.workspace_id=wid AND m.id=member AND s.id=service AND m.status='ACTIVE'
      AND m.role IN ('SALES_REPRESENTATIVE','SALES_MANAGER')
      AND (
        (NOT EXISTS (SELECT FROM service_member WHERE workspace_id=wid AND service_id=service)
         AND NOT EXISTS (SELECT FROM service_team WHERE workspace_id=wid AND service_id=service))
        OR EXISTS (SELECT FROM service_member WHERE workspace_id=wid AND service_id=service AND membership_id=member)
        OR EXISTS (SELECT FROM service_team st JOIN team_member tm USING(workspace_id,team_id)
            JOIN team t ON t.workspace_id=st.workspace_id AND t.id=st.team_id
            WHERE st.workspace_id=wid AND st.service_id=service AND tm.membership_id=member AND t.archived_at IS NULL)
      )
  )
$$;

CREATE TABLE escalation_policy (
    workspace_id UUID NOT NULL REFERENCES workspace(id), id UUID NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('UNASSIGNED','FIRST_RESPONSE')),
    minutes INTEGER NOT NULL CHECK (minutes BETWEEN 1 AND 525600),
    recipient TEXT NOT NULL CHECK (recipient IN ('OWNER','MANAGERS','MEMBER')),
    team_id UUID, member_id UUID, enabled BOOLEAN NOT NULL, revision BIGINT NOT NULL,
    PRIMARY KEY(workspace_id, id),
    FOREIGN KEY(workspace_id,team_id) REFERENCES team(workspace_id,id),
    FOREIGN KEY(workspace_id,member_id) REFERENCES workspace_membership(workspace_id,id),
    CHECK ((recipient='MEMBER') = (member_id IS NOT NULL)),
    CHECK (kind <> 'UNASSIGNED' OR recipient <> 'OWNER')
);

ALTER TYPE reminder_trigger ADD VALUE 'LEAD_ASSIGNED';
ALTER TYPE reminder_trigger ADD VALUE 'UNASSIGNED';
ALTER TYPE reminder_trigger ADD VALUE 'FIRST_RESPONSE';
ALTER TABLE in_app_reminder ALTER COLUMN task_id DROP NOT NULL,
    ADD COLUMN lead_id UUID,
    ADD COLUMN alert_key TEXT,
    ADD FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
    ADD CHECK ((task_id IS NOT NULL AND lead_id IS NULL AND alert_key IS NULL)
            OR (task_id IS NULL AND lead_id IS NOT NULL AND alert_key IS NOT NULL));
CREATE UNIQUE INDEX uq_lead_reminder ON in_app_reminder(workspace_id, lead_id, recipient_membership_id, alert_key)
    WHERE lead_id IS NOT NULL;
CREATE INDEX ix_lead_response ON outbound_send(workspace_id,lead_id) WHERE provider_accepted_at IS NOT NULL;
CREATE INDEX ix_lead_inbound_time ON conversation_message(workspace_id,lead_id,received_at) WHERE direction='INBOUND';
CREATE INDEX ix_config_history ON audit_event(workspace_id,occurred_at DESC) WHERE action='CONFIGURATION_CHANGED';
