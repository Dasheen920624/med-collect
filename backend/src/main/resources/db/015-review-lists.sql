--liquibase formatted sql
--changeset medcollect:015-knowledge-remote-lookup
CREATE INDEX mc_knowledge_remote_ix ON mc_knowledge(remote_id, status, updated_at, id);

--changeset medcollect:015-sync-version-list-lookup
CREATE INDEX mc_sync_version_knowledge_ix ON mc_sync_version(knowledge_id, version_no);
