--liquibase formatted sql
--changeset medcollect:013-knowledge-parse-target
ALTER TABLE mc_knowledge ADD parse_target_key VARCHAR2(128 CHAR);
--changeset medcollect:013-attempt-parse-target
ALTER TABLE mc_parse_attempt ADD parse_target_key VARCHAR2(128 CHAR);
