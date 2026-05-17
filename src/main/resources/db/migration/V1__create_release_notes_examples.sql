-- Phase 5: RAG vector store
--
-- Enables pgvector and creates the table that stores past release notes
-- as embeddings for retrieval-augmented generation.
--
-- text-embedding-3-small produces 1536-dimensional vectors.
-- The <=> operator is cosine distance (lower = more similar).

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS release_notes_examples (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repo        VARCHAR(255)  NOT NULL,
    from_ref    VARCHAR(100)  NOT NULL,
    to_ref      VARCHAR(100)  NOT NULL,
    release_notes TEXT        NOT NULL,
    embedding   vector(1536)  NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- IVFFlat index for fast approximate nearest-neighbour search.
-- lists=100 is a good default for tables under ~1M rows.
-- Rebuild with more lists as the table grows.
CREATE INDEX IF NOT EXISTS idx_examples_embedding
    ON release_notes_examples
    USING ivfflat (embedding vector_cosine_ops)
    WITH (lists = 100);

CREATE INDEX IF NOT EXISTS idx_examples_repo
    ON release_notes_examples (repo);
