--liquibase formatted sql
--changeset medcollect:019-collection-language-default
INSERT INTO mc_settings (setting_key, setting_value) VALUES ('translate_knowledge_to_chinese', 'true');

--changeset medcollect:019-draft-language
ALTER TABLE mc_knowledge ADD parse_language VARCHAR2(12 CHAR);

--changeset medcollect:019-parse-language
ALTER TABLE mc_parse_attempt ADD parse_language VARCHAR2(12 CHAR);
