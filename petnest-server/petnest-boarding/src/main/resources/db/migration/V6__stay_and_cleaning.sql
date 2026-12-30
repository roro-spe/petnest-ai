ALTER TABLE pn_order ADD check_in_at TIMESTAMP NULL;
ALTER TABLE pn_order ADD check_out_at TIMESTAMP NULL;
ALTER TABLE pn_slot ADD current_order_id BIGINT NULL;
ALTER TABLE pn_slot ADD cleaning_order_id BIGINT NULL;
CREATE TABLE pn_active_stay (
 order_id BIGINT PRIMARY KEY, slot_id BIGINT NOT NULL UNIQUE, pet_id BIGINT NOT NULL UNIQUE,
 checked_in_at TIMESTAMP NOT NULL,
 FOREIGN KEY(order_id) REFERENCES pn_order(id), FOREIGN KEY(slot_id) REFERENCES pn_slot(id), FOREIGN KEY(pet_id) REFERENCES pn_pet(id)
);
CREATE TABLE pn_cleaning_record (
 previous_order_id BIGINT PRIMARY KEY, slot_id BIGINT NOT NULL, employee_id BIGINT NOT NULL,
 confirmed_at TIMESTAMP NOT NULL, note VARCHAR(500),
 FOREIGN KEY(previous_order_id) REFERENCES pn_order(id), FOREIGN KEY(slot_id) REFERENCES pn_slot(id), FOREIGN KEY(employee_id) REFERENCES pn_account(id)
);
CREATE TABLE pn_work_item (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, job_type VARCHAR(32) NOT NULL, business_key VARCHAR(64) NOT NULL,
 order_id BIGINT NOT NULL, state VARCHAR(24) NOT NULL DEFAULT 'PENDING', created_at TIMESTAMP NOT NULL,
 UNIQUE(job_type,business_key), FOREIGN KEY(order_id) REFERENCES pn_order(id)
);
