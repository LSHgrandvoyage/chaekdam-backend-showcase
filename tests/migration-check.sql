-- Synthetic fixture written for this public repository. No service data.
CREATE TABLE user_memory_vectors (
    memory_id uuid NOT NULL,
    segment_index integer NOT NULL,
    embedding real[] NOT NULL,
    PRIMARY KEY (memory_id, segment_index)
);

-- This row predates V52 and must remain missing until explicit backfill.
INSERT INTO user_memory_vectors VALUES (
    '00000000-0000-0000-0000-000000000001', 0,
    ARRAY[1::real] || array_fill(0::real, ARRAY[383])
);

\ir ../samples/memory/V52__user_memory_vectors_add_pgvector.sql

DO $$ BEGIN
    IF (SELECT count(*) FROM user_memory_vectors WHERE embedding_pgv IS NULL) <> 1 THEN
        RAISE EXCEPTION 'V52 unexpectedly backfilled existing data';
    END IF;
END $$;

INSERT INTO user_memory_vectors(memory_id, segment_index, embedding) VALUES (
    '00000000-0000-0000-0000-000000000002', 0,
    ARRAY[-1::real] || array_fill(0::real, ARRAY[383])
);

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM user_memory_vectors
        WHERE memory_id = '00000000-0000-0000-0000-000000000002'
        AND embedding_pgv::real[] = embedding) THEN
        RAISE EXCEPTION 'New writer did not synchronize vector';
    END IF;
END $$;

\ir ../samples/memory/backfill.sql
\ir ../samples/memory/backfill.sql
\ir ../samples/memory/verify.sql

DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM user_memory_vectors WHERE embedding_pgv IS NULL
        OR embedding_pgv::real[] IS DISTINCT FROM embedding) THEN
        RAISE EXCEPTION 'Backfill left missing or mismatched data';
    END IF;
    IF (SELECT count(*) FROM user_memory_vectors) <> 2 THEN
        RAISE EXCEPTION 'Backfill changed fixture cardinality';
    END IF;
END $$;

-- Updating only the derived column cannot override the authoritative array.
UPDATE user_memory_vectors
SET embedding_pgv = (ARRAY[0::real,1::real] || array_fill(0::real, ARRAY[382]))::vector(384)
WHERE memory_id = '00000000-0000-0000-0000-000000000001';

DO $$
DECLARE rejected boolean := false; score double precision;
BEGIN
    IF EXISTS (SELECT 1 FROM user_memory_vectors
        WHERE embedding_pgv::real[] IS DISTINCT FROM embedding) THEN
        RAISE EXCEPTION 'Derived vector diverged from its source';
    END IF;
    BEGIN
        UPDATE user_memory_vectors SET embedding = ARRAY[1::real,2::real]
        WHERE memory_id = '00000000-0000-0000-0000-000000000001';
    EXCEPTION WHEN data_exception THEN
        rejected := true;
    END;
    IF NOT rejected THEN RAISE EXCEPTION 'Invalid dimensions were accepted'; END IF;
    IF EXISTS (SELECT 1 FROM user_memory_vectors WHERE cardinality(embedding) <> 384) THEN
        RAISE EXCEPTION 'Failed write was not rolled back';
    END IF;
    SELECT -(a.embedding_pgv <#> b.embedding_pgv) INTO score
    FROM user_memory_vectors a, user_memory_vectors b
    WHERE a.memory_id = '00000000-0000-0000-0000-000000000001'
      AND b.memory_id = '00000000-0000-0000-0000-000000000002';
    IF score <> -1 THEN RAISE EXCEPTION 'Unexpected negative-inner-product semantics'; END IF;
END $$;
