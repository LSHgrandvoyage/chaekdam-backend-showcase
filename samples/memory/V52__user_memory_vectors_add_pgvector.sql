-- 원본 REAL[]를 유지하고 쓰기 시 vector 열을 함께 갱신한다.
-- 기존 행은 backfill.sql로 채운다.

CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE user_memory_vectors ADD COLUMN embedding_pgv vector(384);

CREATE FUNCTION user_memory_vectors_sync_pgv() RETURNS trigger
LANGUAGE plpgsql AS
$$
BEGIN
    NEW.embedding_pgv := NEW.embedding::vector(384);
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_user_memory_vectors_sync_pgv
    BEFORE INSERT OR UPDATE ON user_memory_vectors
    FOR EACH ROW EXECUTE FUNCTION user_memory_vectors_sync_pgv();

COMMENT ON COLUMN user_memory_vectors.embedding_pgv IS
    'REAL[]에서 동기화한 벡터. NULL은 backfill 전 행이다';
