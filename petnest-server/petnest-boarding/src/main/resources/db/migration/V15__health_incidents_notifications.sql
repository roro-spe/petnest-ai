CREATE TABLE pn_pet_health (
    pet_id BIGINT NOT NULL PRIMARY KEY,
    medical_history VARCHAR(1000),
    allergy_history VARCHAR(500),
    medication_notes VARCHAR(500),
    behavior_restrictions VARCHAR(500),
    emergency_contact_name VARCHAR(64),
    emergency_contact_phone VARCHAR(32),
    updated_by BIGINT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version BIGINT NOT NULL DEFAULT 0,
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (updated_by) REFERENCES pn_account(id)
);

CREATE TABLE pn_pet_health_record (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    pet_id BIGINT NOT NULL,
    record_type VARCHAR(16) NOT NULL,
    name VARCHAR(64) NOT NULL,
    performed_on DATE NOT NULL,
    valid_until DATE NOT NULL,
    note VARCHAR(300),
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK (record_type IN ('VACCINE','DEWORM')),
    CHECK (valid_until >= performed_on),
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (created_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_pet_health_record_pet ON pn_pet_health_record(pet_id, record_type, valid_until);

CREATE TABLE pn_care_incident (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    pet_id BIGINT NOT NULL,
    task_id BIGINT NULL,
    category VARCHAR(24) NOT NULL,
    description VARCHAR(1000) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    handler_id BIGINT NULL,
    handling_note VARCHAR(1000),
    follow_up_at TIMESTAMP NULL,
    reported_by BIGINT NOT NULL,
    reported_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_at TIMESTAMP NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CHECK (status IN ('OPEN','FOLLOWING','CLOSED')),
    FOREIGN KEY (order_id) REFERENCES pn_order(id),
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (task_id) REFERENCES pn_care_task(id),
    FOREIGN KEY (handler_id) REFERENCES pn_account(id),
    FOREIGN KEY (reported_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_care_incident_order ON pn_care_incident(order_id, status);

CREATE TABLE pn_notification (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    recipient_type VARCHAR(8) NOT NULL,
    recipient_id BIGINT NOT NULL,
    event_key VARCHAR(128) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    title VARCHAR(120) NOT NULL,
    body VARCHAR(500),
    order_id BIGINT NULL,
    read_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (recipient_type, recipient_id, event_key),
    CHECK (recipient_type IN ('OWNER','STAFF')),
    FOREIGN KEY (order_id) REFERENCES pn_order(id)
);
CREATE INDEX idx_pn_notification_recipient ON pn_notification(recipient_type, recipient_id, id);
