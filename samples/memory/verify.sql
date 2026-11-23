-- 102 #526 — embedding_pgv backfill·동기화 상태 확인 (읽기 전용 SELECT 한 문장)
--
-- 실행 (읽기 전용 세션으로):
--   PGOPTIONS='-c default_transaction_read_only=on' psql -v ON_ERROR_STOP=1 -X -f infra/sql/user-memory-pgvector-verify.sql
--
-- 집계 수만 출력한다 — 벡터 값·memory/user id·기억 내용은 출력하지 않는다.
--
-- 검색 backend를 pgvector로 바꾸기 전 조건: sync_trigger_enabled = true, missing = 0, mismatched = 0,
-- invalid_dimensions = 0, invalid_values = 0. missing이 0이 아니면 backfill을 더 반복한다. missing이 남았는데
-- backfill이 "UPDATE 0"만 반복하면 invalid_*(또는 오래 잠긴 행)를 확인하고 멈춘다. missing이 남은 채로 pgvector 검색을 켜면
-- 그 행을 가진 사용자의 기억 검색은 빈 결과가 아니라 실패(unavailable)가 된다.
SELECT
    EXISTS (
        SELECT 1 FROM pg_trigger t
         WHERE t.tgrelid = 'user_memory_vectors'::regclass
           AND t.tgname = 'trg_user_memory_vectors_sync_pgv'
           -- O(origin)·A(always)만 일반 앱 쓰기에서 돈다. R(replica 전용)·D(꺼짐)는 동기화하지 않는다
           AND t.tgenabled IN ('O', 'A')
    )                                                                    AS sync_trigger_enabled,
    count(*)                                                             AS total_rows,
    count(*) FILTER (WHERE v.embedding_pgv IS NULL)                      AS missing,
    count(*) FILTER (WHERE v.embedding_pgv IS NOT NULL
                       AND v.embedding_pgv::real[] IS DISTINCT FROM v.embedding)
                                                                         AS mismatched,
    count(*) FILTER (WHERE array_ndims(v.embedding) IS DISTINCT FROM 1
                        OR cardinality(v.embedding) <> 384
                        OR (v.embedding_pgv IS NOT NULL AND vector_dims(v.embedding_pgv) <> 384))
                                                                         AS invalid_dimensions,
    count(*) FILTER (WHERE EXISTS (
                        SELECT 1 FROM unnest(v.embedding) AS e(val)
                         WHERE e.val IS NULL OR e.val = 'NaN'::real
                            OR e.val = 'Infinity'::real OR e.val = '-Infinity'::real))
                                                                         AS invalid_values
  FROM user_memory_vectors v;
