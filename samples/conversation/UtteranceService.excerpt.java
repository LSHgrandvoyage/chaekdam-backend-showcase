// 책담 핵심 코드 발췌. 출처: docs/source-map.md

  public SendUtteranceResponse sendUtterance(
      Long userId, String bookIdParam, SendUtteranceRequest request) {
    // 없는 책과 타인 소유의 책은 모두 404로 처리한다.
    Book book = requireOwnedBook(userId, bookIdParam);

    String content = request.content() == null ? "" : request.content().trim();
    if (content.isEmpty()) {
      throw new ApiException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          ConversationErrorCode.UTTERANCE_CONTENT_EMPTY,
          "보낼 말을 입력해 주세요.");
    }

    Optional<Utterance> alreadySent =
        utteranceRepository.findByBookIdAndClientMessageId(book.getId(), request.clientMessageId());

    Utterance userUtterance;
    if (alreadySent.isPresent()) {
      Optional<Utterance> previousReply = findReplyAfter(book.getId(), alreadySent.get().getId());
      if (previousReply.isPresent()) {
        return toResponse(alreadySent.get(), previousReply.get());
      }
      // 응답이 없으면 기존 입력으로 이어서 처리한다.
      userUtterance = alreadySent.get();
    } else {
      // AI 호출이 실패해도 입력이 남도록 먼저 저장한다.
      userUtterance = save(book.getId(), UtteranceSpeaker.USER, content, request.clientMessageId());
    }

    List<AiRequests.Utterance> history = buildWindow(book.getId());

    String reply =
        aiClient.generateReply(
            new AiRequests.ReplyRequest(
                persona(userId),
                nickname(userId),
                new AiRequests.Book(book.getTitle(), book.getAuthor()),
                history));

    Utterance partnerUtterance = save(book.getId(), UtteranceSpeaker.PARTNER, reply, null);

    return toResponse(userUtterance, partnerUtterance);
  }
