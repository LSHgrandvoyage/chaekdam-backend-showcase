// Readable source excerpt from PR #63, commit ad87a6ea56dc4d48c75ae090e3644794c6ba76d6.
// Surrounding types and application dependencies are intentionally omitted.
// See docs/source-map.md for extraction scope.

  public SendUtteranceResponse sendUtterance(
      Long userId, String bookIdParam, SendUtteranceRequest request) {

    // ① 책 소유권 검증: 없는 책과 남의 책을 같은 404로 합친다.
    //     가르면 "그 id의 책이 존재하는가"가 새어 나간다
    Book book = requireOwnedBook(userId, bookIdParam);

    String content = request.content() == null ? "" : request.content().trim();
    if (content.isEmpty()) {
      throw new ApiException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          ConversationErrorCode.UTTERANCE_CONTENT_EMPTY,
          "보낼 말을 입력해 주세요.");
    }

    // ② 멱등: 갈래가 둘이다.
    //
    //     (a) 앞선 시도가 **끝까지** 갔다 → 그때의 두 발화를 그대로 돌려준다(진짜 멱등).
    //     (b) 사용자 발화만 있고 응답이 없다 → 앞선 시도가 ⑤에서 죽은 것이다.
    //         **여기서 502를 내면 재시도가 영원히 갇힌다** — AI를 다시 부를 기회가 없어져
    //         FR-036("같은 키로 재시도하면 이어진다")이 깨진다. 저장을 건너뛰고 ④부터 잇는다.
    Optional<Utterance> alreadySent =
        utteranceRepository.findByBookIdAndClientMessageId(book.getId(), request.clientMessageId());

    Utterance userUtterance;
    if (alreadySent.isPresent()) {
      Optional<Utterance> previousReply = findReplyAfter(book.getId(), alreadySent.get().getId());
      if (previousReply.isPresent()) {
        return toResponse(alreadySent.get(), previousReply.get()); // (a)
      }
      userUtterance = alreadySent.get(); // (b) 이어서 진행 — 중복 저장하지 않는다
    } else {
      // ③ 사용자 발화를 먼저 확정 저장한다. 여기까지가 되돌아가지 않는 지점.
      userUtterance = save(book.getId(), UtteranceSpeaker.USER, content, request.clientMessageId());
    }

    // ④ 최근 N턴 + 토큰 상한으로 이력을 조립한다
    List<AiRequests.Utterance> history = buildWindow(book.getId());

    // ⑤ AI 호출: 실패하면 502가 나가고 ③은 남아있음(앱이 같은 키로 재시도)
    String reply =
        aiClient.generateReply(
            new AiRequests.ReplyRequest(
                persona(userId),
                nickname(userId),
                new AiRequests.Book(book.getTitle(), book.getAuthor()),
                history));

    // ⑥ 파트너 응답 저장: 멱등 키가 없다(클라이언트가 보낸 발화가 아니다)
    Utterance partnerUtterance = save(book.getId(), UtteranceSpeaker.PARTNER, reply, null);

    return toResponse(userUtterance, partnerUtterance);
  }
