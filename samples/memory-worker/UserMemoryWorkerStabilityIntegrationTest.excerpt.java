// 책담 PR #539 발췌. 원본 경로와 범위: docs/source-map.md

  // 재시도 대기 사용자가 다른 사용자의 선정 자리를 차지하지 않는다.
  @Test
  @DisplayName("사용자 한도 1에서 선두가 backoff인 사용자 대신 실행 가능한 다른 사용자를 고른다")
  void blockedHeadUserDoesNotOccupyBoundedSlot() {
    long blocked = newUser(true);
    long runnable = newUser(true);
    long blockedBook = newBook(blocked, "책 A");
    long runnableBook = newBook(runnable, "책 B");
    long head = say(blockedBook, "USER", "먼저 한 말");
    say(blockedBook, "USER", "나중에 한 말");
    say(runnableBook, "USER", "다른 사용자의 말");
    discovery.discoverUser(blocked);
    discovery.discoverUser(runnable);

    jdbc.update(
        "UPDATE user_memory_inputs SET attempts = 1, available_at = now() + interval '5 minutes'"
            + " WHERE utterance_id = ?",
        head);
    jdbc.update(
        "UPDATE user_memory_sync_states SET last_batch_at = now() WHERE user_id = ?", runnable);

    List<Long> picked = memoryRepository.usersWithWork(1, gate.privacyVersion());

    assertThat(picked).containsExactly(runnable);
    assertThat(memoryRepository.usersWithWork(10, gate.privacyVersion())).containsExactly(runnable);

    jdbc.update("UPDATE user_memory_inputs SET available_at = now() WHERE utterance_id = ?", head);
    assertThat(memoryRepository.usersWithWork(1, gate.privacyVersion())).containsExactly(blocked);
  }

  // 누락된 작업을 원문에서 복구한다.
  @Test
  @DisplayName("원문 commit 뒤 저장 경로 등록이 실패해도 새 탐색 인스턴스가 새 대화 없이 복구한다")
  void registrationFailureRecoveredByFreshDiscovery() {
    long user = newUser(true);
    long book = newBook(user, "책 A");
    String said = "등록이 실패한 말";
    long utterance = say(book, "USER", said);
    failInsertsInto("user_memory_inputs");
    try {
      discovery.registerQuietly(user, utterance);
    } finally {
      dropFailTrigger("user_memory_inputs");
    }
    assertThat(count("SELECT count(*) FROM user_memory_inputs WHERE user_id = ?", user)).isZero();

    UserMemoryInputDiscovery fresh =
        new UserMemoryInputDiscovery(
            memoryRepository, invalidator, gate, properties, transactionManager);
    UserMemoryBatchService restarted = newBatchService(fresh);
    reconcileWith(
        request -> List.of(newMemory("등록이 실패했던 말이다.", sourceIdOf(request, said), "등록이 실패한")));
    try {
      assertThat(restarted.runRound()).containsEntry(Outcome.COMMITTED, 1);
    } finally {
      restarted.shutdown();
    }
    assertThat(inputs(user, "done")).isEqualTo(1);
    assertThat(activeMemories(user)).isEqualTo(1);
    assertThat(initialStatus(user)).isEqualTo("ready");
    org.mockito.Mockito.verify(aiClient, org.mockito.Mockito.never()).generateReply(any());
  }

  // 새 실행이 회수한 작업에 예전 토큰으로 저장할 수 없다.
  @Test
  @DisplayName("claim 뒤 실행이 사라지면 새 서비스 인스턴스가 만료 lease를 회수해 처리하고, 옛 token은 반영하지 못한다")
  void abandonedClaimRecoveredByRestartedService() {
    long user = newUser(true);
    long book = newBook(user, "책 A");
    String said = "버려진 실행의 말";
    say(book, "USER", said);
    discovery.discoverUser(user);
    BatchSnapshot abandoned = batchService.claim(user).orElseThrow();
    assertThat(inputs(user, "processing")).isEqualTo(1);
    expireLease(user);

    UserMemoryBatchService restarted = newBatchService(discovery);
    reconcileWith(
        request -> List.of(newMemory("버려진 실행 뒤 처리됐다.", sourceIdOf(request, said), "버려진 실행")));
    try {
      assertThat(restarted.runRound()).containsEntry(Outcome.COMMITTED, 1);
    } finally {
      restarted.shutdown();
    }
    assertThat(inputs(user, "done")).isEqualTo(1);
    assertThatThrownBy(
            () -> committer.commit(abandoned, List.of(), List.of(), null, null, Map.of()))
        .isInstanceOf(UserMemoryCommitter.StaleBatchException.class);
    assertThat(memories(user)).isEqualTo(1);
    assertThat(inputs(user, "done")).isEqualTo(1);
  }

  // 부분 저장을 롤백하고 완료 작업의 중복 반영을 막는다.
  @Test
  @DisplayName("판본·출처·벡터를 쓴 뒤 완료 반영에서 TX가 실패하면 하나도 남지 않고, 재시도는 정확히 한 번 반영된다")
  void failureAfterWritesRollsBackWholeCommit() {
    long user = newUser(true);
    long book = newBook(user, "책 A");
    String said = "완료 직전에 실패한 말";
    say(book, "PARTNER", "어땠어?");
    say(book, "USER", said);
    discovery.discoverUser(user);
    reconcileWith(
        request -> List.of(newMemory("완료 직전에 실패했다.", sourceIdOf(request, said), "완료 직전에")));

    jdbc.execute(
        "CREATE OR REPLACE FUNCTION test_fail_done() RETURNS trigger LANGUAGE plpgsql AS $$"
            + " BEGIN IF NEW.status = 'done' THEN RAISE EXCEPTION 'test_fail_done'; END IF;"
            + " RETURN NEW; END $$");
    jdbc.execute(
        "CREATE TRIGGER test_fail_done BEFORE UPDATE ON user_memory_inputs"
            + " FOR EACH ROW EXECUTE FUNCTION test_fail_done()");
    try {
      assertThat(batchService.runOne(user)).isEqualTo(Outcome.FAILED);
    } finally {
      jdbc.execute("DROP TRIGGER IF EXISTS test_fail_done ON user_memory_inputs");
      jdbc.execute("DROP FUNCTION IF EXISTS test_fail_done()");
    }
    assertThat(memories(user)).isZero();
    assertThat(count("SELECT count(*) FROM user_memory_sources WHERE user_id = ?", user)).isZero();
    assertThat(count("SELECT count(*) FROM user_memory_vectors WHERE user_id = ?", user)).isZero();
    assertThat(inputs(user, "done")).isZero();
    assertThat(inputs(user, "pending")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT last_error_code FROM user_memory_inputs WHERE user_id = ?",
                String.class,
                user))
        .startsWith("internal_");

    jdbc.update("UPDATE user_memory_inputs SET available_at = now() WHERE user_id = ?", user);
    assertThat(batchService.runOne(user)).isEqualTo(Outcome.COMMITTED);
    assertThat(batchService.runOne(user)).isEqualTo(Outcome.SKIPPED);
    assertThat(memories(user)).isEqualTo(1);
    assertThat(count("SELECT count(*) FROM user_memory_sources WHERE user_id = ?", user))
        .isEqualTo(2);
    assertThat(count("SELECT count(*) FROM user_memory_vectors WHERE user_id = ?", user))
        .isEqualTo(1);
    assertThat(inputs(user, "done")).isEqualTo(1);
  }
