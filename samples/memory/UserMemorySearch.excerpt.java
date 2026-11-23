// Readable source excerpt from PR #528, commit 5a3830c6c759053d4a0f7d4d36d7f4213b948406.
// Surrounding types and application dependencies are intentionally omitted.
// See docs/source-map.md for extraction scope.

  List<Hit> rank(
      long userId, float[] query, String model, String version, boolean activeOnly, long deadline) {
    if (properties.backend() == UserMemoryProperties.SearchBackend.PGVECTOR) {
      return rankInDatabase(userId, query, model, version, activeOnly, deadline);
    }
    return rank(userId, query, model, version, activeOnly);
  }

  /** pgvector 정확 순위(#526). 대상 행에 backfill 누락이 있거나 SQL이 실패·상한 초과면 예외다 — Java 순위로 다시 하지 않는다 */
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

  /** Java 순위(종전 경로, 복귀용). REAL[]를 커서로 흘려 읽어 double로 내적한다 */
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
