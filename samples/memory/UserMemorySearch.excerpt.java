// 책담 핵심 코드 발췌. 출처: docs/source-map.md

  List<Hit> rank(
      long userId, float[] query, String model, String version, boolean activeOnly, long deadline) {
    if (properties.backend() == UserMemoryProperties.SearchBackend.PGVECTOR) {
      return rankInDatabase(userId, query, model, version, activeOnly, deadline);
    }
    return rank(userId, query, model, version, activeOnly);
  }

  // DB 검색 실패 시 Java 검색을 자동 재시도하지 않는다.
  private List<Hit> rankInDatabase(
      long userId, float[] query, String model, String version, boolean activeOnly, long deadline) {
    List<UserMemoryRepository.RankedMemory> ranked =
        readTx.execute(
            status ->
                repository.rankByPgvector(
                    userId, query, model, version, activeOnly, remaining(deadline)));
    List<Hit> hits = new ArrayList<>(ranked == null ? 0 : ranked.size());
    if (ranked != null) {
      ranked.forEach(row -> hits.add(new Hit(row.memoryId(), row.logicalId(), row.score())));
    }
    return hits;
  }

  // 설정을 되돌렸을 때 사용하는 기존 REAL[] 검색 경로.
  List<Hit> rank(long userId, float[] query, String model, String version, boolean activeOnly) {
    Map<UUID, Hit> best = new HashMap<>();
    readTx.executeWithoutResult(
        status ->
            repository.streamVectors(
                userId,
                model,
                version,
                activeOnly,
                (memoryId, logicalId, memoryStatus, values) -> {
                  if (values.length != query.length) {
                    return;
                  }
                  double score = dot(query, values);
                  Hit current = best.get(logicalId);
                  if (current == null || score > current.score()) {
                    best.put(logicalId, new Hit(memoryId, logicalId, score));
                  }
                }));
    List<Hit> hits = new ArrayList<>(best.values());
    hits.sort(
        Comparator.comparingDouble(Hit::score)
            .reversed()
            .thenComparing(hit -> hit.memoryId().toString()));
    return hits;
  }
