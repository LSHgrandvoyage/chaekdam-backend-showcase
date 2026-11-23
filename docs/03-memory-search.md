# 03. 정확 검색을 DB로 옮기며 복귀 경로 유지

## 상황과 목표

사용자 기억 검색은 해당 사용자의 `REAL[]` 벡터를 Java로 읽어 내적 순위를 계산했습니다. 기억이 늘수록 벡터 전송과 요청 처리 스레드의 객체 할당이 커졌습니다. 기존의 사용자 범위, 모델/판본, 출처 조건을 유지하면서 검색 위치를 옮겼습니다.

## 구현에서 볼 부분

- [순위 쿼리와 JDBC](../samples/memory/UserMemoryRepository.excerpt.java): 사용자, 임베딩 모델과 버전, 출처 수를 순위 전에 필터링합니다. 정규화된 384차원 벡터의 `-(a <#> q)`로 정확 내적을 계산하고, logical ID별 최고 점수 판본을 고릅니다. 벡터 전체 대신 ID와 점수를 돌려줍니다.
- [검색 경로](../samples/memory/UserMemorySearch.excerpt.java): 설정으로 Java 또는 pgvector를 선택합니다. pgvector 쿼리 실패 시 요청 안에서 Java 검색을 자동 재시도하지 않으며, 설정 변경으로 기존 경로에 복귀합니다.
- DB 쿼리에는 트랜잭션 범위의 `statement_timeout`을 적용합니다. backfill이 덜 된 행을 만나면 빈 결과로 숨기지 않고 명시적으로 실패시킵니다.
- [V52](../samples/memory/V52__user_memory_vectors_add_pgvector.sql): 원본 `REAL[]`를 유지하고 nullable vector 열을 추가합니다. INSERT/UPDATE trigger가 같은 문장 안에서 두 표현을 동기화합니다.
- [backfill](../samples/memory/backfill.sql): 최대 1,000행씩 `SKIP LOCKED`로 채웁니다. UPDATE 0만으로 완료를 판정하지 않고 [검증 쿼리](../samples/memory/verify.sql)의 누락과 불일치를 확인합니다.

## 로컬 검증 결과

로컬 Docker, 정규화한 합성 384차원 벡터, warm 상태의 단일 요청 비교입니다.

| 조건 / 지표 | Java | pgvector |
| --- | ---: | ---: |
| 벡터 1,000개 검색 p95 | 16.77 ms | 3.64 ms |
| 벡터 10,000개 검색 p95 | 147.64 ms | 20.05 ms |
| 벡터 10,000개 요청 스레드 할당 | 122.46 MiB | 2.84 MiB |

할당은 요청 처리 스레드에 누적 할당된 바이트이며 서버 전체 메모리 사용량이 아닙니다. Java double과 pgvector float 계산의 근접 점수 차이는 별도로 대조했습니다. HNSW 같은 근사 검색으로 바꾼 결과가 아닙니다.

2026.11.20 dev 병합 및 로컬 검증 기준입니다. 원본 배열을 보존하고 쓰기 동기화, 데이터 대조, 설정 복귀를 함께 준비했습니다.
