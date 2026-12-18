// 책담 PR #539 발췌. 원본 경로와 범위: docs/source-map.md

  // 기억과 완료 상태를 같은 트랜잭션으로 저장한다.
  public CommitResult commit(
      BatchSnapshot snapshot,
      List<LoadedMemory> existing,
      List<ValidProposal> proposals,
      String embeddingModel,
      String embeddingVersion,
      Map<String, List<VectorValidator.Segment>> vectors) {
    return tx.execute(
        status -> {
          long userId = snapshot.userId();
          verifyCurrent(snapshot, existing);

          Map<Long, NewSource> dependencies = new LinkedHashMap<>();
          for (SourceSnapshot source : snapshot.sources()) {
            dependencies.put(
                source.utteranceId(),
                new NewSource(
                    source.utteranceId(),
                    source.bookId(),
                    source.sourceHash(),
                    List.of(),
                    false,
                    true));
          }
          for (LoadedMemory memory : existing) {
            for (MemorySourceRow row : memory.sources()) {
              dependencies.putIfAbsent(
                  row.utteranceId(),
                  new NewSource(
                      row.utteranceId(),
                      row.storedBookId(),
                      row.storedHash(),
                      List.of(),
                      false,
                      true));
            }
          }

          Map<UUID, LoadedMemory> existingById = new HashMap<>();
          existing.forEach(memory -> existingById.put(memory.row().id(), memory));

          int inserted = 0;
          int reused = 0;
          int superseded = 0;
          for (ValidProposal proposal : proposals) {
            List<NewSource> sources = sourcesFor(proposal, dependencies);
            Optional<UUID> duplicate = findDuplicate(userId, proposal, existingById);
            if (duplicate.isPresent()) {

              repository.upsertSources(userId, duplicate.get(), sources);
              reused++;
              continue;
            }
            UUID logicalId;
            int revision;
            List<UUID> previous = new ArrayList<>();
            if (proposal.target() == null) {
              logicalId = UUID.randomUUID();
              revision = 1;
            } else {
              MemoryRow target = existingById.get(proposal.target()).row();
              logicalId = target.logicalId();
              revision = repository.maxRevision(userId, logicalId) + 1;
              previous.add(target.id());
              previous.addAll(proposal.merge());
              superseded += repository.supersede(userId, previous);
            }
            UUID id = UUID.randomUUID();
            repository.insertMemory(
                new MemoryRow(
                    id,
                    userId,
                    logicalId,
                    revision,
                    "active",
                    proposal.kind(),
                    proposal.subject(),
                    proposal.content(),
                    proposal.observedAt(),
                    previous,
                    proposal.changeKind(),
                    snapshot.token(),
                    sources.size(),
                    null));
            repository.upsertSources(userId, id, sources);

            repository.copyMentions(userId, id, previous);
            List<VectorValidator.Segment> segments = vectors.get(proposal.key());
            if (segments == null || segments.isEmpty()) {
              throw new MemoryAiException("embed_missing_id");
            }
            repository.insertVectors(
                userId,
                id,
                embeddingModel,
                embeddingVersion,
                segments.stream()
                    .map(s -> new NewVector(s.index(), s.start(), s.end(), s.values()))
                    .toList());
            inserted++;
          }

          int done = repository.markDone(userId, snapshot.token());
          if (done != snapshot.inputs().size()) {
            throw new StaleBatchException("inputs_changed");
          }
          String initial = repository.countUnfinished(userId, List.of()) == 0 ? "ready" : null;
          repository.releaseLease(userId, snapshot.token(), initial);
          return new CommitResult(inserted, reused, superseded);
        });
  }

  // 토큰, lease와 원문 상태를 저장 직전에 확인한다.
  private void verifyCurrent(BatchSnapshot snapshot, List<LoadedMemory> existing) {
    long userId = snapshot.userId();
    SyncState state =
        repository
            .lockExistingState(userId)
            .orElseThrow(() -> new StaleBatchException("user_gone"));
    if (!snapshot.token().equals(state.leaseToken())) {
      throw new StaleBatchException("lease_lost");
    }

    if (!state.leaseActive()) {
      throw new StaleBatchException("lease_expired");
    }
    if (state.generation() != snapshot.generation()) {
      throw new StaleBatchException("generation_changed");
    }
    if (state.version() != snapshot.version()) {
      throw new StaleBatchException("version_changed");
    }
    Set<Long> processing =
        repository.processingInputs(userId, snapshot.token()).stream()
            .map(InputRow::id)
            .collect(Collectors.toSet());
    Set<Long> claimed = snapshot.inputs().stream().map(InputRow::id).collect(Collectors.toSet());
    if (!processing.equals(claimed)) {
      throw new StaleBatchException("inputs_changed");
    }
    Map<Long, String> current =
        repository.currentHashes(
            userId, snapshot.sources().stream().map(SourceSnapshot::utteranceId).toList());
    for (SourceSnapshot source : snapshot.sources()) {
      if (!source.sourceHash().equals(current.get(source.utteranceId()))) {
        throw new StaleBatchException("source_changed");
      }
    }
    for (InputRow input : snapshot.inputs()) {
      if (!input.sourceHash().trim().equals(current.get(input.utteranceId()))) {
        throw new StaleBatchException("source_changed");
      }
    }
    if (!existing.isEmpty()) {
      Map<UUID, LoadedMemory> reloaded = new HashMap<>();
      repository
          .loadMemories(userId, existing.stream().map(memory -> memory.row().id()).toList())
          .forEach(memory -> reloaded.put(memory.row().id(), memory));
      for (LoadedMemory before : existing) {
        LoadedMemory now = reloaded.get(before.row().id());
        if (now == null
            || !now.valid()
            || !"active".equals(now.row().status())
            || !sourceKey(now).equals(sourceKey(before))) {
          throw new StaleBatchException("existing_changed");
        }
      }
    }
  }
