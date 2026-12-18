# 04. 기억 갱신 순서와 재시도 멱등성

대화 원문에서 사용자 기억을 갱신하는 작업에서, 재시도를 기다리는 사용자가 반복 선정돼 다른 사용자의 처리가 밀리는 오류를 수정했습니다. 작업 누락, 실행 중단, 저장 중 실패도 재현해 복구 후 DB 상태를 확인했습니다.

PR [#539](https://github.com/ASM-1st/chaekdam-mvp/pull/539)의 고정 커밋 기준입니다. 아래 코드는 기존 기억 저장 설계와 이 PR에서 보완한 선정·복구 검증을 함께 보여줍니다.

## 먼저 볼 코드

| 순서 | 확인할 질문 | 핵심 코드 |
| --- | --- | --- |
| 1 | 같은 원문을 다시 발견해도 작업이 늘어나지 않는가? | [해시 함수와 유니크 제약](../samples/memory-worker/input-identity.sql), [registerUtterance / registerMissing](../samples/memory-worker/UserMemoryRepository.excerpt.java) |
| 2 | 앞선 입력이 대기 중인 사용자가 다른 사용자를 막지 않는가? | [usersWithWork](../samples/memory-worker/UserMemoryRepository.excerpt.java), [runRound / claim / fail](../samples/memory-worker/UserMemoryBatchService.excerpt.java) |
| 3 | 결과와 완료 상태가 함께 저장되는가? 오래된 실행을 막는가? | [commit / verifyCurrent](../samples/memory-worker/UserMemoryCommitter.excerpt.java) |
| 4 | 실패를 실제로 재현하고 DB 결과를 확인했는가? | [PostgreSQL 통합 테스트 4개 발췌](../samples/memory-worker/UserMemoryWorkerStabilityIntegrationTest.excerpt.java) |

Java는 읽기용 메서드 발췌입니다. 의존 객체와 보조 메서드는 원본 서비스에 있으며, 공개 설명을 위해 조건 분기나 저장 순서를 새로 만들지 않았습니다. 주석만 짧게 정리했습니다.

## 처리 순서 오류

한 순회에서 처리할 사용자 수는 제한됩니다. A의 첫 입력은 실패 후 재시도 대기 중이고, 뒤의 입력은 실행 가능하다고 가정합니다. 기존 선정 쿼리는 뒤의 입력만 보고 A를 뽑을 수 있었지만, 실제 claim은 시간순을 지키기 위해 첫 입력에서 멈췄습니다. 처리할 수 없는 A가 선정 자리를 차지하면서 바로 처리 가능한 B가 밀렸습니다.

수정한 `usersWithWork`는 사용자별 시간순 첫 미완료 입력을 먼저 구한 뒤, 그 입력의 `available_at`이 현재 시각 이전인지 확인합니다. 유효한 lease가 있는 사용자는 제외합니다. A의 입력 순서는 보존하고, 기다리는 동안에는 B를 선정할 수 있습니다.

## 발화 ID와 해시를 함께 쓰는 이유

`utterances.id`는 원문 발화의 기본키입니다. 같은 ID의 원문 행이 중복 생성되는 것이 아니라, 같은 원문을 처리할 작업의 등록이 다시 호출될 수 있습니다.

실제 경로는 AI 답변 실패 후 재시도입니다. 첫 요청에서 발화 101번과 기억 작업이 저장된 뒤 AI 답변 생성이 실패하면, 같은 `clientMessageId`로 재요청할 때 기존 발화 101번을 재사용합니다. 이 경로도 `registerQuietly(userId, 101)`을 호출하므로 같은 작업의 등록이 반복됩니다. 이미 AI 응답까지 저장된 요청은 저장 결과를 반환하며 이 경로를 거치지 않습니다. 즉시 등록 전에 주기적 누락 탐색이 해당 원문을 등록하는 순서도 가능합니다.

작업표는 `(utterance_id, source_hash)`를 유니크로 두고 `ON CONFLICT ... DO NOTHING`으로 등록합니다.

| 입력 | 처리 의도 |
| --- | --- |
| 같은 발화 ID + 같은 해시 | 같은 원문 상태의 등록 재시도이므로 추가하지 않음 |
| 같은 발화 ID + 다른 해시 | DB 원문 상태 변경을 감지해 재처리 가능. 앱의 메시지 수정 기능을 뜻하지 않음 |
| 다른 발화 ID + 같은 해시 | 별개의 원문이므로 각각 등록 가능 |

이 시점의 앱에는 보낸 메시지를 수정하는 기능이 없습니다. 대화 이동도 기존 발화를 삭제하고 새 발화를 생성하므로 ID가 유지되는 본문 수정 사례로 설명할 수 없습니다. [원문 변경 테스트](https://github.com/ASM-1st/chaekdam-mvp/blob/0552981bc7a394789d32d2179521ec61b7b14b22/services/user-service/src/test/java/com/chaekdam/userservice/conversation/memory/UserMemoryDeletionIntegrationTest.java)는 SQL로 원문을 변경해 방어 동작을 검증합니다.

변하지 않는 원문의 중복 등록만 막는다면 발화 ID 단독 유니크도 가능합니다. 이 설계는 처리 당시의 원문 상태까지 식별하려고 해시를 함께 저장하며, 원문 변경 시 예전 작업 정리와 저장 직전 해시 재검사에 사용합니다. 복합 키는 서로 다른 원문 상태의 재등록을 허용하지만 현재 메시지 수정 기능 때문에 필수인 제약이라고 설명하지 않습니다. 해시만 유니크하면 서로 다른 원문을 하나로 합칠 수 있습니다. 결과 저장의 멱등성에는 아래 트랜잭션·완료 상태·토큰 검사도 함께 필요합니다.

`source_hash`는 PostgreSQL의 SHA-256으로 계산한 64자리 16진수입니다. UTF-8로 직렬화하는 값은 다음과 같습니다.

- 형식 버전 `v1`
- 사용자 ID, 책 ID, 화자
- 작성 시각을 epoch 마이크로초로 변환한 값
- 내용의 문자 수와 원문 내용

필드 사이에는 `chr(31)` 구분자를 사용합니다. 발화 ID 자체는 해시 입력에 포함하지 않습니다. 본문 공백을 지우거나 문장을 정규화하지 않으며, Java와 SQL에서 서로 다르게 계산하지 않도록 DB 함수 하나를 사용합니다. 암호화나 임베딩이 아니라 원문의 상태를 비교하기 위한 해시입니다.

## 원문 저장 직후 등록과 실패 분리

원문 저장과 작업 등록은 같은 대화 API 요청에서 연속으로 호출됩니다. 작업 등록 자체를 처음부터 스케줄러에 미루는 구조가 아닙니다. [sendUtterance 원본](https://github.com/ASM-1st/chaekdam-mvp/blob/0552981bc7a394789d32d2179521ec61b7b14b22/services/user-service/src/main/java/com/chaekdam/userservice/conversation/UtteranceService.java)의 해당 부분입니다.

```java
if (userUtterance == null) {
  userUtterance = save(book.getId(), UtteranceSpeaker.USER, content, request.clientMessageId());
}
if (memoryInputs != null) {
  memoryInputs.registerQuietly(userId, userUtterance.getId());
}
```

원문 저장은 먼저 커밋하고, 기억 작업은 별도 트랜잭션에서 등록합니다. 등록 실패는 `registerQuietly`가 잡아 대화 응답 처리를 이어 갑니다. 사용자 발화와 현재 대화를 기억 작업표의 등록 실패 때문에 되돌리지 않으려는 선택입니다. 등록 호출은 동기식이므로 DB 응답 대기는 발생할 수 있지만, 기억 추출·갱신 작업의 완료를 기다리지는 않습니다.

분리의 대가로 두 커밋 사이에 실행이 중단되면 원문만 남을 수 있습니다. 주기적 탐색은 원문과 작업표를 비교해 이 누락을 복구합니다. 원문과 작업 등록을 한 트랜잭션으로 묶는 대안도 가능하지만, 그 경우 작업표 등록 실패가 원문 저장 실패로 이어집니다. 현재 구조는 즉시 원자 등록보다 대화 저장과 응답의 실패 분리를 선택한 것입니다.

## 중복 반영을 막는 저장 경계

```mermaid
flowchart LR
    A[원문 저장] --> B[작업 등록 또는 누락 복구]
    B --> C[사용자 선정과 claim]
    C --> D[AI 처리와 임베딩]
    D --> E[저장 트랜잭션]
    E --> F[토큰·lease·원문 재검사]
    F --> G[기억·출처·벡터 저장]
    G --> H[입력 done 및 lease 해제]
    H --> I[함께 커밋]
```

AI 호출 중에는 DB 트랜잭션을 열어 두지 않습니다. `commit`에서 사용자 상태 행을 잠그고 현재 토큰, lease 만료 여부, 세대와 버전, 원문 해시를 다시 확인합니다. 기억·출처·벡터 저장과 입력의 `done` 변경, lease 해제를 같은 트랜잭션으로 커밋합니다.

| 실패·재실행 시점 | DB 처리 |
| --- | --- |
| 원문 저장 후 작업 등록 실패 | 다음 탐색이 원문과 작업표를 대조해 누락 등록 |
| 결과 INSERT 후 done 갱신 실패 | 전체 롤백. 이번 결과가 일부만 남지 않음 |
| 커밋 성공 후 작업 재실행 | done 입력을 제외하므로 추가 저장하지 않음 |
| lease 만료 후 새 실행이 회수 | 새 토큰으로 처리. 예전 토큰의 늦은 저장 거절 |

lease 만료는 기존 스레드나 AI 호출을 강제로 종료하지 않습니다. 그래서 저장 직전에 소유권을 다시 검사해야 합니다. 토큰이 다르거나 lease가 만료됐다면 새 결과가 있어도 반영하지 않습니다. 검증과 쓰기는 같은 트랜잭션의 행 잠금 아래 수행합니다.

## 워커와 재시도

Spring의 `@Scheduled` 메서드가 `UserMemoryBatchService`를 호출합니다. 워커는 이 백그라운드 처리 역할을 가리키며, 사용자마다 새 객체나 스레드를 만드는 구조가 아닙니다. 토큰은 claim마다 새로 생성합니다.

기본 설정은 순회 종료 후 60초 대기, lease 120초, heartbeat 30초입니다. 실패 시 입력을 보존하고 1분, 5분, 이후 30분 간격으로 재시도합니다. 기다리는 동안 스레드를 sleep시키는 대신 DB에 실행 가능 시각을 기록합니다. 정상 완료나 감지한 실패에서는 lease를 직접 해제합니다.

한 사용자의 실패는 기록하고 다음 선정 사용자로 진행합니다. 같은 사용자의 앞선 입력이 계속 실패하면 뒤의 입력도 순서를 지키며 기다립니다. 순회는 사용자별 순차 처리이므로 한 호출의 지연이 이후 사용자 처리를 늦출 수 있습니다.

## 검증

원본 검증은 로컬 PostgreSQL Testcontainers, 합성 발화, 모의 AI·임베딩으로 진행했습니다.

- 안정화 테스트 8개: 기존 선정 쿼리에서 4개 실패, 수정 후 8개 통과.
- 필수 DB 검사: 16개 클래스 151건 통과, skip 0. 위 8개는 포함된 검사이며 합산하지 않습니다.
- 등록 실패: DB trigger로 등록 오류를 만들고 새 탐색 인스턴스가 원문을 복구하는지 확인.
- 실행 중단: lease 만료와 새 서비스 인스턴스로 회수하고 이전 토큰의 저장을 거절하는지 확인.
- 저장 실패: done 갱신에서 DB 오류를 발생시켜 기억·출처·벡터가 모두 롤백되는지 확인. 재시도 후 다시 실행해도 기억 1건과 완료 입력 1건만 유지.

실제 운영 서버를 강제 종료한 실험은 아닙니다. 외부 AI 호출은 재시도될 수 있으며, DB 중복 반영 방지와 외부 API의 단일 호출 보장은 구분합니다. [원본 검증 기록](https://github.com/ASM-1st/chaekdam-mvp/blob/0552981bc7a394789d32d2179521ec61b7b14b22/specs/102-memory-context/worker-stability-validation.md)

공개 저장소에서는 `bash tests/run-sql-checks.sh`로 해시 입력별 변경 감지, 동일 시각의 시간대 표현, 중복 등록과 SQL로 원문을 변경한 뒤의 재등록을 합성 데이터로 확인할 수 있습니다. 메시지 수정 UI나 원본 Java 통합 테스트 전체의 재실행을 검증하는 것은 아닙니다.

## 후속 변경

이 사례는 #539의 책 대화 기준입니다. 이후 일상 대화를 합친 #560에서는 서로 다른 발화 테이블의 ID가 겹칠 수 있어 `(source_type, source_id, source_hash)` 제약을 추가했습니다. 위 발췌와 후속 설계를 혼합하지 않았습니다.
