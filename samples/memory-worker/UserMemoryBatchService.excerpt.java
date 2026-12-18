// 책담 PR #539 발췌. 원본 경로와 범위: docs/source-map.md

  // 한 사용자의 실패 뒤에도 다른 사용자를 처리한다.
  public Map<Outcome, Integer> runRound() {
    Map<Outcome, Integer> outcomes = new LinkedHashMap<>();
    if (!gate.enabled()) {
      return outcomes;
    }
    long started = System.nanoTime();
    try {
      discovery.discoverRound();
    } catch (RuntimeException e) {
      log.warn(
          "event=user_memory_worker phase=discovery status=round_failed error={}",
          e.getClass().getSimpleName());
    }
    List<Long> users = repository.usersWithWork(properties.usersPerRound(), gate.privacyVersion());
    for (Long userId : users) {
      Outcome outcome;
      try {
        outcome = runOne(userId);
      } catch (RuntimeException e) {
        log.warn(
            "event=user_memory_worker phase=memory status=batch outcome=crashed error={}",
            e.getClass().getSimpleName());
        outcome = Outcome.FAILED;
      }
      outcomes.merge(outcome, 1, Integer::sum);
    }
    if (!users.isEmpty()) {
      log.info(
          "event=user_memory_worker phase=memory status=round selected={} committed={}"
              + " empty_done={} failed={} stale={} skipped={} duration_ms={}",
          users.size(),
          outcomes.getOrDefault(Outcome.COMMITTED, 0),
          outcomes.getOrDefault(Outcome.EMPTY_DONE, 0),
          outcomes.getOrDefault(Outcome.FAILED, 0),
          outcomes.getOrDefault(Outcome.STALE, 0),
          outcomes.getOrDefault(Outcome.SKIPPED, 0),
          TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }
    return outcomes;
  }

  // 사용자별 소유권을 얻고 실행 토큰을 발급한다.
  Optional<BatchSnapshot> claim(long userId) {
    String privacyVersion = gate.privacyVersion();
    return tx.execute(
        status -> {
          Optional<SyncState> locked = repository.lockState(userId);
          if (locked.isEmpty() || locked.get().leaseActive()) {
            return Optional.<BatchSnapshot>empty();
          }
          SyncState state = locked.get();
          if (!repository.hasConsent(userId, privacyVersion)) {
            return Optional.<BatchSnapshot>empty();
          }

          repository.resetProcessing(userId);

          List<InputRow> pending = repository.pendingInputs(userId, properties.batchSize());
          List<InputRow> batch = new ArrayList<>();
          int chars = 0;
          for (InputRow input : pending) {

            if (!input.available()) {
              break;
            }

            int cost = input.contentLength() * 2;
            if (!batch.isEmpty()
                && (chars + cost > properties.batchMaxChars()
                    || input.attempts() >= ISOLATE_AFTER_ATTEMPTS)) {
              break;
            }
            chars += cost;
            batch.add(input);

            if (input.attempts() >= ISOLATE_AFTER_ATTEMPTS) {
              break;
            }
          }
          if (batch.isEmpty()) {
            if (pending.isEmpty() && repository.countUnfinished(userId, List.of()) == 0) {
              repository.setInitialStatus(userId, "ready");
            }
            return Optional.<BatchSnapshot>empty();
          }

          List<SourceSnapshot> sources =
              repository.batchSources(userId, batch.stream().map(InputRow::utteranceId).toList());
          Map<Long, String> hashes = new HashMap<>();
          sources.forEach(source -> hashes.put(source.utteranceId(), source.sourceHash()));
          List<Long> stale =
              batch.stream()
                  .filter(
                      input -> !input.sourceHash().trim().equals(hashes.get(input.utteranceId())))
                  .map(InputRow::utteranceId)
                  .toList();
          if (!stale.isEmpty()) {

            repository.deleteInputs(userId, stale);
            return Optional.<BatchSnapshot>empty();
          }

          UUID token = UUID.randomUUID();
          repository.markProcessing(batch.stream().map(InputRow::id).toList(), token);
          String initial = "ready".equals(state.initialStatus()) ? "ready" : "processing";
          repository.acquireLease(userId, token, properties.lease(), initial);
          return Optional.of(
              new BatchSnapshot(
                  userId,
                  token,
                  state.generation(),
                  state.version() + 1,
                  List.copyOf(batch),
                  List.copyOf(sources)));
        });
  }

  // 실패한 입력을 보존하고 재시도 시각을 기록한다.
  private void fail(BatchSnapshot snapshot, String code) {
    try {
      tx.executeWithoutResult(
          status -> {

            Optional<SyncState> state = repository.lockExistingState(snapshot.userId());
            if (state.isEmpty() || !snapshot.token().equals(state.get().leaseToken())) {
              return;
            }
            repository.markFailed(snapshot.userId(), snapshot.token(), code, properties.backoff());
            String initial = "ready".equals(state.get().initialStatus()) ? null : "failed";
            repository.releaseLease(snapshot.userId(), snapshot.token(), initial);
          });
    } catch (RuntimeException e) {

      log.warn(
          "event=user_memory_worker phase=memory status=failure_bookkeeping_failed error={}",
          e.getClass().getSimpleName());
    }
  }
