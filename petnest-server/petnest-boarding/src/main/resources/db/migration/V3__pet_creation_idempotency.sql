CREATE TABLE pn_pet_creation (
 account_id BIGINT NOT NULL,
 request_key VARCHAR(128) NOT NULL,
 request_hash VARCHAR(64) NOT NULL,
 pet_id BIGINT NOT NULL,
 PRIMARY KEY (account_id, request_key),
 FOREIGN KEY (account_id) REFERENCES pn_account(id),
 FOREIGN KEY (pet_id) REFERENCES pn_pet(id)
);
