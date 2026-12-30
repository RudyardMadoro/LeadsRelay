CREATE VIEW business_directory AS
SELECT w.id,w.name,w.profile->>'country' country,w.profile->>'industry' industry,u.display_name owner,u.email,
  coalesce(w.registered_at,w.created_at) registered,w.lifecycle status,w.onboarding_step step,w.progress_at,
  w.launched_at,w.activated_at,w.lifecycle_version version,w.lifecycle_at,w.profile is null legacy,
  w.owner_id is null review,w.launched_at is not null completed
FROM workspace w LEFT JOIN app_user u ON u.id=w.owner_id
UNION ALL
SELECT r.id,r.profile->>'name',r.profile->>'country',r.profile->>'industry',r.full_name,r.email,r.created_at,
  CASE WHEN r.expires_at<=now() THEN 'EXPIRED' WHEN r.failed_at is not null THEN 'FAILED'
    WHEN r.updated_at<now()-interval '24 hours' THEN 'ABANDONED'
    WHEN r.email is null THEN 'DRAFT' ELSE 'PENDING_VERIFICATION' END,
  CASE WHEN r.email is null THEN 2 ELSE 3 END,r.updated_at,null,null,0,null,false,false,false
FROM registration r WHERE r.workspace_id IS NULL;
CREATE INDEX ix_workspace_registration ON workspace(coalesce(registered_at,created_at));
CREATE INDEX ix_registration_created ON registration(created_at);
