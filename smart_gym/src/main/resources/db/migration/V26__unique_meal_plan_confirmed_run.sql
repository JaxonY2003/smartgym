ALTER TABLE meal_plan
    DROP INDEX idx_meal_plan_confirmed_run,
    ADD UNIQUE KEY uk_meal_plan_confirmed_run (confirmed_run_id);
