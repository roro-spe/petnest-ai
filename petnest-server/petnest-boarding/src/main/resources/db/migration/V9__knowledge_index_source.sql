ALTER TABLE pn_knowledge_revision ADD index_source VARCHAR(32) NOT NULL DEFAULT 'LOCAL_KEYWORD';
UPDATE pn_knowledge_revision SET state='LOCAL_ONLY' WHERE actor_id IS NULL;
