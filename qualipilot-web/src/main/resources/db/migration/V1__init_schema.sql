-- QualiPilot-Agent 核心数据库初始化脚本 (PostgreSQL 15+，支持可选 PGVector 扩展)

CREATE TABLE IF NOT EXISTS dq_datasource (
    id               BIGSERIAL PRIMARY KEY,
    name             VARCHAR(100) NOT NULL UNIQUE,
    db_type          VARCHAR(32)  NOT NULL,
    jdbc_url         VARCHAR(512) NOT NULL,
    username         VARCHAR(128) NOT NULL,
    password_enc     TEXT         NOT NULL,
    schema_whitelist TEXT,
    status           VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS dq_rule (
    id              BIGSERIAL PRIMARY KEY,
    datasource_id   BIGINT       NOT NULL REFERENCES dq_datasource(id),
    table_name      VARCHAR(256) NOT NULL,
    column_name     VARCHAR(256),
    rule_name       VARCHAR(256) NOT NULL,
    dimension       VARCHAR(32)  NOT NULL,
    check_sql       TEXT         NOT NULL,
    operator        VARCHAR(16)  NOT NULL,
    threshold_json  JSONB        NOT NULL,
    standard_ref    VARCHAR(256),
    severity        VARCHAR(16)  NOT NULL DEFAULT 'MEDIUM',
    source          VARCHAR(16)  NOT NULL DEFAULT 'AI_GEN',
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS dq_rule_run (
    id              BIGSERIAL PRIMARY KEY,
    rule_id         BIGINT       NOT NULL REFERENCES dq_rule(id),
    biz_date        DATE         NOT NULL,
    metric_value    DOUBLE PRECISION,
    baseline_value  DOUBLE PRECISION,
    passed          BOOLEAN      NOT NULL,
    error_message   TEXT,
    duration_ms     INTEGER      NOT NULL,
    executed_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_rule_run_rule_date ON dq_rule_run(rule_id, biz_date DESC);

CREATE TABLE IF NOT EXISTS dq_incident (
    id              BIGSERIAL PRIMARY KEY,
    external_id     VARCHAR(128),
    source_platform VARCHAR(32)  NOT NULL DEFAULT 'builtin',
    datasource_id   BIGINT       REFERENCES dq_datasource(id),
    rule_id         BIGINT       REFERENCES dq_rule(id),
    table_name      VARCHAR(256) NOT NULL,
    symptom_summary TEXT         NOT NULL,
    metric_snapshot JSONB        NOT NULL DEFAULT '{}',
    status          VARCHAR(32)  NOT NULL DEFAULT 'OPEN',
    rca_report_json JSONB,
    confidence      DOUBLE PRECISION,
    thread_id       VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    resolved_at     TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS dq_lineage_edge (
    id               BIGSERIAL PRIMARY KEY,
    datasource_id    BIGINT       NOT NULL REFERENCES dq_datasource(id),
    upstream_table   VARCHAR(256) NOT NULL,
    downstream_table VARCHAR(256) NOT NULL,
    transform_sql    TEXT,
    job_name         VARCHAR(128),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (datasource_id, upstream_table, downstream_table)
);

CREATE TABLE IF NOT EXISTS dq_job_execution (
    id              BIGSERIAL PRIMARY KEY,
    job_name        VARCHAR(128) NOT NULL,
    job_type        VARCHAR(32)  NOT NULL,
    target_table    VARCHAR(256) NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    rows_read       BIGINT,
    rows_written    BIGINT,
    error_log       TEXT,
    started_at      TIMESTAMPTZ  NOT NULL,
    finished_at     TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_job_exec_table_time ON dq_job_execution(target_table, started_at DESC);

CREATE TABLE IF NOT EXISTS dq_knowledge_chunk (
    id              BIGSERIAL PRIMARY KEY,
    kb_type         VARCHAR(32)  NOT NULL,
    doc_code        VARCHAR(128) NOT NULL,
    title           VARCHAR(256) NOT NULL,
    content         TEXT         NOT NULL,
    metadata_json   JSONB        NOT NULL DEFAULT '{}',
    content_tsv     TSVECTOR GENERATED ALWAYS AS (to_tsvector('simple', title || ' ' || content)) STORED,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_kb_tsv ON dq_knowledge_chunk USING GIN(content_tsv);

-- 若 PostgreSQL 已安装 pgvector 扩展，则自动开启向量列与 HNSW 索引；否则无缝降级为纯全文关键词检索
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'vector') THEN
        EXECUTE 'CREATE EXTENSION IF NOT EXISTS vector';
        EXECUTE 'ALTER TABLE dq_knowledge_chunk ADD COLUMN IF NOT EXISTS embedding VECTOR(1024)';
        EXECUTE 'CREATE INDEX IF NOT EXISTS idx_kb_embedding ON dq_knowledge_chunk USING HNSW(embedding vector_cosine_ops)';
    ELSE
        RAISE NOTICE 'pgvector extension is not installed; skipping embedding column/index (keyword RAG remains active)';
    END IF;
END
$$;

CREATE TABLE IF NOT EXISTS agent_checkpoint (
    thread_id       VARCHAR(64)  NOT NULL,
    checkpoint_id   VARCHAR(64)  NOT NULL,
    workflow_type   VARCHAR(32)  NOT NULL,
    current_node    VARCHAR(64)  NOT NULL,
    status          VARCHAR(32)  NOT NULL,
    state_json      JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (thread_id, checkpoint_id)
);

CREATE TABLE IF NOT EXISTS agent_trace_run (
    run_id            VARCHAR(64)  PRIMARY KEY,
    thread_id         VARCHAR(64)  NOT NULL,
    workflow_type     VARCHAR(32)  NOT NULL,
    status            VARCHAR(32)  NOT NULL,
    total_steps       INTEGER      NOT NULL DEFAULT 0,
    prompt_tokens     INTEGER      NOT NULL DEFAULT 0,
    completion_tokens INTEGER      NOT NULL DEFAULT 0,
    total_latency_ms  BIGINT       NOT NULL DEFAULT 0,
    started_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    finished_at       TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS agent_trace_step (
    id              BIGSERIAL PRIMARY KEY,
    run_id          VARCHAR(64)  NOT NULL REFERENCES agent_trace_run(run_id),
    step_index      INTEGER      NOT NULL,
    agent_name      VARCHAR(64)  NOT NULL,
    step_type       VARCHAR(32)  NOT NULL,
    tool_name       VARCHAR(128),
    input_summary   TEXT,
    output_summary  TEXT,
    tokens_used     INTEGER      DEFAULT 0,
    latency_ms      INTEGER      NOT NULL,
    success         BOOLEAN      NOT NULL DEFAULT TRUE,
    error_message   TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_trace_step_run ON agent_trace_step(run_id, step_index);
