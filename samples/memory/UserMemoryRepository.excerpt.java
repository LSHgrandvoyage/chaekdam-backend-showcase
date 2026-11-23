// Readable source excerpt from PR #528, commit 5a3830c6c759053d4a0f7d4d36d7f4213b948406.
// Surrounding types and application dependencies are intentionally omitted.
// See docs/source-map.md for extraction scope.

  public record RankedMemory(UUID memoryId, UUID logicalId, double score) {}

  /** backfill이 끝나지 않은 벡터가 검색 대상에 있다. 빈/부분 결과로 숨기지 않는다 */
  public static final class VectorBackfillIncompleteException extends IllegalStateException {
    public VectorBackfillIncompleteException() {
      super("user_memory_vector_backfill_incomplete");
    }
  }

  /**
   * pgvector 정확 순위(#526, #524와 같은 SQL). 필터는 {@link #streamVectors}와 같다 — 사용자·모델·판본·activeOnly·출처 수를
   * 순위 전에 SQL에서 거른다. logical마다 최고 구간 판본 하나, 점수는 float 내적 {@code -(a <#> q)}, 같은 점수는 memory UUID
   * 문자열의 C 정렬이다.
   *
   * <p>질의 벡터 텍스트는 스칼라 부분질의(InitPlan) 안에서 캐스트한다 — generic plan에서도 실행당 한 번만 vector로 읽는다. 저장 벡터는 돌려주지
   * 않는다(ID·점수만).
   *
   * <p>{@code embedding_pgv}가 NULL인 대상 행(backfill 미완)은 {@code DESC NULLS FIRST}로 맨 앞에 오며, 보이면
   * {@link VectorBackfillIncompleteException}이다.
   */
  static final String PGVECTOR_RANK_SQL =
      "SELECT memory_id, logical_id, score FROM ("
          + " SELECT DISTINCT ON (m.logical_id) v.memory_id, m.logical_id,"
          + " -(v.embedding_pgv <#> (SELECT CAST(:query AS vector(384)))) AS score"
          + " FROM user_memory_vectors v"
          + " JOIN user_memories m ON m.id = v.memory_id AND m.user_id = v.user_id"
          + " WHERE v.user_id = :userId AND v.embedding_model = :model"
          + " AND v.embedding_version = :version%s"
          + " AND m.source_count = (SELECT count(*) FROM user_memory_sources s"
          + " WHERE s.memory_id = m.id)"
          + " ORDER BY m.logical_id, score DESC NULLS FIRST, v.memory_id::text COLLATE \"C\""
          + ") best ORDER BY score DESC NULLS FIRST, memory_id::text COLLATE \"C\"";

  static String pgvectorRankSql(boolean activeOnly) {
    return String.format(PGVECTOR_RANK_SQL, activeOnly ? " AND m.status = 'active'" : "");
  }

  /**
   * {@link #PGVECTOR_RANK_SQL}을 {@code timeout} 안에서 실행한다. <b>트랜잭션 안에서 불러야 한다</b> — 상한은 {@code SET
   * LOCAL statement_timeout}이라 트랜잭션이 끝나면 풀 연결에 남지 않는다. 상한에 걸리면 {@link QueryTimeoutException}(원인
   * {@link SQLTimeoutException})이다. 재시도하지 않는다.
   */
  public List<RankedMemory> rankByPgvector(
      long userId,
      float[] query,
      String model,
      String version,
      boolean activeOnly,
      Duration timeout) {
    long millis = timeout.toMillis();
    if (millis <= 0) {
      throw new QueryTimeoutException(
          "user_memory_search_deadline", new SQLTimeoutException("deadline", "57014"));
    }
    jdbc.getJdbcTemplate()
        .queryForObject(
            "SELECT set_config('statement_timeout', ?, true)", String.class, millis + "ms");
    try {
      return jdbc.query(
          pgvectorRankSql(activeOnly),
          new MapSqlParameterSource("userId", userId)
              .addValue("query", vectorLiteral(query))
              .addValue("model", model)
              .addValue("version", version),
          (rs, i) -> {
            double score = rs.getDouble("score");
            if (rs.wasNull()) {
              throw new VectorBackfillIncompleteException();
            }
            return new RankedMemory(
                rs.getObject("memory_id", UUID.class),
                rs.getObject("logical_id", UUID.class),
                score);
          });
    } catch (DataAccessException e) {
      if (e.getMostSpecificCause() instanceof SQLException sql
          && QUERY_CANCELED.equals(sql.getSQLState())) {
        throw new QueryTimeoutException(
            "user_memory_search_timeout", new SQLTimeoutException("statement_timeout", sql));
      }
      throw e;
    }
  }

  /** PostgreSQL query_canceled — statement_timeout·취소 요청 */
  private static final String QUERY_CANCELED = "57014";

  /** pgvector 텍스트 표기. {@link Float#toString}은 같은 float로 되읽히는 최단 표기라 값이 바뀌지 않는다 */
  static String vectorLiteral(float[] values) {
    StringBuilder builder = new StringBuilder(values.length * 12).append('[');
    for (int i = 0; i < values.length; i++) {
      if (i > 0) {
        builder.append(',');
      }
      builder.append(values[i]);
    }
    return builder.append(']').toString();
  }
