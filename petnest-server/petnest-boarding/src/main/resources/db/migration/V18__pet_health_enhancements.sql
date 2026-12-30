CREATE TABLE pn_pet_health_change (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    pet_id BIGINT NOT NULL,
    entity_type VARCHAR(24) NOT NULL,
    entity_id VARCHAR(64),
    action VARCHAR(24) NOT NULL,
    summary VARCHAR(500) NOT NULL,
    before_json VARCHAR(4000),
    after_json VARCHAR(4000),
    changed_by BIGINT NOT NULL,
    changed_at TIMESTAMP NOT NULL,
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (changed_by) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_pet_health_change_pet ON pn_pet_health_change(pet_id, id);

CREATE TABLE pn_pet_health_attachment (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    pet_id BIGINT NOT NULL,
    record_id BIGINT NULL,
    uploader_id BIGINT NOT NULL,
    file_name VARCHAR(200) NOT NULL,
    content_type VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    payload MEDIUMBLOB NOT NULL,
    object_key VARCHAR(255) NULL,
    created_at TIMESTAMP NOT NULL,
    FOREIGN KEY (pet_id) REFERENCES pn_pet(id),
    FOREIGN KEY (record_id) REFERENCES pn_pet_health_record(id) ON DELETE CASCADE,
    FOREIGN KEY (uploader_id) REFERENCES pn_account(id)
);
CREATE INDEX idx_pn_pet_health_attachment_pet ON pn_pet_health_attachment(pet_id, record_id);

INSERT INTO pn_menu(section_key,title,sort_no) VALUES ('health','健康档案',25);
