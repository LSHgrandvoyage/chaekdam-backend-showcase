// 책담 핵심 코드 발췌. 출처: docs/source-map.md

  public static final int PAGE_SIZE = 30;

  // 페이지에 포함된 사용자만 집계하며, 같은 가입 시각은 ID로 정렬한다.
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

  // 숫자 앞의 #을 허용한다.
  private static Long idOf(String keyword) {
    String digits = keyword.startsWith("#") ? keyword.substring(1) : keyword;
    if (digits.isEmpty() || digits.length() > 18 || !digits.chars().allMatch(Character::isDigit)) {
      return null;
    }
    return Long.valueOf(digits);
  }

  // LIKE 와일드카드를 입력 문자로 검색한다.
  private static String escapeLikeWildcards(String raw) {
    return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }
