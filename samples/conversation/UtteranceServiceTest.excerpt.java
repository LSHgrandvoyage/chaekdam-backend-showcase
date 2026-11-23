// 책담 핵심 코드 발췌. 출처: docs/source-map.md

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
    verify(aiClient, never()).generateReply(any());
  }

  // 입력만 저장된 요청은 응답 생성부터 재개한다.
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

    assertThat(response.partnerUtterance().content()).isEqualTo("어떤 대목이었어?");

    assertThat(response.userUtterance().id()).isEqualTo("50");

    ArgumentCaptor<Utterance> saved = ArgumentCaptor.forClass(Utterance.class);
    verify(utteranceRepository, times(1)).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getSpeaker()).isEqualTo(UtteranceSpeaker.PARTNER);
  }

  // 실제 DB 롤백이 아닌 저장 호출 순서를 검증한다.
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
