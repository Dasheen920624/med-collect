--liquibase formatted sql
--changeset medcollect:016-source-archive-time
ALTER TABLE mc_source ADD archived_at NUMBER(19);

--changeset medcollect:016-source-archive-actor
ALTER TABLE mc_source ADD archived_by VARCHAR2(160);

--changeset medcollect:016-source-result-lookup
CREATE INDEX mc_run_result_source_ix ON mc_run_result(source_id);

--changeset medcollect:016-source-task-lookup
CREATE INDEX mc_task_primary_source_ix ON mc_task(source_id);
