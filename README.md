# Procurement System

기업 구매 거래를 구매요청부터 월 마감까지 연결하는 Spring Boot 기반 백엔드 프로젝트입니다.

단순 CRUD보다 **부분입고·분할송장·누적 3-Way Matching·미착 원장·재실행 가능한 월 마감**처럼 데이터 정합성이 중요한 구매 업무를 구현하는 데 초점을 맞췄습니다.

## 핵심 업무 흐름

```text
구매요청(PR) 작성·제출
  → 구매 담당자의 승인·거절
  → 승인된 요청으로 발주(PO) 생성·발송
  → 발주 라인별 부분입고(GR)
  → 미착 원장 GR_ACCRUAL(+) 계상
  → 분할 송장 접수
  → PO·누적 GR·누적 Invoice 3-Way Matching
      ├─ MATCHED: 접수된 송장 금액만 INVOICE_MATCH(-) 상계
      ├─ HOLD_QUANTITY: 송장 미접수 또는 입고수량 초과
      └─ HOLD_PRICE: 안분 금액의 허용 오차 초과
  → 월 마감 상태·잔액·미해결 HOLD 스냅샷 확정
  → 마감 전 오류: 문서 취소 + CANCEL_OFFSET
  → 마감 후 오류: REVERSAL + 정상 금액 CORRECTION
```

## ERD

```mermaid
erDiagram
    DEPARTMENT ||--o{ APP_USER : belongs_to
    APP_USER ||--o{ USER_ROLE : has
    ROLE ||--o{ USER_ROLE : grants

    APP_USER ||--o{ PURCHASE_REQUEST : requests
    DEPARTMENT ||--o{ PURCHASE_REQUEST : owns
    PURCHASE_REQUEST ||--|{ PURCHASE_REQUEST_LINE : contains
    ITEM ||--o{ PURCHASE_REQUEST_LINE : requested

    PURCHASE_REQUEST ||--o| PURCHASE_ORDER : creates
    VENDOR ||--o{ PURCHASE_ORDER : supplies
    APP_USER ||--o{ PURCHASE_ORDER : manages
    WAREHOUSE ||--o{ PURCHASE_ORDER : delivers_to
    PURCHASE_ORDER ||--|{ PURCHASE_ORDER_LINE : contains
    PURCHASE_REQUEST_LINE ||--|| PURCHASE_ORDER_LINE : converts_to
    ITEM ||--o{ PURCHASE_ORDER_LINE : ordered

    PURCHASE_ORDER ||--o{ GOODS_RECEIPT : receives
    GOODS_RECEIPT ||--|{ GOODS_RECEIPT_LINE : contains
    PURCHASE_ORDER_LINE ||--o{ GOODS_RECEIPT_LINE : received_against

    PURCHASE_ORDER ||--o{ INVOICE : billed_for
    INVOICE ||--|{ INVOICE_LINE : contains
    PURCHASE_ORDER_LINE ||--o{ INVOICE_LINE : billed_against

    PURCHASE_ORDER_LINE ||--o{ ACCRUAL_ENTRY : posts
    GOODS_RECEIPT_LINE ||--o{ ACCRUAL_ENTRY : originates
    ACCRUAL_ENTRY ||--o| ACCRUAL_ENTRY : reverses
    PURCHASE_ORDER_LINE ||--o| MATCH_RESULT : matched

    CLOSE_PERIOD ||--o{ CLOSE_RUN : attempts
    CLOSE_RUN ||--o{ CLOSE_ACCRUAL_SNAPSHOT : freezes
    CLOSE_RUN ||--o{ CLOSE_HOLD_SNAPSHOT : freezes
    MATCH_RESULT ||--o{ CLOSE_HOLD_SNAPSHOT : snapshots
    APP_USER ||--o{ AUDIT_LOG : acts
```

핵심 관계는 `purchase_order_line`을 중심으로 입고·송장·미착 원장·3-Way Matching을 연결하고, 마감 실행 단위로 원장 잔액과 미해결 HOLD를 스냅샷하는 구조입니다.

## 주요 설계

### 발주 라인 중심 문서 연결

입고 라인과 송장 라인은 문서 헤더가 아니라 `purchase_order_line`을 직접 참조합니다. 한 발주 라인에 여러 입고와 송장을 연결해 부분입고와 분할송장을 별도 예외 모델 없이 표현합니다.

### 부분 송장 안분 대사

현재까지 접수된 송장수량이 누적 입고수량을 넘지 않으면 다음 기준액과 누적 송장 공급가액을 비교합니다.

```text
expectedAmount  = PO_LINE.unitPrice × invoicedQuantity
amountTolerance = MIN(expectedAmount × 1%, 10,000원)
```

`MATCHED`는 현재 접수된 송장분이 정합하다는 뜻이며 발주 라인의 종결을 의미하지 않습니다. 이미 상계한 금액을 제외한 신규 금액만 원장에 추가합니다.

### 라인별 부가세 계산

송장 공급가액은 수량과 단가를 곱해 소수 둘째 자리에서 반올림하고, 부가세는 각 라인에서 10%를 계산한 뒤 `RoundingMode.DOWN`으로 원 단위 미만을 절사합니다. 헤더 금액은 라인 금액의 합으로 계산합니다.

### 마감 상태와 실행 이력 분리

`close_period`는 기간의 `OPEN/CLOSED` 상태를, `close_run`은 실행별 `attempt_no`와 `SUCCESS/FAILED/SKIPPED` 결과를 저장합니다. 실패 후 재실행은 새 attempt로 기록하고, 이미 닫힌 기간의 재실행은 결과를 바꾸지 않은 채 `SKIPPED` 이력을 남깁니다.

## 성능 개선

공개 구매 로그(BPI Challenge 2019)로 만든 원장 515,269건으로 2018년 12개월을 차례로 마감하며 시간을 측정했습니다. 가장 느린 구간은 스냅샷 저장(70.5%)이었습니다. `IDENTITY` 키 때문에 한 건씩 나가던 INSERT를 JDBC 배치로 바꿔 전체 마감 시간을 66.1% 줄였습니다.

| 구간 | 개선 전 | 개선 후 | 변화 |
|---|---:|---:|---:|
| 스냅샷 저장 | 26.2초 | 1.4초 | 94.8% 감소 |
| 집계 (변경 없음) | 10.0초 | 10.5초 | 5.2% 증가 |
| 전체 마감 | 37.2초 | 12.6초 | **66.1% 감소** |

- 12개월 합계이며, 5회 측정의 중앙값입니다.
- 개선 전후 스냅샷 182,739건이 모두 일치하는 것을 확인했습니다.
- 앱과 DB를 한 장비에서 실행한 결과이므로 운영 환경의 개선 폭은 다를 수 있습니다.

자세한 내용은 [개선 전 측정](docs/performance/monthly-close-baseline.md), [개선 후 측정](docs/performance/monthly-close-batch-insert.md), [ADR 0005](docs/adr/0005-batch-insert-close-snapshot.md)에 있습니다.

## 기술 구성

- Java 21
- Spring Boot 4.1
- Spring Web MVC, Spring Data JPA, Spring Security, Validation
- MySQL 8.4
- Flyway V1~V15, `ddl-auto=validate`
- springdoc-openapi, Swagger UI
- JUnit 5, Testcontainers MySQL
- GitHub Actions

## 실행 방법

요구 사항은 Java 21과 Docker입니다.

```bash
docker compose up -d
cd backend
./gradlew bootRun
```

기본 애플리케이션 포트는 `8081`, MySQL 포트는 `3308`입니다.

```bash
curl http://localhost:8081/actuator/health
```

데이터베이스 접속 정보는 환경변수로 변경할 수 있습니다.

| 환경변수 | 기본값 |
|---|---|
| `DB_HOST` | `localhost` |
| `DB_PORT` | `3308` |
| `DB_NAME` | `procurement` |
| `DB_USERNAME` | `procurement` |
| `DB_PASSWORD` | `procurement` |
| `SERVER_PORT` | `8081` |

## API 따라 하기

구매요청부터 월 마감까지 한 번에 실행해 보는 예시입니다. `demo` 프로필로 실행하면 계정, 품목, 공급사가 자동으로 등록됩니다. 기본 프로필에서는 등록되지 않습니다.

```bash
docker compose up -d --wait
cd backend
SPRING_PROFILES_ACTIVE=demo ./gradlew bootRun
```

| 계정 | 역할 | 비밀번호 |
|---|---|---|
| `requester@demo.local` | REQUESTER | `demo1234` |
| `buyer@demo.local` | BUYER | `demo1234` |
| `admin@demo.local` | ADMIN | `demo1234` |

> 시연 전용 계정이므로 운영 환경에서는 `demo` 프로필을 사용하지 않습니다.

아래 명령은 **빈 DB에서 처음 실행하는 경우**를 기준으로 하며, 이때 각 문서와 발주 라인의 ID는 모두 `1`입니다. 이미 데이터가 있다면 응답의 `data.id`로 URL의 ID를 바꿔야 합니다. 품목, 공급사, 창고 ID는 애플리케이션 시작 로그의 `[demo]` 줄에서 확인할 수 있습니다.

새 터미널을 열고 순서대로 실행합니다.

**1. 구매요청 작성** (노트북 10대)

```bash
curl -s -u requester@demo.local:demo1234 -H 'Content-Type: application/json' \
  -d '{"title":"신규 입사자 노트북","purpose":"업무용 장비","lines":[{"itemId":1,"quantity":10,"estimatedUnitPrice":1500000}]}' \
  http://localhost:8081/api/purchase-requests
```

**2. 구매요청 제출**

```bash
curl -s -u requester@demo.local:demo1234 -X POST http://localhost:8081/api/purchase-requests/1/submit
```

**3. 구매요청 승인**

```bash
curl -s -u buyer@demo.local:demo1234 -X POST http://localhost:8081/api/purchase-requests/1/approve
```

**4. 발주 생성**

```bash
curl -s -u buyer@demo.local:demo1234 -H 'Content-Type: application/json' \
  -d '{"vendorId":1,"warehouseId":1}' \
  http://localhost:8081/api/purchase-requests/1/purchase-order
```

**5. 발주 발송**

```bash
curl -s -u buyer@demo.local:demo1234 -X POST http://localhost:8081/api/purchase-orders/1/send
```

**6. 부분입고** (10대 중 6대)

```bash
curl -s -u buyer@demo.local:demo1234 -H 'Content-Type: application/json' \
  -d '{"postingDate":"'$(date +%F)'","lines":[{"purchaseOrderLineId":1,"quantity":6}]}' \
  http://localhost:8081/api/purchase-orders/1/goods-receipts
```

**7. 분할송장 접수** (4대, 접수와 동시에 3-Way Matching 실행)

```bash
curl -s -u buyer@demo.local:demo1234 -H 'Content-Type: application/json' \
  -d '{"invoiceNumber":"INV-DEMO-001","invoiceDate":"'$(date +%F)'","postingDate":"'$(date +%F)'","lines":[{"purchaseOrderLineId":1,"quantity":4,"unitPrice":1500000}]}' \
  http://localhost:8081/api/purchase-orders/1/invoices
```

**8. 월 마감** (이번 달을 마감하므로 이후 같은 달의 입고와 송장은 등록할 수 없음)

```bash
curl -s -u admin@demo.local:demo1234 -X POST http://localhost:8081/api/close-periods/$(date +%Y%m)/close
```

모든 응답은 `"success":true`이며, 실행 후 상태는 다음과 같습니다.

| 항목 | 결과 |
|---|---|
| 3-Way Matching | `MATCHED` (발주 10, 입고 6, 송장 4) |
| 미착 원장 | 입고 `+9,000,000`, 송장 상계 `-6,000,000` |
| 월 마감 | `CLOSED`, 미착 잔액 `3,000,000` |

## 테스트

```bash
cd backend
./gradlew test
```

Testcontainers MySQL 환경에서 서비스, API, 마이그레이션, 동시성 테스트를 실행합니다.

검증 범위에는 다음 시나리오가 포함됩니다.

- 부분입고 누적과 초과입고 차단
- 마지막 잔여수량에 대한 동시 입고 방어
- 분할송장 안분 대사와 신규 금액만 상계
- HOLD 자동 재대사와 트랜잭션 롤백
- 월 마감 성공·중복 실행·실패·재실행
- 수동·자동 동시 마감 시 성공 결과 한 벌 생성
- 역할별 API 허용·거부
- 마감 전 입고·송장 취소와 원장 상쇄
- 마감 후 역분개·재기표와 중복 차단
- 상태 변경 감사 로그

## API 범위

모든 업무 API는 HTTP Basic 인증을 사용합니다. 헬스 체크만 인증 없이 접근할 수 있습니다.

- `GET /api/auth/me`
- `GET/POST/PUT /api/purchase-requests`
- `POST /api/purchase-requests/{id}/submit`
- `POST /api/purchase-requests/{id}/approve`
- `POST /api/purchase-requests/{id}/reject`
- `POST /api/purchase-requests/{id}/purchase-order`
- `POST /api/purchase-orders/{id}/send`
- `POST /api/purchase-orders/{id}/goods-receipts`
- `POST /api/purchase-orders/{id}/goods-receipts/{receiptId}/cancel`
- `POST /api/purchase-orders/{id}/invoices`
- `POST /api/purchase-orders/{id}/invoices/{invoiceId}/cancel`
- `POST /api/accrual-entries/{entryId}/reverse`
- `POST /api/accrual-entries/{reversalId}/repost`
- `POST /api/close-periods/{period}/close`

실행 후 Swagger UI는 `http://localhost:8081/swagger-ui.html`, OpenAPI JSON은 `http://localhost:8081/v3/api-docs`에서 확인할 수 있습니다.

## 포트폴리오 캡처

### 핵심 API 명세

![Procurement System Swagger UI](docs/portfolio/swagger-ui.png)

### 서비스 상태 확인

![Actuator health API response](docs/portfolio/health-api.png)

## ADR

- [ADR 0001: 구매 문서를 헤더가 아닌 라인 단위로 연결한다](docs/adr/0001-line-level-document-linkage.md)
- [ADR 0002: 금액과 부가세를 라인별로 계산하고 대사는 송장 수량 기준으로 안분한다](docs/adr/0002-line-level-tax-and-amount-policy.md)
- [ADR 0003: 마감 상태와 실행 이력을 분리한다](docs/adr/0003-separate-close-period-and-run.md)
- [ADR 0004: 마감 전 문서 취소와 마감 후 원장 정정을 분리한다](docs/adr/0004-separate-cancellation-and-post-close-correction.md)
- [ADR 0005: 미착 잔액 스냅샷은 JDBC 배치로 저장한다](docs/adr/0005-batch-insert-close-snapshot.md)

## 현재 한계

- 감사 로그 저장은 구현했지만 별도 조회 API와 관리 화면은 아직 없습니다.
- 이미 존재하는 OPEN 기간에 동시 마감 재시도 두 건이 겹치는 경우의 잠금 제약은 [ADR 0003](docs/adr/0003-separate-close-period-and-run.md)에 기록했습니다.
