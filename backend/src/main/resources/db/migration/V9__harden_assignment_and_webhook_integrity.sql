ALTER TYPE lead_activity_type ADD VALUE IF NOT EXISTS 'OWNER_UNASSIGNED';

-- Fixture event identifiers are only unique inside an application environment
-- and receiving asset. Scope the stored key before new deliveries use the same
-- format so an upgrade does not re-enqueue already accepted fixture events.
UPDATE webhook_item item
SET deduplication_key = receipt.app_environment || ':'
    || COALESCE(item.external_asset_id, '<missing>') || ':'
    || item.deduplication_key
FROM webhook_receipt receipt
WHERE receipt.id = item.receipt_id
  AND item.provider = 'FIXTURE'
  AND item.deduplication_key NOT LIKE receipt.app_environment || ':%';

-- Keep workspace identity tied to the task identity in history and reminder
-- rows. The original single-column foreign keys remain valid and these
-- composite constraints prevent cross-workspace associations.
ALTER TABLE follow_up_task
    ADD CONSTRAINT uq_follow_up_task_workspace_id UNIQUE (workspace_id, id);

ALTER TABLE task_assignment_history
    ADD CONSTRAINT fk_task_assignment_history_workspace_task
    FOREIGN KEY (workspace_id, task_id)
    REFERENCES follow_up_task(workspace_id, id);

ALTER TABLE in_app_reminder
    ADD CONSTRAINT fk_in_app_reminder_workspace_task
    FOREIGN KEY (workspace_id, task_id)
    REFERENCES follow_up_task(workspace_id, id);
