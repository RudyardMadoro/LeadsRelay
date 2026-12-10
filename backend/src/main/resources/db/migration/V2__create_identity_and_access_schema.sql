CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE app_user (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email VARCHAR(320) NOT NULL,
    display_name VARCHAR(200) NOT NULL,
    password_hash VARCHAR(500) NOT NULL,
    email_verified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT app_user_email_normalized CHECK (email = lower(trim(email)))
);
CREATE UNIQUE INDEX uq_app_user_email ON app_user (email);

CREATE TABLE workspace (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(200) NOT NULL,
    slug VARCHAR(100) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TYPE workspace_role AS ENUM ('WORKSPACE_ADMIN', 'SALES_MANAGER', 'SALES_REPRESENTATIVE', 'REPORTING_VIEWER');
CREATE TYPE membership_status AS ENUM ('ACTIVE', 'SUSPENDED');

CREATE TABLE workspace_membership (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    user_id UUID NOT NULL REFERENCES app_user(id),
    role workspace_role NOT NULL,
    status membership_status NOT NULL DEFAULT 'ACTIVE',
    delegated_permissions TEXT[] NOT NULL DEFAULT '{}',
    suspended_at TIMESTAMPTZ,
    suspended_by UUID REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, user_id),
    UNIQUE (workspace_id, id)
);

CREATE TABLE team (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    name VARCHAR(200) NOT NULL,
    archived_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (workspace_id, id)
);
CREATE UNIQUE INDEX uq_active_team_name ON team(workspace_id, lower(name)) WHERE archived_at IS NULL;

CREATE TABLE team_member (
    workspace_id UUID NOT NULL,
    team_id UUID NOT NULL,
    membership_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (team_id, membership_id),
    FOREIGN KEY (workspace_id, team_id) REFERENCES team(workspace_id, id),
    FOREIGN KEY (workspace_id, membership_id) REFERENCES workspace_membership(workspace_id, id)
);

CREATE TABLE manager_team (
    workspace_id UUID NOT NULL,
    team_id UUID NOT NULL,
    manager_membership_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (team_id, manager_membership_id),
    FOREIGN KEY (workspace_id, team_id) REFERENCES team(workspace_id, id),
    FOREIGN KEY (workspace_id, manager_membership_id) REFERENCES workspace_membership(workspace_id, id)
);

CREATE TABLE invitation (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    email VARCHAR(320) NOT NULL,
    role workspace_role NOT NULL,
    delegated_permissions TEXT[] NOT NULL DEFAULT '{}',
    token_hash CHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_by UUID NOT NULL REFERENCES app_user(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    replaced_by UUID REFERENCES invitation(id),
    CONSTRAINT invitation_email_normalized CHECK (email = lower(trim(email))),
    UNIQUE (workspace_id, id)
);
CREATE TABLE invitation_team (
    workspace_id UUID NOT NULL,
    invitation_id UUID NOT NULL,
    team_id UUID NOT NULL,
    PRIMARY KEY (invitation_id, team_id),
    FOREIGN KEY (workspace_id, invitation_id) REFERENCES invitation(workspace_id, id),
    FOREIGN KEY (workspace_id, team_id) REFERENCES team(workspace_id, id)
);

CREATE TABLE user_session (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES app_user(id),
    token_hash CHAR(64) NOT NULL UNIQUE,
    active_workspace_id UUID REFERENCES workspace(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE audit_event (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID NOT NULL REFERENCES workspace(id),
    actor_user_id UUID REFERENCES app_user(id),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    action VARCHAR(100) NOT NULL,
    entity_type VARCHAR(100) NOT NULL,
    entity_id UUID,
    changed_fields JSONB NOT NULL DEFAULT '{}'::jsonb,
    reason VARCHAR(1000)
);
CREATE INDEX ix_audit_workspace_time ON audit_event(workspace_id, occurred_at DESC, id DESC);

CREATE OR REPLACE FUNCTION prevent_audit_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'audit events are append-only'; END $$;
CREATE TRIGGER audit_event_append_only BEFORE UPDATE OR DELETE ON audit_event
FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();

COMMENT ON TABLE team IS 'Archived teams remain addressable for historical attribution but grant no current access.';
COMMENT ON TABLE user_session IS 'Opaque server-managed sessions; membership status is rechecked on every workspace request.';
