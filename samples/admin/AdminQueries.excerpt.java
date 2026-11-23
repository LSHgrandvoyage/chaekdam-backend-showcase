// Readable source excerpt from PR #487, commit fa22bfd1ad754c0127602476de306efccabbaa89.
// Surrounding types and application dependencies are intentionally omitted.
// See docs/source-map.md for extraction scope.

  /** 한 쪽의 크기. 화면의 쪽 번호가 이 값으로 계산된다 */
  public static final int PAGE_SIZE = 30;

  /**
   * 사용자 목록의 한 쪽 (#399).
   *
   * <p><b>먼저 자르고 그다음에 센다.</b> 안쪽 조회가 조건·정렬·{@code LIMIT}으로 사용자 30명을 고르고, 바깥이 그 30명에 대해서만
   * 책·발화·문장·사진을 센다. {@code LIMIT}이 걸린 안쪽 조회는 바깥과 합쳐지지 않으므로 집계가 전체 인원만큼 도는 일이 없다.
   *
   * <p>정렬은 가입 시각 내림차순이고 <b>id가 보조 기준</b>이다 — 같은 시각에 가입한 사람이 쪽 경계에서 겹치거나 빠지지 않는다.
   *
   * @param keyword 닉네임·이메일의 일부 또는 사용자 ID 전체(앞의 {@code #}은 뗀다). 비었으면 조건 없음
   * @param admin {@code true}=운영자만 · {@code false}=일반만 · {@code null}=전체
   */
  public AdminUserPage users(int page, String keyword, Boolean admin) {
    StringBuilder where = new StringBuilder(" WHERE TRUE");
    List<Object> args = new ArrayList<>();
    if (admin != null) {
      where.append(" AND u.admin = ?");
      args.add(admin);
    }
    String trimmed = keyword == null ? "" : keyword.trim();
    if (!trimmed.isEmpty()) {
      String pattern = "%" + escapeLikeWildcards(trimmed) + "%";
      where.append(" AND (u.nickname ILIKE ? ESCAPE '\\' OR u.email ILIKE ? ESCAPE '\\'");
      args.add(pattern);
      args.add(pattern);
      Long id = idOf(trimmed);
      if (id != null) {
        where.append(" OR u.id = ?");
        args.add(id);
      }
      where.append(")");
    }

    Long total =
        jdbc.queryForObject("SELECT COUNT(*) FROM users u" + where, Long.class, args.toArray());

    List<Object> pageArgs = new ArrayList<>(args);
    pageArgs.add(PAGE_SIZE);
    pageArgs.add((long) page * PAGE_SIZE);
    List<AdminUserSummary> items =
        jdbc.query(
            """
            SELECT p.id, p.nickname, p.provider, p.email, p.created_at, p.admin,
                   (SELECT COUNT(*) FROM utterances ut
                      JOIN books b ON b.id = ut.book_id
                     WHERE b.user_id = p.id AND ut.speaker = 'USER') AS conversation_count,
                   (SELECT COUNT(*) FROM books b WHERE b.user_id = p.id) AS book_count,
                   (SELECT COUNT(*) FROM extracted_sentences es
                      JOIN books b ON b.id = es.book_id WHERE b.user_id = p.id) AS sentence_count,
                   (SELECT COUNT(*) FROM reading_records rr
                      JOIN books b ON b.id = rr.book_id
                     WHERE b.user_id = p.id AND rr.photo_url IS NOT NULL) AS photo_count
              FROM (SELECT u.id, u.nickname, u.provider, u.email, u.created_at, u.admin
                      FROM users u
            """
                + where
                + """

                     ORDER BY u.created_at DESC, u.id DESC
                     LIMIT ? OFFSET ?) p
             ORDER BY p.created_at DESC, p.id DESC
            """,
            (rs, i) ->
                new AdminUserSummary(
                    rs.getLong("id"),
                    rs.getString("nickname"),
                    rs.getString("provider"),
                    rs.getString("email"),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getBoolean("admin"),
                    rs.getLong("conversation_count"),
                    rs.getLong("book_count"),
                    rs.getLong("sentence_count"),
                    rs.getLong("photo_count")),
            pageArgs.toArray());
    return new AdminUserPage(items, page, PAGE_SIZE, total == null ? 0 : total);
  }

  /** 검색어가 사용자 ID로 읽히면 그 값. {@code #12}도 12로 읽는다 */
  private static Long idOf(String keyword) {
    String digits = keyword.startsWith("#") ? keyword.substring(1) : keyword;
    if (digits.isEmpty() || digits.length() > 18 || !digits.chars().allMatch(Character::isDigit)) {
      return null;
    }
    return Long.valueOf(digits);
  }

  /** 검색어의 {@code %}·{@code _}·{@code \}를 글자 그대로 찾게 한다 — 쿼리의 {@code ESCAPE '\'}와 짝이다 */
  private static String escapeLikeWildcards(String raw) {
    return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
