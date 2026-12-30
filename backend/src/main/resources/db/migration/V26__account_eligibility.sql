-- Retain the Phase 13 roster predicate and also check global account eligibility.
ALTER FUNCTION sales_eligible(uuid,uuid,uuid) RENAME TO service_roster_eligible;
CREATE FUNCTION sales_eligible(wid uuid, service uuid, member uuid) RETURNS boolean
LANGUAGE sql STABLE AS $$
  SELECT service_roster_eligible(wid,service,member) AND EXISTS (
      SELECT 1 FROM workspace_membership m JOIN app_user u ON u.id=m.user_id
      WHERE m.workspace_id=wid AND m.id=member AND u.suspended_at IS NULL
  )
$$;

-- Preserve any historical, overlapping invitations. Serialize new issues per address.
CREATE FUNCTION prevent_duplicate_pending_invite() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended(NEW.workspace_id::text || ':' || NEW.email,0));
  IF EXISTS(SELECT FROM invitation i WHERE i.workspace_id=NEW.workspace_id AND i.email=NEW.email
       AND i.revoked_at IS NULL AND i.accepted_at IS NULL AND i.expires_at>now()) THEN
    RAISE EXCEPTION 'Pending invitation already exists' USING ERRCODE='23505';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER enforce_pending_invite BEFORE INSERT ON invitation
FOR EACH ROW EXECUTE FUNCTION prevent_duplicate_pending_invite();
