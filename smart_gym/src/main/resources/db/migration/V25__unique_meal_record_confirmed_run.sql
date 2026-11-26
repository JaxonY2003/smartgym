-- Manual records keep NULL. A confirmed Agent Run can create only one record.
ALTER TABLE meal_record
    ADD COLUMN confirmed_run_id VARCHAR(64) NULL,
    ADD UNIQUE KEY uk_meal_record_confirmed_run (confirmed_run_id);
