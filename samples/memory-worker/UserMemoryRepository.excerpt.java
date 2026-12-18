// 책담 PR #539 발췌. 원본 경로와 범위: docs/source-map.md

  static final String CURRENT_HASH =
      "user_memory_source_hash(b.user_id, u.book_id, u.speaker, u.created_at, u.content)";

  private static final String CONSENTED =
      "EXISTS (SELECT 1 FROM terms_consents c WHERE c.user_id = %s"
          + " AND c.terms_type = 'PRIVACY' AND c.terms_version = :privacyVersion)";

  // 같은 발화와 원문 상태의 중복 등록을 막는다.
  public int registerUtterance(long userId, long utteranceId, String privacyVersion) {
    return jdbc.update(
        "INSERT INTO user_memory_inputs (user_id, utterance_id, source_hash)"
            + " SELECT b.user_id, u.id, "
            + CURRENT_HASH
            + " FROM utterances u JOIN books b ON b.id = u.book_id"
            + " WHERE u.id = :utteranceId AND b.user_id = :userId AND u.speaker = 'USER' AND "
            + CONSENTED.formatted("b.user_id")
            + " ON CONFLICT (utterance_id, source_hash) DO NOTHING",
        new MapSqlParameterSource("userId", userId)
            .addValue("utteranceId", utteranceId)
            .addValue("privacyVersion", privacyVersion));
  }

  // 원문은 있지만 작업이 없는 입력을 다시 등록한다.
  public int registerMissing(long userId) {
    return jdbc.update(
        "INSERT INTO user_memory_inputs (user_id, utterance_id, source_hash)"
            + " SELECT b.user_id, u.id, "
            + CURRENT_HASH
            + " FROM utterances u JOIN books b ON b.id = u.book_id"
            + " WHERE b.user_id = :userId AND u.speaker = 'USER'"
            + " AND NOT EXISTS (SELECT 1 FROM user_memory_inputs i WHERE i.utterance_id = u.id"
            + " AND i.source_hash = "
            + CURRENT_HASH
            + ") ORDER BY u.created_at, u.id"
            + " ON CONFLICT (utterance_id, source_hash) DO NOTHING",
        new MapSqlParameterSource("userId", userId));
  }

  // 첫 미완료 입력을 실행할 수 있는 사용자만 고른다.
  public List<Long> usersWithWork(int limit, String privacyVersion) {
    return jdbc.queryForList(
        """
        SELECT s.user_id FROM user_memory_sync_states s
         CROSS JOIN LATERAL (
               SELECT i.available_at FROM user_memory_inputs i
                 JOIN utterances u ON u.id = i.utterance_id
                WHERE i.user_id = s.user_id AND i.status IN ('pending', 'processing')
                ORDER BY u.created_at, u.id
                LIMIT 1) head
         WHERE (s.lease_until IS NULL OR s.lease_until < now())
           AND head.available_at <= now()
           AND"""
            + " "
            + CONSENTED.formatted("s.user_id")
            + " ORDER BY s.last_batch_at ASC NULLS FIRST, s.user_id LIMIT :limit",
        new MapSqlParameterSource("limit", limit).addValue("privacyVersion", privacyVersion),
        Long.class);
  }

  // 완료 작업을 제외하고 시간순으로 조회한다.
  public List<InputRow> pendingInputs(long userId, int limit) {
    return jdbc.query(
        """
        SELECT i.id, i.utterance_id, i.source_hash, i.status, i.attempts, i.available_at,
               char_length(u.content) AS content_length, (i.available_at <= now()) AS available
          FROM user_memory_inputs i JOIN utterances u ON u.id = i.utterance_id
         WHERE i.user_id = :userId AND i.status = 'pending'
         ORDER BY u.created_at, u.id
         LIMIT :limit
        """,
        new MapSqlParameterSource("userId", userId).addValue("limit", limit),
        (rs, i) ->
            new InputRow(
                rs.getLong("id"),
                rs.getLong("utterance_id"),
                rs.getString("source_hash"),
                rs.getString("status"),
                rs.getInt("attempts"),
                instant(rs, "available_at"),
                rs.getInt("content_length"),
                rs.getBoolean("available")));
  }

  // 저장 전 사용자 상태를 잠근다.
  public Optional<SyncState> lockExistingState(long userId) {
    MapSqlParameterSource params = new MapSqlParameterSource("userId", userId);
    List<Long> user =
        jdbc.queryForList(
            "SELECT id FROM users WHERE id = :userId FOR KEY SHARE", params, Long.class);
    if (user.isEmpty()) {
      return Optional.empty();
    }
    return jdbc
        .query(
            "SELECT *, (lease_until IS NOT NULL AND lease_until > now()) AS lease_active"
                + " FROM user_memory_sync_states WHERE user_id = :userId FOR UPDATE",
            params,
            (rs, i) -> state(rs))
        .stream()
        .findFirst();
  }

  // 현재 실행이 맡은 입력만 완료한다.
  public int markDone(long userId, UUID token) {
    return jdbc.update(
        "UPDATE user_memory_inputs SET status = 'done', claim_token = NULL, completed_at = now(),"
            + " last_error_code = NULL, updated_at = now()"
            + " WHERE user_id = :userId AND status = 'processing' AND claim_token = :token",
        new MapSqlParameterSource("userId", userId).addValue("token", token));
  }
