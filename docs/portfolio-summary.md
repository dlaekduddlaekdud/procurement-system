# Procurement System 프로젝트 요약

## 1. 프로젝트 한 줄 설명

구매요청(PR)부터 발주(PO), 부분입고(GR), 분할송장, 누적 3-Way Matching, 미착 원장, 월 마감과 사후 정정까지 연결한 Spring Boot 기반 구매 백엔드 시스템.

## 2. 개발 기간 / 역할 / 기술 스택

- 개발 기간: 2026-09-02 ~ 2026-09-03 핵심 기능 개발, 2026-12-23 테스트 DB 버전·demo 데이터·실행 예시 보완, 2026-12-23 ~ 2026-12-24 월 마감 성능 측정·개선 (Git 커밋 일자 기준)
- 역할: 백엔드 도메인 설계, API·DB 구현, 테스트, 문서화, CI·로컬 실행 환경 구성
- 작업 형태 근거: 전체 64개 커밋(병합 커밋 포함, `b1147bc` 기준)의 작성자 이메일이 1개 계정으로 확인됨. 저장소만으로 공식 직책이나 협업 인원은 확인할 수 없음.
- 언어·런타임: Java 21
- 프레임워크: Spring Boot 4.1.1, Spring Web MVC, Spring Data JPA, Spring Security, Validation, Actuator
- 데이터베이스: MySQL 8.4, Flyway, Hibernate `ddl-auto=validate`
- API 문서: springdoc-openapi 3.1.0, Swagger UI
- 테스트: JUnit 5, Spring Boot Test, MockMvc, Testcontainers MySQL
- 빌드·CI: Gradle Wrapper, GitHub Actions

근거: `backend/build.gradle`, `backend/src/main/resources/application.yaml`, `compose.yaml`, `.github/workflows/ci.yml`, Git 이력

## 3. 구현한 전체 업무 흐름

```text
REQUESTER 구매요청 작성·수정·조회·제출
  → BUYER 승인 또는 거절
  → 승인된 요청으로 발주 생성
  → 발주 발송
  → 발주 라인별 부분입고 및 누적 입고수량 검증
  → 입고 공급가액을 GR_ACCRUAL(+) 미착 원장으로 계상
  → 발주 라인별 분할송장 접수
  → PO·누적 POSTED GR·누적 RECEIVED Invoice 3-Way Matching
      ├─ MATCHED: 아직 상계하지 않은 송장 금액만 INVOICE_MATCH(-) 계상
      ├─ HOLD_QUANTITY: 송장 미접수 또는 누적 송장수량이 누적 입고수량 초과
      └─ HOLD_PRICE: 송장 수량 기준 안분액과 실제 공급가액 차이가 허용 오차 초과
  → 추가 입고 시 기존 HOLD 자동 재대사
  → ADMIN 수동 또는 Scheduler 자동 월 마감
  → 미착 잔액·미해결 HOLD를 마감 실행 단위로 스냅샷
  → 열린 기간 오류: 입고·송장 취소 및 CANCEL_OFFSET 생성
  → 닫힌 기간 오류: ADMIN이 새 열린 기간에 REVERSAL 후 CORRECTION 재기표
  → 취소·역분개·재기표 감사 로그 기록
```

근거: `purchase`, `receipt`, `invoice`, `matching`, `ledger`, `closing`, `audit` 패키지의 Service·Controller와 `README.md`

## 4~5. 가장 가치 있는 핵심 기술 판단 4개와 판단별 근거

### 판단 1. 문서를 발주 라인으로 연결하고 누적값으로 3-Way Matching

#### 문제

- 한 발주가 여러 번 부분입고되고 송장도 나누어 접수될 수 있음.
- 송장 금액을 발주 전액과 비교하면 정상적인 부분 송장이 가격 불일치로 판정됨.
- 이미 상계한 금액을 다시 계상하면 미착 원장 잔액이 왜곡됨.

#### 왜 그렇게 설계했는지

- 입고 라인과 송장 라인이 `purchase_order_line`을 직접 참조하면 별도 예외 모델 없이 1:N 부분입고·분할송장을 표현할 수 있음.
- 대사 시점마다 유효 상태의 입고·송장을 누적 집계하면 취소와 추가 입고가 반영된 현재 상태를 판정할 수 있음.
- 부분 송장도 즉시 상계해야 마감 시 미착 잔액이 실제 진행 상태와 일치함.

#### 구현 방식

- `GoodsReceiptLine`, `InvoiceLine`이 `PurchaseOrderLine`을 직접 참조.
- `POSTED` 입고수량과 `RECEIVED` 송장수량·공급가액을 발주 라인별로 합산.
- 예상 공급가액: `PO 단가 × 누적 송장수량`, 소수 둘째 자리 `HALF_UP`.
- 금액 허용 오차: `min(|예상 공급가액| × 1%, 10,000원)`.
- 송장 미접수·수량 초과는 `HOLD_QUANTITY`, 허용 오차 초과는 `HOLD_PRICE`, 그 외는 `MATCHED`.
- 송장 세액은 라인별 공급가액의 10%를 원 단위 미만 `DOWN` 절사하고, 헤더는 라인 합계로 계산.
- 기존 `INVOICE_MATCH` 금액을 제외한 신규 금액만 append-only 원장에 추가.

#### 검증 방법

- 부분 송장 안분 대사, 입고보다 적은 송장 허용, 수량·가격 HOLD, 1%/10,000원 경계값을 정책 단위 테스트로 검증.
- 부분 송장 즉시 상계, 추가 입고 후 HOLD 자동 재대사, 신규 금액만 상계, 대사 실패 시 송장·대사 결과·원장 전체 롤백을 MySQL 통합 테스트로 검증.
- 입고 마지막 잔여수량에 대한 동시 요청 중 한 건만 성공하는지 검증.

#### 실제 코드 파일 경로

- 구현: `backend/src/main/java/com/dayoung/procurement/receipt/domain/GoodsReceiptLine.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/invoice/domain/InvoiceLine.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/invoice/domain/InvoiceLineAmounts.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/matching/application/ThreeWayMatchingPolicy.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/matching/application/ThreeWayMatchingService.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/ledger/application/AccrualEntryService.java`
- 동시성: `backend/src/main/java/com/dayoung/procurement/purchase/repository/PurchaseOrderRepository.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/ThreeWayMatchingPolicyTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/InvoiceServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/GoodsReceiptServiceTest.java`
- 설계 기록: `docs/adr/0001-line-level-document-linkage.md`, `docs/adr/0002-line-level-tax-and-amount-policy.md`

### 판단 2. 월 마감의 현재 상태와 실행 이력을 분리하고 잠금 범위를 구분

#### 문제

- 기간의 `OPEN/CLOSED` 상태와 수동·자동 실행별 성공·실패·중복·재시도 이력을 함께 보존해야 함.
- 같은 기간의 동시 마감은 중복 스냅샷과 중복 attempt를 만들 수 있음.
- 집계 트랜잭션이 실패해도 실패 사실은 남아야 함.

#### 왜 그렇게 설계했는지

- 상태와 실행 이력을 한 행에 저장하면 재시도 시 이전 실패 정보가 덮어써짐.
- 실행 이력만 두면 입고·송장 등록 때 현재 마감 상태를 매번 계산해야 함.
- 마감 실행은 직렬화가 필요하지만, 일반 문서 등록의 마감 여부 확인까지 배타 잠금하면 같은 월의 쓰기가 불필요하게 직렬화됨.

#### 구현 방식

- `close_period`: 기간별 현재 상태, `close_run`: 실행별 attempt와 `RUNNING/SUCCESS/FAILED/SKIPPED` 결과.
- 최초 요청은 `period` 고유키와 `insert ignore`로 기간 행을 확보한 뒤 `PESSIMISTIC_WRITE` 잠금.
- 입고·송장 등록의 마감 여부 확인은 `PESSIMISTIC_READ` 공유 잠금 사용.
- 이미 닫힌 기간의 요청은 집계 결과를 바꾸지 않고 새 `SKIPPED` 이력 생성.
- 스냅샷은 `close_run_id`에 연결해 성공 실행별 미착 잔액과 HOLD 상태를 고정.
- 집계 실패 트랜잭션은 롤백하고 `REQUIRES_NEW` 트랜잭션으로 `FAILED` 실행과 실패 사유를 저장.
- `(close_period_id, attempt_no)`와 실행별 스냅샷 대상에 DB 고유 제약 적용.

#### 검증 방법

- 최초 성공 후 기간 `CLOSED`, 중복 실행 `SKIPPED`, 실패 후 기간 `OPEN`, 재실행 attempt 증가와 성공을 통합 테스트로 검증.
- 실패 실행의 스냅샷 롤백과 재실행 성공 시 한 벌만 생기는지 검증.
- 기간 행이 없는 동일 기간에 수동·자동 마감을 동시에 실행해 성공 결과가 한 벌만 생성되는지 검증.
- Scheduler 실행과 ADMIN/BUYER API 권한 경계를 검증.

#### 실제 코드 파일 경로

- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/CloseService.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/CloseTransactionService.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/CloseFailureRecorder.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/ClosePeriodLockService.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/CloseSnapshotService.java`
- 잠금: `backend/src/main/java/com/dayoung/procurement/closing/repository/ClosePeriodRepository.java`
- 스키마: `backend/src/main/resources/db/migration/V11__create_close_run_table.sql`
- 스키마: `backend/src/main/resources/db/migration/V12__create_close_snapshot_tables.sql`
- 검증: `backend/src/test/java/com/dayoung/procurement/CloseServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/CloseSnapshotServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/CloseConcurrencyTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/ClosePeriodSchedulerTest.java`
- 설계 기록: `docs/adr/0003-separate-close-period-and-run.md`

### 판단 3. 원본을 수정하지 않는 취소·역분개·재기표 모델

#### 문제

- 원본 문서나 원장 금액을 직접 수정하면 이미 수행한 대사와 마감 스냅샷을 재현하기 어려움.
- 열린 기간의 업무 취소와 닫힌 기간의 회계 정정은 필요한 권한과 전기일 통제가 다름.
- 중복 역분개·재기표는 서비스의 선조회만으로 동시 요청을 완전히 막을 수 없음.

#### 왜 그렇게 설계했는지

- 원본과 반대 금액의 새 원장 행을 함께 보존하면 잔액을 행의 합으로 재현하고 변경 경로를 추적할 수 있음.
- 마감 후 과거 기간을 고치지 않고 새 열린 기간에 정정해야 확정 스냅샷과 현재 원장의 관계를 설명할 수 있음.
- 애플리케이션 잠금과 DB 고유 제약을 함께 사용해야 중복 요청에 대한 최종 무결성을 보장할 수 있음.

#### 구현 방식

- 열린 기간의 입고·송장 취소: 문서 상태를 `CANCELLED`로 변경하고 `CANCEL_OFFSET` 추가.
- 닫힌 기간의 원장 정정: ADMIN만 새 열린 기간에 `REVERSAL` 생성 후 정상 금액을 `CORRECTION`으로 재기표.
- 원장 대상 행을 `PESSIMISTIC_WRITE`로 잠그고 `reversal_of_id`, `reposting_of_id` 고유 제약으로 중복 차단.
- 원장 유형별 필수 연결 관계를 DB `CHECK` 제약으로 검증.
- 취소·역분개·재기표의 실행자와 사유를 append-only `audit_log`에 기록.

#### 검증 방법

- 원본 불변과 반대 금액 역분개, 열린/닫힌 기간 규칙, ADMIN 권한, 중복 역분개·재기표 차단을 통합 테스트로 검증.
- 입고 취소 시 연결 송장수량이 남은 입고수량을 넘는 경우 차단하고, 송장 취소 시 해당 상계만 상쇄한 뒤 대사를 재계산하는지 검증.
- 관련 Flyway 스키마의 고유키·외래키·CHECK 제약을 마이그레이션 테스트로 검증.
- API 인증·요청 검증·공통 오류 응답과 감사 로그 생성을 검증.

#### 실제 코드 파일 경로

- 구현: `backend/src/main/java/com/dayoung/procurement/ledger/application/LedgerCorrectionService.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/ledger/domain/AccrualEntry.java`
- 잠금: `backend/src/main/java/com/dayoung/procurement/ledger/repository/AccrualEntryRepository.java`
- 감사: `backend/src/main/java/com/dayoung/procurement/audit/application/AuditLogService.java`
- 스키마: `backend/src/main/resources/db/migration/V13__add_document_cancellation_support.sql`
- 스키마: `backend/src/main/resources/db/migration/V14__add_accrual_reposting_support.sql`
- 스키마: `backend/src/main/resources/db/migration/V15__create_audit_log_table.sql`
- 검증: `backend/src/test/java/com/dayoung/procurement/LedgerCorrectionServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/GoodsReceiptServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/InvoiceServiceTest.java`
- 검증: `backend/src/test/java/com/dayoung/procurement/LedgerCorrectionApiTest.java`
- 설계 기록: `docs/adr/0004-separate-cancellation-and-post-close-correction.md`

### 판단 4. 측정으로 병목을 찾아 스냅샷 저장만 배치로 변경

#### 문제

- 원장 515,269건으로 2018년 12개월을 차례로 마감한 결과 전체 37.2초 중 스냅샷 저장이 26.2초(70.5%), 집계가 10.0초(26.9%)였음.
- 스냅샷 키가 `IDENTITY`라 JPA가 INSERT를 묶지 못하고 한 건마다 DB를 왕복함.

#### 왜 그렇게 설계했는지

- 집계는 전체의 26.9%라 모두 없애도 저장을 줄이는 것보다 효과가 작음.
- 키 생성 방식을 바꾸면 Hibernate 배치를 쓸 수 있지만, 저장 한 곳을 위해 스키마까지 변경해야 함.
- `INSERT ... SELECT`는 잔액 검증이 엔티티에서 SQL로 옮겨가고 집계와 저장을 나눠 확인하기 어려움.

#### 구현 방식

- `CloseAccrualSnapshotRepository.insertAll()`에서 `JdbcTemplate` 배치로 1,000건씩 저장.
- MySQL 드라이버의 `rewriteBatchedStatements`를 켜 여러 행을 INSERT 한 문장으로 전송.
- 기존 마감 트랜잭션 안에서 저장해 실패 시 함께 롤백.

#### 결과

12개월 합계이며, 5회 측정의 중앙값.

| 구간 | 개선 전 | 개선 후 | 변화 |
|---|---:|---:|---:|
| 스냅샷 저장 | 26.2초 | 1.4초 | 94.8% 감소 |
| 집계 (변경 없음) | 10.0초 | 10.5초 | 5.2% 증가 |
| 전체 마감 | 37.2초 | 12.6초 | **66.1% 감소** |

- INSERT 문 실행 횟수: 182,739번 → 189번.
- 앱과 DB를 한 장비에서 실행한 결과이므로 운영 환경의 개선 폭은 다를 수 있음.

#### 검증 방법

- 개선 전후 스냅샷 182,739건의 마감 월·발주 라인·잔액·통화가 모두 일치하는지 비교.
- 1,001건을 기존 방식과 배치 방식으로 저장해 잔액이 같은지, INSERT가 배치당 한 번만 나가는지 통합 테스트로 검증.

#### 실제 코드 파일 경로

- 구현: `backend/src/main/java/com/dayoung/procurement/closing/repository/CloseAccrualSnapshotRepositoryImpl.java`
- 구현: `backend/src/main/java/com/dayoung/procurement/closing/application/CloseSnapshotService.java`
- 설정: `backend/src/main/resources/application.yaml`
- 검증: `backend/src/test/java/com/dayoung/procurement/CloseAccrualSnapshotBatchInsertTest.java`
- 측정 코드: `backend/src/benchmark/java/com/dayoung/procurement/benchmark/MonthlyCloseBenchmark.java`
- 측정 기록: `docs/performance/monthly-close-baseline.md`, `docs/performance/monthly-close-batch-insert.md`
- 설계 기록: `docs/adr/0005-batch-insert-close-snapshot.md`

## 6. 테스트 구성 및 실행 결과

- 테스트 파일: `*Test.java` 43개
- 테스트 범위: 도메인 상태 전이·금액 정책 단위 테스트, Repository·Service MySQL 통합 테스트, MockMvc API·인증·권한 테스트, Flyway 마이그레이션 테스트, 동시 입고·동시 마감 테스트, 스냅샷 배치 저장 테스트, Scheduler·OpenAPI 문서 테스트.
- DB 환경: Testcontainers가 실제 MySQL 컨테이너를 기동하고 Spring Boot가 Flyway V1~V15와 JPA 스키마 검증을 수행.
- 실행 명령: `cd backend && ./gradlew clean test --no-daemon`
- 실행 시각: 2026-12-24 (로컬, MySQL 8.4, 커밋 `b1147bc`)
- 결과: 148개 실행, 실패 0, 오류 0, 건너뜀 0, `BUILD SUCCESSFUL`.
- 깨끗한 전체 실행 시간: 53초.
- 추가 검증: 2026-12-24 GitHub Actions CI에서 실행 환경과 같은 MySQL 8.4로 전체 테스트 통과 (실행 ID `51515795009`, 커밋 `b1147bc`).

근거: `backend/src/test/java`, `backend/build/test-results/test`, `backend/build.gradle`

## 7. 트랜잭션 / 동시성 / 권한 / 데이터 무결성

### 트랜잭션

- Service 기본 조회는 `@Transactional(readOnly = true)`, 생성·상태 변경·원장 반영은 쓰기 트랜잭션으로 분리.
- 송장 생성, 누적 대사, 대사 결과 저장, 미착 상계를 한 트랜잭션으로 처리하며 실패 시 전부 롤백.
- 마감 집계 실패는 본 트랜잭션을 롤백하고 실패 이력만 `REQUIRES_NEW`로 보존.
- 문서 취소, 상쇄 원장, 재대사, 감사 로그를 같은 쓰기 트랜잭션에서 처리.

### 동시성

- 입고 등록 시 발주 행 `PESSIMISTIC_WRITE` 잠금으로 누적 초과입고 방어.
- 마감 실행 시 기간 행 `PESSIMISTIC_WRITE`, 마감 여부 확인 시 `PESSIMISTIC_READ`로 잠금 범위 분리.
- 역분개·재기표 대상 원장 행 `PESSIMISTIC_WRITE` 잠금.
- DB 고유키를 잠금의 최종 방어선으로 사용.

### 권한

- DB 사용자 기반 HTTP Basic 인증, stateless 세션.
- `REQUESTER`: 본인 구매요청 작성·수정·조회·제출.
- `BUYER`: 구매요청 승인·거절, 발주·입고·송장 처리. 담당 발주 소유권도 Service에서 확인.
- `ADMIN`: 월 마감, 마감 후 역분개·재기표.
- 자기 구매요청 승인 금지, 비활성 사용자 차단, 타인 구매요청·타 담당자 발주 접근 차단.
- Controller `@PreAuthorize`와 Service 역할 검증을 함께 적용.

### 데이터 무결성

- 문서번호, 사용자 이메일, 기준정보 코드, 기간, 실행 attempt, 역분개·재기표 연결 등에 UNIQUE 제약 적용.
- 수량 양수, 금액 비음수, 헤더·라인 합계, 상태값, 기간 형식, 승인자와 요청자 분리 등에 CHECK 제약 적용.
- Flyway로 스키마를 버전 관리하고 Hibernate는 생성 대신 `validate`만 수행.
- 원장은 삭제·금액 수정 대신 상쇄·역분개·재기표 행을 추가하는 구조.

주요 근거: `backend/src/main/java/com/dayoung/procurement/receipt/application/GoodsReceiptService.java`, `backend/src/main/java/com/dayoung/procurement/purchase/repository/PurchaseOrderRepository.java`, `backend/src/main/java/com/dayoung/procurement/closing/repository/ClosePeriodRepository.java`, `backend/src/main/java/com/dayoung/procurement/closing/application/CloseFailureRecorder.java`, `backend/src/main/java/com/dayoung/procurement/ledger/application/LedgerCorrectionService.java`, `backend/src/main/java/com/dayoung/procurement/security/SecurityConfig.java`, `backend/src/main/resources/db/migration`

## 8. CI/CD / Docker / Swagger / DB migration 등 인프라 요소

- CI: `main` push와 pull request에 GitHub Actions 실행. Ubuntu, Temurin Java 21, Gradle 캐시, `./gradlew test --no-daemon`, 15분 timeout 구성.
- 실제 CI: 2026-12-24 조회 기준 최근 12개 CI 실행이 모두 성공. 최신 `main` push 실행 ID는 `51515795009`.
- Docker: `compose.yaml`에 MySQL 8.4, 영속 볼륨, health check, 환경변수 기본값 구성. 애플리케이션 Dockerfile은 없음.
- Swagger/OpenAPI: springdoc-openapi, Swagger UI, `/v3/api-docs`, HTTP Basic 보안 스키마, OpenAPI 문서 테스트 구성.
- DB migration: Flyway V1~V15. 기준정보·사용자/역할·구매문서·입고·원장·마감·송장·대사·스냅샷·취소·재기표·감사 로그를 순차 관리.
- 운영 확인: Actuator의 `health` endpoint만 노출.
- CD: 배포 workflow와 배포 대상 설정은 없음.

근거: `.github/workflows/ci.yml`, `compose.yaml`, `.env.example`, `backend/build.gradle`, `backend/src/main/resources/application.yaml`, `backend/src/main/java/com/dayoung/procurement/common/config/OpenApiConfig.java`

## 9. 현재 확인되는 한계

- 백엔드 API만 구현되어 있으며 프론트엔드 애플리케이션은 없음.
- 감사 로그 저장은 있으나 조회 API와 관리 화면은 없음.
- 구매요청 생성 시 라인 추가와 라인 삭제는 가능하지만, 생성 후 별도 라인 추가·수정 API와 구매요청 취소 전이는 없음.
- 세율은 코드에 10%로 고정되어 있으며 면세·영세율·품목별 세율을 지원하지 않음.
- 이미 존재하는 `OPEN` 기간에 두 마감 요청이 정확히 겹치면 `insert ignore`의 공유 잠금을 배타 잠금으로 승격하는 과정에서 교착 가능성이 있음. ADR 0003에 명시된 현재 제약임.
- 마감 집계는 누적 원장을 매달 처음부터 읽으므로 데이터가 쌓일수록 길어짐. 개선 후 전체 마감 시간의 83.4%를 차지함.
- 미해결 HOLD 스냅샷은 한 건씩 저장하며, 측정 데이터에 HOLD가 없어 성능은 측정하지 못함.
- 인증은 HTTP Basic 기반이며 토큰 인증, SSO, 계정 관리 API는 없음.
- Docker 구성은 MySQL만 제공하며 애플리케이션 이미지 구성은 없음.
- CI는 빌드·테스트까지만 수행하며 자동 배포 단계는 없음.

## 10. 채용 포트폴리오에서 강조할 객관적 근거

- 월 마감 성능 개선: 원장 515,269건 기준 12개월 마감 37.2초 → 12.6초(66.1% 감소), 전후 스냅샷 182,739건 전건 일치.
- 구매요청부터 월 마감·사후 정정까지 7개 업무 영역 패키지 연결: `purchase`, `receipt`, `invoice`, `matching`, `ledger`, `closing`, `audit`.
- Controller의 HTTP 매핑 애너테이션 26개.
- Flyway 마이그레이션 15개, 생성 테이블 22개.
- 운영 코드 Java 파일 165개.
- 테스트 파일 43개, 실제 실행 테스트 148개, 실패·오류·건너뜀 0.
- 동시성 실DB 테스트 2개 핵심 시나리오: 마지막 잔여수량 동시 입고, 최초 수동·자동 동시 마감.
- 핵심 설계 결정 ADR 5개.
- Git 커밋 64개(병합 커밋 포함, `b1147bc` 기준), 작성자 이메일 1개 계정.
- 최근 GitHub Actions CI 12회 연속 성공(2026-12-24 조회 기준).
- 일관된 금액 정책: 수량 3자리, 금액 2자리, 세액 원 단위 미만 절사, 대사 허용 오차 `min(1%, 10,000원)`.

수치 산출 근거: Git 이력, `backend/src/main/java`, `backend/src/test/java`, `backend/src/main/resources/db/migration`, Gradle JUnit XML 결과, GitHub Actions 실행 이력, `docs/performance`
