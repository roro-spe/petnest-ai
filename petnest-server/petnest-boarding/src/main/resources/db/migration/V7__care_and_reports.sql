CREATE TABLE pn_care_template (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100) NOT NULL, created_by BIGINT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE pn_care_template_item (
 template_id BIGINT NOT NULL, code VARCHAR(32) NOT NULL, label VARCHAR(100) NOT NULL, local_time TIME NOT NULL, instruction VARCHAR(500) NOT NULL,
 PRIMARY KEY(template_id,code), FOREIGN KEY(template_id) REFERENCES pn_care_template(id)
);
INSERT INTO pn_care_template(id,name) VALUES(1,'每日基础照护');
INSERT INTO pn_care_template_item VALUES(1,'WATER','加水','08:00:00','核对饮水并记录实际执行情况'),(1,'WALK','活动','17:00:00','按宠物注意事项安排活动');
ALTER TABLE pn_order ADD care_template_id BIGINT NOT NULL DEFAULT 1;
CREATE TABLE pn_care_plan (
 order_id BIGINT PRIMARY KEY, template_id BIGINT NOT NULL, pet_notes VARCHAR(2000) NOT NULL,
 FOREIGN KEY(order_id) REFERENCES pn_order(id)
);
CREATE TABLE pn_care_plan_item (
 order_id BIGINT NOT NULL, code VARCHAR(32) NOT NULL, label VARCHAR(100) NOT NULL, local_time TIME NOT NULL, instruction VARCHAR(500) NOT NULL,
 PRIMARY KEY(order_id,code), FOREIGN KEY(order_id) REFERENCES pn_order(id)
);
CREATE TABLE pn_care_task (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id BIGINT NOT NULL, item_code VARCHAR(32) NOT NULL, business_date DATE NOT NULL,
 scheduled_at TIMESTAMP NOT NULL, status VARCHAR(24) NOT NULL, version BIGINT NOT NULL DEFAULT 0,
 UNIQUE(order_id,item_code,business_date), FOREIGN KEY(order_id,item_code) REFERENCES pn_care_plan_item(order_id,code)
);
CREATE TABLE pn_care_media (
 id VARCHAR(36) PRIMARY KEY, order_id BIGINT NOT NULL, task_id BIGINT NOT NULL, uploader_id BIGINT NOT NULL,
 content_type VARCHAR(32) NOT NULL, payload MEDIUMBLOB NOT NULL, created_at TIMESTAMP NOT NULL, attached BOOLEAN NOT NULL DEFAULT FALSE,
 FOREIGN KEY(order_id) REFERENCES pn_order(id), FOREIGN KEY(task_id) REFERENCES pn_care_task(id)
);
CREATE TABLE pn_care_record (
 task_id BIGINT PRIMARY KEY, order_id BIGINT NOT NULL, performed_at TIMESTAMP NOT NULL, employee_id BIGINT NOT NULL,
 note VARCHAR(1000) NOT NULL, media_id VARCHAR(36) NOT NULL UNIQUE,
 FOREIGN KEY(task_id) REFERENCES pn_care_task(id), FOREIGN KEY(media_id) REFERENCES pn_care_media(id)
);
CREATE TABLE pn_daily_report (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id BIGINT NOT NULL, business_date DATE NOT NULL, revision INT NOT NULL,
 source VARCHAR(32) NOT NULL, input_hash VARCHAR(64) NOT NULL, summary VARCHAR(4000) NOT NULL, evidence_refs VARCHAR(4000) NOT NULL,
 pending_items VARCHAR(4000) NOT NULL, status VARCHAR(24) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 0,
 reviewer_id BIGINT NULL, published_at TIMESTAMP NULL,
 UNIQUE(order_id,business_date,revision), FOREIGN KEY(order_id) REFERENCES pn_order(id)
);
CREATE TABLE pn_report_publication (
 order_id BIGINT NOT NULL, business_date DATE NOT NULL, report_id BIGINT NOT NULL,
 PRIMARY KEY(order_id,business_date), FOREIGN KEY(report_id) REFERENCES pn_daily_report(id)
);
CREATE TABLE pn_care_request_result (
 actor_id BIGINT NOT NULL, operation VARCHAR(24) NOT NULL, request_key VARCHAR(128) NOT NULL, result_id BIGINT NOT NULL,
 PRIMARY KEY(actor_id,operation,request_key)
);
