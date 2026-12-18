# 출처와 발췌 범위

모든 Java 발췌는 본인 GitHub 계정 `LSHgrandvoyage`의 책담 PR을 기준으로 했습니다. 공개 파일은 아래 고정 커밋에서 발췌했습니다. 조건 분기와 SQL 실행문은 유지하고 주석과 열 설명은 짧은 문장으로 정리했습니다. 도메인 DTO, Repository 인터페이스, 설정과 앱 실행 환경은 포함하지 않았습니다.

| PR / 병합일(한국) | 고정 커밋 | 원본 경로 및 구간 |
| --- | --- | --- |
| #63 / 2026.08.07 | `ad87a6ea56dc4d48c75ae090e3644794c6ba76d6` | `services/user-service/src/main/java/com/chaekdam/userservice/conversation/UtteranceService.java`: sendUtterance |
| #63 / 2026.08.07 | 동일 | `services/user-service/src/test/java/com/chaekdam/userservice/conversation/UtteranceServiceTest.java`: 완료 재사용, 실패 후 재개, 저장 호출 순서 테스트 |
| #487 / 2026.11.16 | `fa22bfd1ad754c0127602476de306efccabbaa89` | `services/user-service/src/main/java/com/chaekdam/userservice/admin/AdminQueries.java`: PAGE_SIZE, users, ID/LIKE 보조 함수 |
| #528 / 2026.11.20 | `5a3830c6c759053d4a0f7d4d36d7f4213b948406` | `services/user-service/src/main/java/com/chaekdam/userservice/conversation/memory/UserMemoryRepository.java`: RankedMemory, SQL, rankByPgvector, vectorLiteral |
| #528 / 2026.11.20 | 동일 | `services/user-service/src/main/java/com/chaekdam/userservice/conversation/memory/UserMemorySearch.java`: rank 분기, rankInDatabase와 Java 경로 |
| #528 / 2026.11.20 | 동일 | `services/user-service/src/main/resources/db/migration/V52__user_memory_vectors_add_pgvector.sql` 및 `infra/sql/user-memory-pgvector-{backfill,verify}.sql`: 실행문 전체, 주석 정리 |
| #539 / 2026.11.24 | `0552981bc7a394789d32d2179521ec61b7b14b22` | `UserMemoryRepository.java`: 원문 해시 상수, 등록·재탐색, 선정·대기 조회, 상태 잠금, 완료 처리 |
| #539 / 2026.11.24 | 동일 | `UserMemoryBatchService.java`: runRound, claim, fail |
| #539 / 2026.11.24 | 동일 | `UserMemoryCommitter.java`: commit, verifyCurrent |
| #539 / 2026.11.24 | 동일 | `UserMemoryWorkerStabilityIntegrationTest.java`: 선정 오류, 등록 누락 복구, lease 회수, 부분 저장 롤백과 재실행 검사 4개 |
| #539 스냅샷 | 동일 | `V49__create_user_memories.sql`: user_memory_source_hash와 user_memory_inputs 정의 |

[파일별 SHA-256](source-manifest.json)은 공개 발췌본의 해시입니다. 기억 워커 항목에는 전체 원본 경로와 발췌 메서드도 기록했습니다. 기존 해시·저장 설계를 #539에서 처음 구현했다고 주장하지 않으며, 해당 시점의 코드와 안정화 변경을 함께 보여줍니다.

설명 문서와 `tests/`의 합성 fixture 및 실행 스크립트는 공개를 위해 새로 작성했습니다. SQL 검증은 벡터 trigger·backfill과 기억 작업 해시·등록 제약을 검사하며, 원본 Java 통합 테스트 실행이나 성능 벤치마크 재실행을 대신하지 않습니다.

## 공개 기준

실제 이용자 데이터, 운영 자격증명, 인프라 주소, 팀원의 개인정보와 비공개 회의 기록은 포함하지 않았습니다. 원본 저장소의 전체 커밋 이력도 옮기지 않았습니다.

## 출시일 기준

[Apple Lookup API](https://itunes.apple.com/lookup?id=6802180389&country=kr)의 `releaseDate=2026-08-21T07:00:00Z`, `currentVersionReleaseDate=2026-11-18T01:37:10Z`, `version=1.4.0`을 2026.11.23에 확인했습니다. 94일은 최초 출시일부터 기준일까지의 경과일이며 가용성이나 무중단 운영 일수 지표가 아닙니다.
