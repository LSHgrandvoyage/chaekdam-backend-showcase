// 책담 핵심 코드 발췌. 출처: docs/source-map.md

  public record RankedMemory(UUID memoryId, UUID logicalId, double score) {}

  // 이관되지 않은 벡터를 빈 검색 결과로 숨기지 않는다.
  public static final class VectorBackfillIncompleteException extends IllegalStateException {
    public VectorBackfillIncompleteException() {
      super("user_memory_vector_backfill_incomplete");
    }
  }

  // 사용자와 모델 조건으로 필터링하고 logical ID별 최고 점수 판본을 고른다.
  // 질의 벡터는 실행당 한 번 변환하고 ID와 점수만 반환한다.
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

  // 트랜잭션 안에서 호출하며 쿼리 제한시간을 해당 트랜잭션에만 적용한다.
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

  // PostgreSQL의 쿼리 취소 상태 코드.
  private static final String QUERY_CANCELED = "57014";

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
