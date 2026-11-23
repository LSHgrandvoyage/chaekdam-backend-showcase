-- 102 #526 — 사용자 기억 벡터의 pgvector 열과 원자적 동기화 (specs/102-memory-context/pgvector-adoption-plan.md)
--
-- 정본은 계속 V49의 REAL[] embedding이다. 이 마이그레이션은 그것을 지우거나 바꾸지 않는다 —
-- Java 검색(USER_MEMORY_SEARCH_BACKEND=java, 기본)으로 언제든 되돌아갈 수 있어야 한다.
--
-- * embedding_pgv는 nullable로 더한다. 기존 행은 NULL로 남는다 — 테이블 rewrite나 자동 backfill을
--   하지 않는다. 기존 행은 배포 뒤 infra/sql/user-memory-pgvector-backfill.sql을 누락 0까지 반복해 채운다.
-- * BEFORE INSERT OR UPDATE trigger가 언제나 REAL[]에서 embedding_pgv를 다시 만든다. 그래서
--   이 열을 모르는 구 앱 writer·복귀한 앱도 새 행을 빠뜨리지 않고, embedding_pgv만 직접 고치는
--   UPDATE도 REAL[]와 어긋날 수 없다(덮어쓴다). 같은 행 같은 문장 안이라 원자적이다.
-- * Flyway가 PostgreSQL 마이그레이션을 한 트랜잭션으로 돌린다 — 확장·열·함수·trigger가 함께
--   생기거나 함께 없다. 확장을 만들 권한이나 vector 확장 자체가 없으면 실패한다(조용히 건너뛰지 않는다).

CREATE EXTENSION IF NOT EXISTS vector;

ALTER TABLE user_memory_vectors ADD COLUMN embedding_pgv vector(384);

CREATE FUNCTION user_memory_vectors_sync_pgv() RETURNS trigger
LANGUAGE plpgsql AS
$$
BEGIN
    -- REAL[]가 정본이다. 384차원·NULL 원소·NaN/무한대는 캐스트가 거절해 문장 전체가 실패한다
    NEW.embedding_pgv := NEW.embedding::vector(384);
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_user_memory_vectors_sync_pgv
    BEFORE INSERT OR UPDATE ON user_memory_vectors
    FOR EACH ROW EXECUTE FUNCTION user_memory_vectors_sync_pgv();

COMMENT ON COLUMN user_memory_vectors.embedding_pgv IS
    'embedding(REAL[])의 pgvector 사본(#526). trigger가 쓰기마다 동기화한다. NULL은 backfill 전 기존 행이다';
