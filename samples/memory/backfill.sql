-- 누락된 벡터를 최대 1,000행씩 채운다.
-- 완료 여부는 verify.sql의 누락 및 불일치 수로 확인한다.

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
