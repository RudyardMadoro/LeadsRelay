ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'ROUTING_DECISION';

-- Both candidates and the full immutable revisions contain the same typed JSON contract.
CREATE TABLE routing_rule (
    id uuid PRIMARY KEY,
    workspace_id uuid NOT NULL REFERENCES workspace(id),
    priority integer CHECK (priority > 0),
    enabled boolean NOT NULL,
    archived boolean NOT NULL,
    version bigint NOT NULL CHECK (version > 0),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    created_by uuid NOT NULL REFERENCES app_user(id),
    updated_by uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (workspace_id,id),
    CHECK (archived = (priority IS NULL) AND NOT (enabled AND archived)),
    UNIQUE (workspace_id,priority) DEFERRABLE INITIALLY DEFERRED
);
CREATE INDEX ix_routing_active ON routing_rule(workspace_id,priority) WHERE enabled;

CREATE TABLE routing_rule_version (
    workspace_id uuid NOT NULL,
    rule_id uuid NOT NULL,
    version bigint NOT NULL,
    definition jsonb NOT NULL,
    actor_id uuid NOT NULL REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(workspace_id,rule_id,version),
    FOREIGN KEY(workspace_id,rule_id) REFERENCES routing_rule(workspace_id,id)
);
CREATE TRIGGER routing_versions_append_only BEFORE UPDATE OR DELETE ON routing_rule_version
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();

CREATE TABLE routing_rotation (
    workspace_id uuid NOT NULL REFERENCES workspace(id),
    pool_key text NOT NULL,
    last_member_id uuid,
    turns bigint NOT NULL DEFAULT 0 CHECK (turns >= 0),
    PRIMARY KEY(workspace_id,pool_key),
    FOREIGN KEY(workspace_id,last_member_id) REFERENCES workspace_membership(workspace_id,id)
);

CREATE TABLE routing_decision (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id uuid NOT NULL,
    lead_id uuid NOT NULL,
    trigger_type text NOT NULL CHECK (trigger_type IN ('INTAKE','RETRY','REROUTE')),
    correlation text NOT NULL,
    rule_id uuid,
    rule_version bigint,
    strategy text,
    membership_id uuid,
    queue_team_id uuid,
    previous_owner_id uuid,
    outcome text NOT NULL CHECK (outcome IN ('ASSIGNED','QUEUED','FALLBACK','PRESERVED','UNCHANGED','DISABLED','FAILED')),
    reason text NOT NULL,
    summary text NOT NULL,
    actor_id uuid REFERENCES app_user(id),
    reroute_reason text,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
    FOREIGN KEY(workspace_id,rule_id,rule_version) REFERENCES routing_rule_version(workspace_id,rule_id,version),
    FOREIGN KEY(workspace_id,membership_id) REFERENCES workspace_membership(workspace_id,id),
    FOREIGN KEY(workspace_id,previous_owner_id) REFERENCES workspace_membership(workspace_id,id),
    FOREIGN KEY(workspace_id,queue_team_id) REFERENCES team(workspace_id,id),
    CHECK ((rule_id IS NULL) = (rule_version IS NULL)),
    CHECK ((trigger_type='REROUTE') = (reroute_reason IS NOT NULL))
);
CREATE UNIQUE INDEX uq_initial_routing ON routing_decision(workspace_id,lead_id) WHERE trigger_type='INTAKE';
CREATE INDEX ix_lead_routing_history ON routing_decision(workspace_id,lead_id,occurred_at DESC);
CREATE INDEX ix_routing_history ON routing_decision(workspace_id,occurred_at DESC);
CREATE TRIGGER routing_decisions_append_only BEFORE UPDATE OR DELETE ON routing_decision
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();

-- Retry only a prior failed intake. A subsequent lead change invalidates pending work.
CREATE TABLE routing_retry (
    workspace_id uuid NOT NULL,
    lead_id uuid NOT NULL,
    lead_version bigint NOT NULL,
    correlation text NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    due_at timestamptz NOT NULL DEFAULT clock_timestamp() + interval '30 seconds',
    PRIMARY KEY(workspace_id,lead_id),
    FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id)
);
CREATE INDEX ix_routing_due ON routing_retry(due_at);
