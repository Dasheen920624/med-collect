--liquibase formatted sql
--changeset medcollect:020-mc_knowledge_ai_review
CREATE TABLE mc_knowledge_ai_review (
    knowledge_id VARCHAR2(36) PRIMARY KEY REFERENCES mc_knowledge(id),
    draft_revision NUMBER(9) NOT NULL,
    recommendation VARCHAR2(20) NOT NULL,
    model_name VARCHAR2(160 CHAR) NOT NULL,
    actor VARCHAR2(80 CHAR) NOT NULL,
    reviewed_at NUMBER(19) NOT NULL,
    result_json CLOB NOT NULL
);
