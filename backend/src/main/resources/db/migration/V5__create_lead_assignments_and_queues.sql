ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'LEAD_CLAIMED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'OWNER_ASSIGNED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'OWNER_TRANSFERRED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'COLLABORATOR_ADDED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'COLLABORATOR_REMOVED';

CREATE TYPE lead_assignment_role AS ENUM ('PRIMARY', 'COLLABORATOR');

ALTER TABLE lead
    ADD COLUMN queue_team_id UUID,
    ADD COLUMN unassigned_reason VARCHAR(500) DEFAULT 'Manual intake awaiting assignment',
    ADD COLUMN unassigned_since TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN self_claim_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD CONSTRAINT fk_lead_queue_team FOREIGN KEY (workspace_id, queue_team_id)
        REFERENCES team(workspace_id, id);

-- Phase 3/4 did not capture routing outcomes. Preserve those leads and describe the
-- only fact known accurately instead of inventing an original routing failure.
UPDATE lead
SET unassigned_reason = 'Ownership was not captured before assignment tracking was enabled',
    unassigned_since = created_at;

CREATE TABLE lead_assignment (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL,
    lead_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    assignment_role lead_assignment_role NOT NULL,
    started_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ended_at TIMESTAMPTZ,
    assigned_by UUID REFERENCES app_user(id),
    ended_by UUID REFERENCES app_user(id),
    reason VARCHAR(1000),
    FOREIGN KEY (workspace_id, lead_id) REFERENCES lead(workspace_id, id),
    FOREIGN KEY (workspace_id, membership_id) REFERENCES workspace_membership(workspace_id, id),
    CONSTRAINT assignment_period_valid CHECK (ended_at IS NULL OR ended_at >= started_at)
);

CREATE UNIQUE INDEX uq_lead_active_assignee
    ON lead_assignment(workspace_id, lead_id, membership_id) WHERE ended_at IS NULL;
CREATE UNIQUE INDEX uq_lead_active_primary
    ON lead_assignment(workspace_id, lead_id) WHERE ended_at IS NULL AND assignment_role = 'PRIMARY';
CREATE INDEX ix_assignment_member_active
    ON lead_assignment(workspace_id, membership_id, lead_id) WHERE ended_at IS NULL;
CREATE INDEX ix_unassigned_queue
    ON lead(workspace_id, queue_team_id, unassigned_since, id)
    WHERE unassigned_since IS NOT NULL;

COMMENT ON COLUMN lead.unassigned_reason IS 'Current queue reason; legacy fallback is explicit when original routing was not captured.';
COMMENT ON TABLE lead_assignment IS 'Effective-dated primary and collaborator grants. Ended rows retain handover history.';
