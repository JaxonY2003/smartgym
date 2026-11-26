-- SmartGym Copilot - V19:
-- Ensure one Agent Run creates at most one workout plan.
--
-- NULL remains valid for manually created plans.
-- Keep confirmed_run_id after logical deletion to prevent recreation.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

ALTER TABLE workout_plan
    DROP INDEX idx_workout_plan_confirmed_run,
    ADD UNIQUE KEY uk_workout_plan_confirmed_run (confirmed_run_id);