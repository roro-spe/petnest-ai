ALTER TABLE pn_daily_report ADD provider_model VARCHAR(128) NULL;
CREATE TABLE pn_assessment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, order_id BIGINT NOT NULL, input_hash VARCHAR(64) NOT NULL,
 source VARCHAR(32) NOT NULL, provider_model VARCHAR(128) NOT NULL, content TEXT NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 0,
 reviewer_id BIGINT NULL, reviewed_at TIMESTAMP NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(order_id) REFERENCES pn_order(id)
);
CREATE TABLE pn_ai_job (
 id VARCHAR(36) PRIMARY KEY, actor_id BIGINT NOT NULL, operation VARCHAR(32) NOT NULL, request_key VARCHAR(128) NOT NULL,
 request_hash VARCHAR(64) NOT NULL, state VARCHAR(24) NOT NULL, attempt VARCHAR(36) NOT NULL,
 lease_until TIMESTAMP NOT NULL, result_id BIGINT NULL, error_code VARCHAR(64) NULL,
 UNIQUE(actor_id,operation,request_key)
);
CREATE TABLE pn_knowledge_head (code VARCHAR(32) PRIMARY KEY, active_revision BIGINT NULL, version BIGINT NOT NULL DEFAULT 0);
CREATE TABLE pn_knowledge_revision (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, code VARCHAR(32) NOT NULL, title VARCHAR(100) NOT NULL, content TEXT NOT NULL,
 state VARCHAR(24) NOT NULL, actor_id BIGINT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE pn_knowledge_chunk (
 id VARCHAR(36) PRIMARY KEY, revision_id BIGINT NOT NULL, section_no INT NOT NULL, content VARCHAR(2000) NOT NULL,
 FOREIGN KEY(revision_id) REFERENCES pn_knowledge_revision(id)
);
CREATE TABLE pn_chat_session (
 id VARCHAR(36) PRIMARY KEY, owner_id BIGINT NOT NULL, auth_hash VARCHAR(64) NOT NULL,
 provider_id VARCHAR(128) NOT NULL DEFAULT '', context_json TEXT NOT NULL, version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, FOREIGN KEY(owner_id) REFERENCES pn_owner(id)
);
CREATE TABLE pn_chat_message (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, session_id VARCHAR(36) NOT NULL, request_key VARCHAR(128) NOT NULL,
 request_hash VARCHAR(64) NOT NULL, question VARCHAR(2000) NOT NULL, answer TEXT NOT NULL, source VARCHAR(32) NOT NULL,
 citations TEXT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
 UNIQUE(session_id,request_key), FOREIGN KEY(session_id) REFERENCES pn_chat_session(id)
);
INSERT INTO pn_knowledge_head(code) VALUES('arrival'),('pickup'),('cleaning'),('cancellation'),('belongings');
INSERT INTO pn_knowledge_revision(id,code,title,content,state) VALUES
 (1,'arrival','入店准备','入店请核对宠物身份、喂食习惯和禁忌。资料不齐时由店员补充核对。','ACTIVE'),
 (2,'pickup','接送时间','接送时间请提前联系门店确认。实际离店以店员办理时刻为准。','ACTIVE'),
 (3,'cleaning','清洁交接','上一单实际离店后，店员须确认清洁消毒，下一只宠物才能入住。','ACTIVE'),
 (4,'cancellation','预约取消','实际入住之前，可以在我的订单中取消有效预订。已入住后请联系店员办理离店。','ACTIVE'),
 (5,'belongings','寄养物品','建议标记宠物自带食物和用品，向店员说明用量及注意事项。','ACTIVE');
UPDATE pn_knowledge_head SET active_revision=1,version=1 WHERE code='arrival';
UPDATE pn_knowledge_head SET active_revision=2,version=1 WHERE code='pickup';
UPDATE pn_knowledge_head SET active_revision=3,version=1 WHERE code='cleaning';
UPDATE pn_knowledge_head SET active_revision=4,version=1 WHERE code='cancellation';
UPDATE pn_knowledge_head SET active_revision=5,version=1 WHERE code='belongings';
