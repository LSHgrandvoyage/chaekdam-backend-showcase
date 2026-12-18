# 책담 | Backend Engineering Samples

AI 독서 파트너 **책담**을 3인 팀에서 개발하고 운영하며 담당한 백엔드 구현을 정리했습니다. 사용자 피드백을 요구사항으로 바꾸고, 실패 경로와 데이터 조회 비용을 개선한 사례입니다.

[실제 서비스 / App Store](https://apps.apple.com/kr/app/id6802180389) / [작성자 / 이승현](https://github.com/LSHgrandvoyage)

## 먼저 볼 코드

| 문제 | 핵심 결정 | 구현 및 검증 |
| --- | --- | --- |
| 기억 갱신 재시도 대기 사용자가 반복 선정되고 중간 실패 시 복구가 필요함 | 첫 미완료 입력 기준 선정, 결과와 완료 상태의 원자 저장, 예전 토큰 차단 | [핵심 코드 안내](docs/04-memory-worker.md), [저장 경계](samples/memory-worker/UserMemoryCommitter.excerpt.java), [복구 테스트](samples/memory-worker/UserMemoryWorkerStabilityIntegrationTest.excerpt.java) |
| AI 호출 실패 후 같은 메시지로 재시도가 막힘 | 입력 저장과 응답 완료를 구분하고 저장된 입력으로 재개 | [처리 코드](samples/conversation/UtteranceService.excerpt.java), [회귀 테스트](samples/conversation/UtteranceServiceTest.excerpt.java), [설명](docs/01-conversation-retry.md) |
| 관리자 목록에서 전체 사용자 집계와 탐색 상태 초기화 | 서버가 30명을 먼저 고른 뒤 해당 사용자만 집계 | [조회 코드](samples/admin/AdminQueries.excerpt.java), [설명](docs/02-admin-pagination.md) |
| 사용자 기억 벡터를 JVM으로 읽어 순위를 계산 | PostgreSQL에서 정확 내적 검색, 원본 배열과 복귀 경로 보존 | [순위 SQL / JDBC](samples/memory/UserMemoryRepository.excerpt.java), [검색 경로](samples/memory/UserMemorySearch.excerpt.java), [이관 설명](docs/03-memory-search.md) |

## 서비스와 담당 범위

- 개발: 2026.06.15 ~ 현재
- App Store 출시 후 운영: **2026.08.21 ~ 현재** (2026.11.23 기준 출시 후 94일)
- 2026.11.23 조회 버전: 1.4.0 (2026.11.18 업데이트)
- 3인 팀에서 코어 대화/기록 명세, Java/Spring Boot API, Python/FastAPI AI 처리, 관리자 웹과 운영 개선을 담당했습니다.
- Spring Boot가 공개 API와 데이터 저장을 담당하고, FastAPI가 내부 AI 처리를 담당합니다. 데이터 소유권을 모으고 AI 호출부를 분리하는 구조입니다.

## 코드의 범위

Java 파일은 실제 본인 PR에서 **메서드 단위로 발췌한 열람용 코드**입니다. 원본의 조건 분기와 SQL을 유지하고 주석을 간결하게 정리했습니다. 전체 애플리케이션 의존성은 포함하지 않았습니다. Java 파일 자체를 독립 실행하는 프로젝트는 아닙니다.

SQL 마이그레이션, backfill과 검증 쿼리는 원본의 실행문을 유지하고 주석과 열 설명을 정리했습니다. 기억 워커의 해시 함수와 작업표 정의는 V49의 일부를 발췌했습니다. `tests/`는 이 저장소에서 SQL을 실행해 볼 수 있도록 새로 작성한 합성 데이터 검증입니다. [출처와 공개 범위](docs/source-map.md)에서 PR, 고정 커밋, 발췌 구간과 운영/개발 상태를 확인할 수 있습니다.

## SQL 검증 실행

Docker가 실행 중인 환경에서:

```sh
bash tests/run-sql-checks.sh
```

PostgreSQL 16 / pgvector 0.8.7의 일회성 컨테이너를 사용합니다. 호스트 포트를 열지 않고, 합성 데이터로 벡터 이관과 기억 작업의 해시·유니크 제약을 확인한 뒤 제거합니다. Java 발췌의 원본 통합 테스트는 이 명령에 포함되지 않습니다.

## 읽을 때의 기준

대화 재시도와 관리자 조회는 출시 서비스의 구현 사례입니다. 사용자 기억의 pgvector 검색과 이관은 **2026.11.20 dev 병합 및 로컬 검증** 기준입니다. 검색 수치는 로컬 합성 벡터 실험 결과이며 운영 트래픽 지표와 구분했습니다.

기억 워커의 선정 오류 수정과 복구 검증은 **2026.11.24 dev 병합된 #539** 기준입니다. 해시·저장 경계·토큰 검사는 해당 커밋에 포함된 기존 설계이고, 이 PR에서는 선정 조건과 실패 상황의 검증을 보완했습니다.
