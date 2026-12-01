-- Revision lineage and audit; preserve all existing plan/session identifiers.
ALTER TABLE workout_plan
    ADD COLUMN revision_parent_plan_id BIGINT UNSIGNED NULL,
    ADD COLUMN revision_root_plan_id BIGINT UNSIGNED NULL,
    ADD COLUMN superseded_by_plan_id BIGINT UNSIGNED NULL,
    ADD COLUMN first_activated_at DATETIME(3) NULL,
    ADD KEY idx_plan_revision_root (user_id, revision_root_plan_id),
    ADD KEY idx_plan_history (user_id, superseded_by_plan_id);

UPDATE workout_plan p
LEFT JOIN (SELECT plan_id, MIN(started_at) started_at FROM workout_session GROUP BY plan_id) s
    ON s.plan_id=p.id
SET p.first_activated_at=COALESCE(s.started_at,p.updated_at,p.created_at)
WHERE p.status IN ('ACTIVE','PAUSED','COMPLETED') OR s.plan_id IS NOT NULL;

-- Only server-saved revision metadata establishes lineage; never infer from names.
UPDATE workout_plan p
JOIN agent_run r ON r.id=p.confirmed_run_id AND r.user_id=p.user_id AND r.status='CONFIRMED'
JOIN workout_plan b ON b.id=CAST(JSON_UNQUOTE(JSON_EXTRACT(r.draft_json,'$.revision.basePlanId')) AS UNSIGNED)
    AND b.user_id=p.user_id AND b.id<>p.id
SET p.revision_parent_plan_id=b.id
WHERE JSON_TYPE(JSON_EXTRACT(r.draft_json,'$.revision.basePlanId'))='INTEGER';

UPDATE workout_plan SET revision_root_plan_id=id WHERE revision_parent_plan_id IS NULL;
UPDATE workout_plan p
JOIN (
    WITH RECURSIVE lineage AS (
        SELECT id, id AS root_id FROM workout_plan WHERE revision_parent_plan_id IS NULL
        UNION ALL
        SELECT p.id, l.root_id FROM workout_plan p JOIN lineage l ON p.revision_parent_plan_id=l.id
    ) SELECT id,root_id FROM lineage
) roots ON roots.id=p.id
SET p.revision_root_plan_id=roots.root_id;

-- Old flow created unused draft copies: retain their ancestors in history.
UPDATE workout_plan b
JOIN (
    SELECT revision_parent_plan_id AS base_id, MAX(id) AS replacement_id
    FROM workout_plan WHERE status='DRAFT' AND deleted_at IS NULL
      AND revision_parent_plan_id IS NOT NULL AND first_activated_at IS NULL
    GROUP BY revision_parent_plan_id
) child ON child.base_id=b.id
SET b.superseded_by_plan_id=child.replacement_id
WHERE b.status='DRAFT' AND b.deleted_at IS NULL AND b.first_activated_at IS NULL;

-- Reconcile already-activated legacy revisions using the same family rule as activation.
UPDATE workout_plan old_plan
JOIN (
    SELECT revision_root_plan_id AS root_id, MAX(id) AS replacement_id
    FROM workout_plan
    WHERE status='ACTIVE' AND deleted_at IS NULL
      AND revision_parent_plan_id IS NOT NULL AND revision_root_plan_id IS NOT NULL
    GROUP BY revision_root_plan_id
) latest ON latest.root_id=old_plan.revision_root_plan_id
JOIN workout_plan active_revision ON active_revision.id=latest.replacement_id
SET old_plan.superseded_by_plan_id=latest.replacement_id,
    old_plan.status=IF(old_plan.status='ACTIVE','PAUSED',old_plan.status),
    old_plan.version=old_plan.version+1
WHERE old_plan.id<>latest.replacement_id AND old_plan.deleted_at IS NULL
  AND (old_plan.status IN ('ACTIVE','PAUSED')
       OR old_plan.id=active_revision.revision_parent_plan_id
       OR old_plan.superseded_by_plan_id IS NOT NULL);

CREATE TABLE workout_plan_revision_history (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT UNSIGNED NOT NULL,
    run_id VARCHAR(64) NOT NULL,
    base_plan_id BIGINT UNSIGNED NOT NULL,
    result_plan_id BIGINT UNSIGNED NOT NULL,
    save_mode VARCHAR(32) NOT NULL,
    before_json JSON NOT NULL,
    after_json JSON NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_plan_revision_run (run_id),
    KEY idx_plan_revision_history (user_id, base_plan_id, created_at)
);
