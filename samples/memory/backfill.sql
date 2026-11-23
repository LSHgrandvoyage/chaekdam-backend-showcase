-- 102 #526 — 기존 user_memory_vectors 행의 embedding_pgv를 채우는 제한된 backfill (한 번 실행 = 최대 1000행)
--
-- 전제: user-service V52가 적용돼 있다(열 + 동기화 trigger). V52 이후의 새 쓰기·수정은 trigger가 이미
-- 채우므로 이 파일은 V52 이전에 있던 행만 대상이다. 앱 안에는 backfill API·스케줄러가 없다 — 운영자가 이 파일을 반복 실행한다.
--
-- 실행 (자동 커밋 한 문장, 비밀값을 명령줄·로그에 남기지 않는다):
--   psql -v ON_ERROR_STOP=1 -X -q -f infra/sql/user-memory-pgvector-backfill.sql
-- 반복 규칙:
--   이 파일을 실행하고 infra/sql/user-memory-pgvector-verify.sql의 missing이 0이 될 때까지 반복한다.
--   **"UPDATE 0"만으로 끝났다고 판단하지 않는다** — 다른 트랜잭션이 잠근 행은 SKIP LOCKED로 건너뛰므로
--   0이어도 남은 행이 있을 수 있고, 값이 잘못된 행(verify의 invalid_values)은 일부러 건너뛴다.
--   missing > 0인데 계속 0이면 verify의 invalid_* 를 보고 멈춘다(자동 수정하지 않는다).
--
-- 성질:
--   * 키 (memory_id, segment_index) 순으로 아직 NULL인 행만 최대 1000개 고른다 — 이미 채운 행은 다시 쓰지 않는다(재시작·재실행 안전).
--   * FOR UPDATE SKIP LOCKED — 동시에 여러 번 돌려도 같은 행을 두 번 잡거나 앱 쓰기를 오래 막지 않는다.
--   * 값은 REAL[] 정본에서만 만든다. BEFORE UPDATE trigger도 같은 값을 다시 계산한다.
--   * 384차원이 아니거나 NULL 원소·NaN·무한대가 있는 행은 캐스트가 문장 전체를 실패시키므로 고르지 않는다.
--   * 벡터·사용자 정보를 출력하지 않는다(갱신 행 수만 나온다).
WITH picked AS (
    SELECT v.memory_id, v.segment_index
      FROM user_memory_vectors v
     WHERE v.embedding_pgv IS NULL
       AND array_ndims(v.embedding) = 1
       AND cardinality(v.embedding) = 384
       AND NOT EXISTS (
           SELECT 1 FROM unnest(v.embedding) AS e(val)
            WHERE e.val IS NULL OR e.val = 'NaN'::real
               OR e.val = 'Infinity'::real OR e.val = '-Infinity'::real)
     ORDER BY v.memory_id, v.segment_index
     LIMIT 1000
       FOR UPDATE OF v SKIP LOCKED
)
UPDATE user_memory_vectors v
   SET embedding_pgv = v.embedding::vector(384)
  FROM picked p
 WHERE v.memory_id = p.memory_id
   AND v.segment_index = p.segment_index
   AND v.embedding_pgv IS NULL;
