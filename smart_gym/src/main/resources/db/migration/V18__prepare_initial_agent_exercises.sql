-- SmartGym Copilot - V18: first curated Agent exercise catalog.
-- Only these concrete variants are approved:
--   Push-up: bodyweight, no physical equipment.
--   Goblet Squat: both hands hold ONE dumbbell.
--   Dumbbell Lateral Raise: both arms move with TWO dumbbells.
-- Existing contraindications and user equipment configurations remain unchanged.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

START TRANSACTION;

UPDATE exercise_equipment AS ee
JOIN exercise AS e ON e.id = ee.exercise_id
JOIN equipment AS q ON q.id = ee.equipment_id
SET ee.required = 1,
    ee.required_quantity = 1
WHERE e.name = '高脚杯深蹲'
  AND e.english_name = 'Goblet Squat'
  AND q.name = '哑铃'
  AND q.category = 'FREE_WEIGHT'
  AND q.status = 'ACTIVE';

UPDATE exercise_equipment AS ee
JOIN exercise AS e ON e.id = ee.exercise_id
JOIN equipment AS q ON q.id = ee.equipment_id
SET ee.required = 1,
    ee.required_quantity = 2
WHERE e.name = '哑铃侧平举'
  AND e.english_name = 'Dumbbell Lateral Raise'
  AND q.name = '哑铃'
  AND q.category = 'FREE_WEIGHT'
  AND q.status = 'ACTIVE';

-- Approval is deliberately restricted to the three reviewed variants.
-- Runtime filtering still checks experience, health constraints, muscle metadata,
-- contraindications and ALL required equipment and quantities.
UPDATE exercise
SET agent_plan_eligible = 1
WHERE status = 'ACTIVE'
  AND (
      (name = '俯卧撑' AND english_name = 'Push-up')
      OR (name = '高脚杯深蹲' AND english_name = 'Goblet Squat')
      OR (name = '哑铃侧平举' AND english_name = 'Dumbbell Lateral Raise')
  );

COMMIT;
