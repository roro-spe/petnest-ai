ALTER TABLE pn_care_template_item ADD interval_days INT NOT NULL DEFAULT 1;
ALTER TABLE pn_care_plan_item ADD interval_days INT NOT NULL DEFAULT 1;
ALTER TABLE pn_care_task ADD change_reason VARCHAR(300);
ALTER TABLE pn_care_task ADD changed_by BIGINT;
CREATE INDEX idx_care_pending ON pn_care_task(status,scheduled_at);
