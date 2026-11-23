-- trigger 활성 여부와 이관 누락, 값 불일치를 집계한다.

SELECT
    EXISTS (
        SELECT 1 FROM pg_trigger t
         WHERE t.tgrelid = 'user_memory_vectors'::regclass
           AND t.tgname = 'trg_user_memory_vectors_sync_pgv'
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
