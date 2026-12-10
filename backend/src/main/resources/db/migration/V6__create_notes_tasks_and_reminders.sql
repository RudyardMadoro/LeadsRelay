ALTER TABLE workspace ADD COLUMN timezone VARCHAR(100) NOT NULL DEFAULT 'Africa/Johannesburg';

ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'INTERNAL_NOTE_ADDED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'INTERNAL_NOTE_EDITED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'INTERNAL_NOTE_REDACTED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_CREATED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_UPDATED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_RESCHEDULED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_REASSIGNED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_COMPLETED';
ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'TASK_CANCELLED';

CREATE TYPE follow_up_status AS ENUM ('OPEN','COMPLETED','CANCELLED');
CREATE TYPE follow_up_priority AS ENUM ('LOW','NORMAL','HIGH','URGENT');
CREATE TYPE reminder_trigger AS ENUM ('ASSIGNED','UPCOMING','OVERDUE');

CREATE TABLE internal_note (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, lead_id UUID NOT NULL,
 author_user_id UUID REFERENCES app_user(id), author_label VARCHAR(200) NOT NULL, body TEXT,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, edited_at TIMESTAMPTZ, redacted_at TIMESTAMPTZ,
 redacted_by UUID REFERENCES app_user(id), version BIGINT NOT NULL DEFAULT 0,
 FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
 CHECK (body IS NULL OR length(body)<=10000)
);

CREATE TABLE follow_up_task (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, lead_id UUID NOT NULL,
 title VARCHAR(300) NOT NULL, task_type VARCHAR(100) NOT NULL, priority follow_up_priority NOT NULL DEFAULT 'NORMAL',
 due_at TIMESTAMPTZ NOT NULL, assignee_membership_id UUID NOT NULL, status follow_up_status NOT NULL DEFAULT 'OPEN',
 needs_reassignment BOOLEAN NOT NULL DEFAULT FALSE, assignment_version BIGINT NOT NULL DEFAULT 1,
 schedule_version BIGINT NOT NULL DEFAULT 1, version BIGINT NOT NULL DEFAULT 0,
 created_by UUID NOT NULL REFERENCES app_user(id), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, completed_by UUID REFERENCES app_user(id), completed_at TIMESTAMPTZ,
 cancelled_by UUID REFERENCES app_user(id), cancelled_at TIMESTAMPTZ,
 FOREIGN KEY(workspace_id,lead_id) REFERENCES lead(workspace_id,id),
 FOREIGN KEY(workspace_id,assignee_membership_id) REFERENCES workspace_membership(workspace_id,id)
);
CREATE INDEX ix_task_lead ON follow_up_task(workspace_id,lead_id,status,due_at);
CREATE INDEX ix_task_assignee ON follow_up_task(workspace_id,assignee_membership_id,status,due_at);

CREATE TABLE task_assignment_history (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, task_id UUID NOT NULL REFERENCES follow_up_task(id),
 previous_assignee_membership_id UUID, new_assignee_membership_id UUID NOT NULL, actor_user_id UUID NOT NULL REFERENCES app_user(id),
 changed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(workspace_id,previous_assignee_membership_id) REFERENCES workspace_membership(workspace_id,id),
 FOREIGN KEY(workspace_id,new_assignee_membership_id) REFERENCES workspace_membership(workspace_id,id)
);

CREATE TABLE in_app_reminder (
 id UUID PRIMARY KEY DEFAULT gen_random_uuid(), workspace_id UUID NOT NULL, task_id UUID NOT NULL REFERENCES follow_up_task(id),
 recipient_membership_id UUID NOT NULL, trigger reminder_trigger NOT NULL, assignment_version BIGINT NOT NULL,
 schedule_version BIGINT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, read_at TIMESTAMPTZ,
 invalidated_at TIMESTAMPTZ, FOREIGN KEY(workspace_id,recipient_membership_id) REFERENCES workspace_membership(workspace_id,id),
 UNIQUE(recipient_membership_id,task_id,trigger,assignment_version,schedule_version)
);
CREATE INDEX ix_reminder_recipient ON in_app_reminder(workspace_id,recipient_membership_id,created_at DESC);

COMMENT ON TABLE internal_note IS 'Internal-only lead notes; never an outbound customer message.';
COMMENT ON COLUMN follow_up_task.due_at IS 'UTC instant displayed and entered in workspace.timezone.';
COMMENT ON TABLE in_app_reminder IS 'Retry-safe in-app reminders; upcoming defaults to 24 hours before due time.';
