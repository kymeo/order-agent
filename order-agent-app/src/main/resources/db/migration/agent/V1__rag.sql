CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE policy_chunks (
    chunk_id       TEXT PRIMARY KEY,
    clause_id      TEXT NOT NULL,
    shop_id        TEXT NOT NULL,
    policy_version TEXT NOT NULL,
    effective_date DATE NOT NULL,
    expiry_date    DATE NULL,
    title          TEXT NOT NULL,
    content        TEXT NOT NULL,
    content_hash   TEXT NOT NULL,
    is_table       BOOLEAN NOT NULL DEFAULT FALSE,
    embedding      vector(1536) NOT NULL,
    tsv            tsvector NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_policy_chunks_identity UNIQUE (shop_id, clause_id, policy_version)
);

CREATE INDEX idx_policy_chunks_effective
    ON policy_chunks (shop_id, effective_date, expiry_date);

CREATE INDEX idx_policy_chunks_tsv
    ON policy_chunks USING GIN (tsv);

CREATE INDEX idx_policy_chunks_embedding
    ON policy_chunks USING hnsw (embedding vector_cosine_ops);
