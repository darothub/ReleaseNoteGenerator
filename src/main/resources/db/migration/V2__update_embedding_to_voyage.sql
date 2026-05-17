-- Phase 5 (revision): switch embedding model from OpenAI text-embedding-3-small
-- (1536 dims, requires paid quota) to Voyage AI voyage-3 (1024 dims, free tier).
--
-- The table is empty at this point — the seeder never completed because
-- OpenAI returned 429 insufficient_quota.  Safe to drop and recreate.

DROP INDEX IF EXISTS idx_examples_embedding;
DROP INDEX IF EXISTS idx_examples_repo;
DROP TABLE IF EXISTS release_notes_examples;

CREATE TABLE release_notes_examples (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    repo          VARCHAR(255)  NOT NULL,
    from_ref      VARCHAR(100)  NOT NULL,
    to_ref        VARCHAR(100)  NOT NULL,
    release_notes TEXT          NOT NULL,
    embedding     vector(1024)  NOT NULL,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- IVFFlat index for fast approximate nearest-neighbour search.
CREATE INDEX IF NOT EXISTS idx_examples_embedding
    ON release_notes_examples
    USING ivfflat (embedding vector_cosine_ops)
    WITH (lists = 100);

CREATE INDEX IF NOT EXISTS idx_examples_repo
    ON release_notes_examples (repo);
