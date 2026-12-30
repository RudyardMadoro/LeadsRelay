ALTER TABLE app_user
  ADD COLUMN suspended_at timestamptz,
  ADD COLUMN account_version bigint NOT NULL DEFAULT 0,
  ADD COLUMN mobile varchar(20),
  ADD COLUMN last_login_at timestamptz;
ALTER TABLE user_session ADD COLUMN platform_mfa_at timestamptz;

ALTER TABLE workspace
  ADD COLUMN lifecycle text NOT NULL DEFAULT 'ACTIVE'
    CHECK(lifecycle IN ('ONBOARDING','PENDING_APPROVAL','ACTIVE','SUSPENDED','DEACTIVATED')),
  ADD COLUMN owner_id uuid,
  ADD FOREIGN KEY(id,owner_id) REFERENCES workspace_membership(workspace_id,user_id),
  ADD COLUMN profile jsonb,
  ADD COLUMN onboarding_step smallint NOT NULL DEFAULT 8 CHECK(onboarding_step BETWEEN 4 AND 8),
  ADD COLUMN launched_at timestamptz,
  ADD COLUMN activated_at timestamptz,
  ADD COLUMN registered_at timestamptz,
  ADD COLUMN progress_at timestamptz,
  ADD COLUMN lifecycle_version bigint NOT NULL DEFAULT 0,
  ADD COLUMN lifecycle_at timestamptz,
  ADD COLUMN date_format text NOT NULL DEFAULT 'DD/MM/YYYY',
  ADD COLUMN time_format text NOT NULL DEFAULT '24h';
-- Only an unambiguous, active sole administrator is a legacy owner candidate.
UPDATE workspace w SET owner_id=a.uid FROM (
  SELECT workspace_id,(array_agg(user_id))[1] uid FROM workspace_membership
  WHERE role='WORKSPACE_ADMIN' GROUP BY workspace_id HAVING count(*)=1 AND bool_and(status='ACTIVE')
) a WHERE w.id=a.workspace_id;
CREATE INDEX ix_business_state ON workspace(lifecycle,created_at);
CREATE INDEX ix_workspace_user ON workspace_membership(user_id,workspace_id);

CREATE TABLE registration (
  id uuid PRIMARY KEY,
  request_key uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
  profile jsonb NOT NULL,
  email varchar(320), full_name varchar(200), mobile varchar(20), password_hash text,
  existing_user uuid REFERENCES app_user(id),
  terms_version text, privacy_version text, accepted_at timestamptz,
  token_hash char(64) UNIQUE, valid_until timestamptz, requested_at timestamptz,
  workspace_id uuid UNIQUE REFERENCES workspace(id),
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  verified_at timestamptz, failed_at timestamptz
);
CREATE INDEX ix_pending_email ON registration(email,created_at DESC) WHERE workspace_id IS NULL;
CREATE INDEX ix_registration_cleanup ON registration(expires_at) WHERE workspace_id IS NULL;
CREATE TABLE platform_admin (
  user_id uuid PRIMARY KEY REFERENCES app_user(id),
  totp_ciphertext text NOT NULL, last_counter bigint NOT NULL DEFAULT -1,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE platform_policy (
  id integer PRIMARY KEY CHECK(id=1),
  enabled boolean NOT NULL DEFAULT true, manual boolean NOT NULL DEFAULT false,
  verify_minutes integer NOT NULL DEFAULT 60 CHECK(verify_minutes BETWEEN 5 AND 1440),
  invite_hours integer CHECK(invite_hours BETWEEN 1 AND 720),
  rate integer NOT NULL DEFAULT 30 CHECK(rate BETWEEN 5 AND 500),
  support varchar(320) NOT NULL DEFAULT 'support@leadsrelay.test',
  version bigint NOT NULL DEFAULT 0, updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO platform_policy(id) VALUES(1);
CREATE TABLE request_bucket (
  bucket char(64) PRIMARY KEY, started timestamptz NOT NULL DEFAULT now(), hits int NOT NULL
);
CREATE TABLE platform_event (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  actor uuid REFERENCES app_user(id), workspace_id uuid REFERENCES workspace(id),
  target uuid, action text NOT NULL, previous_value text, new_value text, reason varchar(1000),
  correlation uuid NOT NULL DEFAULT gen_random_uuid()
);
CREATE TRIGGER platform_event_immutable BEFORE UPDATE OR DELETE ON platform_event
  FOR EACH ROW EXECUTE FUNCTION prevent_audit_mutation();
CREATE INDEX ix_platform_event_time ON platform_event(occurred_at DESC);
CREATE INDEX ix_business_events ON platform_event(workspace_id,occurred_at DESC);
ALTER TABLE invitation ADD COLUMN full_name varchar(200);
CREATE INDEX ix_pending_invite ON invitation(workspace_id,email) WHERE accepted_at IS NULL AND revoked_at IS NULL;
CREATE TABLE notification (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), kind text NOT NULL,
  registration_id uuid REFERENCES registration(id) ON DELETE CASCADE,
  invitation_id uuid UNIQUE REFERENCES invitation(id), workspace_id uuid REFERENCES workspace(id),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  due_at timestamptz NOT NULL DEFAULT now(), attempts int NOT NULL DEFAULT 0,
  finished_at timestamptz
);
CREATE UNIQUE INDEX uq_pending_verification ON notification(registration_id) WHERE finished_at IS NULL;
CREATE INDEX ix_delivery ON notification(due_at) WHERE finished_at IS NULL;
CREATE VIEW channel_health AS
  SELECT workspace_id,provider,display_name,environment::text AS environment,created_at,last_success_at,last_receipt_at,
    CASE WHEN NOT enabled THEN 'DISCONNECTED'
      WHEN latest_error IS NOT NULL OR verification_state IN ('ERROR','DISCONNECTED','DISABLED') THEN 'ACTION_REQUIRED'
      WHEN environment='PRODUCTION' AND production_ready AND verification_state='VERIFIED' THEN 'CONNECTED'
      WHEN environment='SANDBOX' AND test_ready THEN 'TEST_READY'
      ELSE 'SETUP_REQUIRED' END AS health
  FROM integration_connection WHERE environment<>'FIXTURE';
