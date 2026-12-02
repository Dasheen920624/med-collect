--liquibase formatted sql
--changeset medcollect:014-parse-job-details
ALTER TABLE mc_parse_attempt ADD (
 queued_at NUMBER(19), actor VARCHAR2(80 CHAR), request_json CLOB,
 result_id VARCHAR2(36), error_message VARCHAR2(600 CHAR)
);

--changeset medcollect:014-parse-queue-index
CREATE INDEX mc_parse_queue_ix ON mc_parse_attempt(state, queued_at);
