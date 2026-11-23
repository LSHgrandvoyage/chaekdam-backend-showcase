// Readable source excerpt from PR #63, commit ad87a6ea56dc4d48c75ae090e3644794c6ba76d6.
// Surrounding types and application dependencies are intentionally omitted.
// See docs/source-map.md for extraction scope.

  @Test
  @DisplayName("같은 clientMessageId면 저장하지 않고 그때의 두 발화를 돌려준다")
  void isIdempotentOnSameClientMessageId() {
    Utterance alreadySaved =
        Utterance.builder()
            .id(50L)
            .bookId(BOOK_ID)
            .speaker(UtteranceSpeaker.USER)
            .content("보낸 말")
            .clientMessageId("c1")
            .build();
    Utterance previousReply =
        Utterance.builder()
            .id(51L)
            .bookId(BOOK_ID)
            .speaker(UtteranceSpeaker.PARTNER)
            .content("그때의 답")
            .build();
    when(utteranceRepository.findByBookIdAndClientMessageId(BOOK_ID, "c1"))
        .thenReturn(Optional.of(alreadySaved));
    when(utteranceRepository.findByBookIdAndIdGreaterThanOrderByIdAsc(eq(BOOK_ID), eq(50L), any()))
        .thenReturn(List.of(previousReply));

    SendUtteranceResponse response =
        service.sendUtterance(USER_ID, BOOK_ID_PARAM, request("보낸 말", "c1"));

    assertThat(response.partnerUtterance().content()).isEqualTo("그때의 답");
    verify(utteranceRepository, never()).saveAndFlush(any());
    verify(aiClient, never()).generateReply(any()); // AI를 다시 부르지 않는다 — 비용이다
  }

  /**
   * <b>앞선 시도가 AI에서 죽어 사용자 발화만 남은 경우 — 재시도가 이어져야 한다.</b>
   *
   * <p>구현 초안은 여기서 502를 냈고 이 테스트가 그 동작을 고정하고 있었는데, <b>실기 검증에서 재시도가 영원히 갇히는 것이 드러났다</b>(2026-08-07).
   * AI를 다시 부를 기회가 없어 FR-036("같은 키로 재시도하면 이어진다")이 깨진다.
   *
   * <p>올바른 동작: 사용자 발화를 <b>다시 저장하지 않고</b> 이력 조립부터 이어서 응답을 만든다.
   */
  @Test
  @DisplayName("사용자 발화만 남은 상태에서 재시도하면 중복 없이 이어진다")
  void resumesWhenPreviousAttemptDiedAtAi() {
    Utterance orphan =
        Utterance.builder()
            .id(50L)
            .bookId(BOOK_ID)
            .speaker(UtteranceSpeaker.USER)
            .content("보낸 말")
            .clientMessageId("c1")
            .build();
    when(utteranceRepository.findByBookIdAndClientMessageId(BOOK_ID, "c1"))
        .thenReturn(Optional.of(orphan));
    when(utteranceRepository.findByBookIdAndIdGreaterThanOrderByIdAsc(eq(BOOK_ID), eq(50L), any()))
        .thenReturn(List.of());

    SendUtteranceResponse response =
        service.sendUtterance(USER_ID, BOOK_ID_PARAM, request("보낸 말", "c1"));

    // 502가 아니라 응답이 만들어진다
    assertThat(response.partnerUtterance().content()).isEqualTo("어떤 대목이었어?");
    // 사용자 발화는 그대로 쓴다 — 다시 저장하지 않는다
    assertThat(response.userUtterance().id()).isEqualTo("50");

    ArgumentCaptor<Utterance> saved = ArgumentCaptor.forClass(Utterance.class);
    verify(utteranceRepository, times(1)).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getSpeaker()).isEqualTo(UtteranceSpeaker.PARTNER);
  }

  // ── 보존 (FR-046) ─────────────────────────────────────────────────────

  /**
   * <b>이 테스트가 트랜잭션 분리를 지킨다.</b> 서비스에 {@code @Transactional}이 붙으면 AI 실패 시 사용자 발화 저장이 롤백되는데, 여기서는 저장이
   * 실제로 호출됐는지를 본다.
   *
   * <p>단위 테스트라 롤백 자체를 재연하지는 못한다 — 다만 <b>순서</b>(저장이 AI 호출보다 먼저)를 고정해 두면, 누군가 순서를 뒤집어 "AI 성공 후에 저장"으로
   * 바꾸는 회귀를 잡는다.
   */
  @Test
  @DisplayName("AI가 실패해도 사용자 발화는 이미 저장된 뒤다")
  void keepsUserUtteranceWhenAiFails() {
    when(aiClient.generateReply(any()))
        .thenThrow(
            new ApiException(
                HttpStatus.BAD_GATEWAY, ConversationErrorCode.AI_REPLY_FAILED, "실패했어요."));

    assertThatThrownBy(() -> service.sendUtterance(USER_ID, BOOK_ID_PARAM, request("보낸 말", "c1")))
        .isInstanceOf(ApiException.class);

    ArgumentCaptor<Utterance> saved = ArgumentCaptor.forClass(Utterance.class);
    verify(utteranceRepository, times(1)).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getSpeaker()).isEqualTo(UtteranceSpeaker.USER);
    assertThat(saved.getValue().getContent()).isEqualTo("보낸 말");

    org.mockito.InOrder order = inOrder(utteranceRepository, aiClient);
    order.verify(utteranceRepository).saveAndFlush(any());
    order.verify(aiClient).generateReply(any());
  }
