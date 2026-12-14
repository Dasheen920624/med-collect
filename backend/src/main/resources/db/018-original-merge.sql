--liquibase formatted sql
--changeset medcollect:018-merged-original-id
ALTER TABLE mc_material ADD merged_into_id VARCHAR2(36) REFERENCES mc_material(id);

--changeset medcollect:018-merged-original-index
CREATE INDEX mc_material_merged_into_ix ON mc_material(merged_into_id);
