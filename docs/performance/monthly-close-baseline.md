# 월 마감 성능 측정: 개선 전 기준값

- 측정일: 2026-12-23
- 대상: `CloseService.closeAutomatically()`로 2018년 1월부터 12월까지 순차 마감
- 기준 코드: `f37fda9` (운영 코드 변경 없음)
- 개선 후 결과: [스냅샷 배치 저장 적용 후](monthly-close-batch-insert.md)
- 회차별 원시 측정값: [monthly-close-baseline.csv](monthly-close-baseline.csv) (`round=0`은 워밍업)

## 요약

- 12개월을 마감하는 데 걸린 시간의 중앙값은 37.2초다. 스냅샷 저장이 26.2초(70.5%), 집계가 10.0초(26.9%)다.
- **모든 달에서 스냅샷 저장이 가장 오래 걸렸다.** 저장 시간은 스냅샷 건수에 비례해 건당 약 0.14ms다.
- 집계 시간은 누적 원장 건수를 따라 1월 0.12초에서 12월 1.52초로 늘었다.

## 측정 결과

5회 측정의 월별 중앙값이며, 시간 단위는 ms다. 항목마다 중앙값을 따로 구했다.

| 마감 월 | 누적 원장 | 스냅샷 | 집계 | 스냅샷 저장 | HOLD | 전체 | 저장 비중 | 건당 저장(µs) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 2018-01 | 21,027 | 4,832 | 121 | 700 | 6 | 848 | 83% | 145 |
| 2018-02 | 57,995 | 9,387 | 186 | 1,339 | 9 | 1,571 | 85% | 143 |
| 2018-03 | 108,520 | 8,723 | 349 | 1,245 | 9 | 1,638 | 76% | 143 |
| 2018-04 | 151,314 | 13,429 | 490 | 1,907 | 12 | 2,490 | 77% | 142 |
| 2018-05 | 199,941 | 16,155 | 632 | 2,307 | 13 | 3,023 | 76% | 143 |
| 2018-06 | 247,530 | 19,233 | 771 | 2,729 | 16 | 3,592 | 76% | 142 |
| 2018-07 | 296,293 | 20,294 | 916 | 2,890 | 16 | 3,901 | 74% | 142 |
| 2018-08 | 343,244 | 18,817 | 1,036 | 2,684 | 16 | 3,826 | 70% | 143 |
| 2018-09 | 388,916 | 15,685 | 1,163 | 2,268 | 13 | 3,537 | 64% | 145 |
| 2018-10 | 435,437 | 18,642 | 1,320 | 2,671 | 16 | 4,092 | 65% | 143 |
| 2018-11 | 479,998 | 21,485 | 1,444 | 3,084 | 18 | 4,623 | 67% | 144 |
| 2018-12 | 515,269 | 16,057 | 1,523 | 2,327 | 14 | 3,960 | 59% | 145 |

- 월별 전체 시간의 최댓값과 최솟값 차이는 중앙값의 4.5% 이내였다.
- 워밍업을 포함한 72번의 마감 모두 스냅샷 건수와 잔액 합계가 변환 스크립트가 따로 계산한 기대값과 같았다.

### 측정 구간

| 구간 | 포함하는 작업 |
|---|---|
| 집계 | `findOutstandingBalancesThrough()` 호출 (SQL 실행, 결과 전송, 엔티티 변환) |
| 스냅샷 저장 | `CloseAccrualSnapshotRepository.saveAll()` 호출. 커밋은 제외 |
| HOLD | HOLD 조회와 저장. 대상 데이터는 0건 |
| 전체 | 마감 서비스 호출부터 커밋 완료까지 |

`IDENTITY` 키는 `saveAll()` 안에서 INSERT가 바로 실행되므로 저장 구간에 INSERT 시간이 포함된다.

## 저장 구간 분석

MySQL `performance_schema`의 문장 통계(워밍업 포함 6회)는 다음과 같다.

- `INSERT INTO close_accrual_snapshot` 실행 횟수는 1,096,434회로, 저장한 스냅샷 수(182,739건 × 6회)와 같다. **한 건마다 INSERT가 한 번씩 나간다.**
- DB가 INSERT 한 번을 처리한 시간은 평균 25.7µs였다. 애플리케이션에서 잰 건당 저장 시간은 약 143µs다.
- 따라서 저장 시간의 대부분은 DB의 INSERT 처리 밖에서 쓰였다. 네트워크 왕복과 JPA 처리로 추정하지만, 둘을 나눠 재지는 않았다.

## 집계 쿼리의 EXPLAIN ANALYZE

Hibernate가 실행한 SQL을 그대로 사용했다. 각각 두 번 실행했고 아래는 두 번째 결과다.

```text
2018-12-31 기준
-> Sort: ae1_0.purchase_order_line_id  (actual time=1622..1623 rows=16057 loops=1)
    -> Filter: (sum(ae1_0.amount) <> 0)  (actual time=1566..1619 rows=16057 loops=1)
        -> Table scan on <temporary>  (actual time=1566..1609 rows=214018 loops=1)
            -> Aggregate using temporary table  (actual time=1566..1566 rows=214017 loops=1)
                -> Nested loop inner join  (actual time=0.316..503 rows=515269 loops=1)
                    -> Filter: (posting_date <= DATE'2018-12-31')  (actual time=0.31..117 rows=515269 loops=1)
                        -> Table scan on ae1_0  (actual time=0.31..91.8 rows=515269 loops=1)
                    -> Single-row index lookup on pol1_0 using PRIMARY  (actual time=646e-6..661e-6 rows=1 loops=515269)
```

| 단계 | 1월 | 12월 | 해석 |
|---|---:|---:|---|
| 원장 전체 스캔과 날짜 필터 | 약 105ms | 약 117ms | 두 달 모두 515,269건을 전부 읽는다. |
| 발주 라인 조인 | 약 12ms | 약 386ms | 집계 전에 조인하므로 원장 건수만큼 PK를 조회한다. |
| 임시 테이블 집계 | 약 14ms | 약 1,063ms | **12월에는 가장 큰 비용이다.** 214,018개 라인을 묶는다. |
| 0원 제외와 정렬 | 약 3ms | 약 57ms | 12월은 214,018개 중 16,057개만 남는다. |

시간은 상위 단계의 누적 시간에서 하위 단계를 뺀 근사값이다.

- 12월은 원장 전체가 조건에 맞으므로 `posting_date` 인덱스를 추가해도 읽을 양이 줄지 않는다.
- 발주 라인의 컬럼을 모두 가져오면서 묶기 때문에 임시 테이블의 행이 넓다. 집계 쿼리 72번 중 60번에서 디스크 임시 테이블이 만들어졌다.
- 이미 정산이 끝난 라인도 매달 다시 집계한다. 12월에 묶은 라인의 92.5%는 잔액이 0이라 버려진다.

## 데이터

[BPI Challenge 2019](https://doi.org/10.4121/uuid:d06aff4b-79f0-45e6-8ec8-e19730c248f1)를 OCEL 2.0으로 변환한 [Zenodo 공개본](https://zenodo.org/records/22663565)(CC BY 4.0)을 사용했다. 원본 파일은 저장소에 포함하지 않는다.

- 파일: `BPIC19_ocel2.zip`, MD5 `06d7911d54db9a9f1ca33ad991488676`
- 원본: 발주 라인 251,734건, 이벤트 1,595,923건

| 적재 결과 | 건수 |
|---|---:|
| 원장 합계 | 515,269 |
| `GR_ACCRUAL` | 289,983 |
| `INVOICE_MATCH` | 217,678 |
| `CANCEL_OFFSET` | 7,608 |
| 발주 / 발주 라인 | 63,508 / 214,018 |
| 12개월 스냅샷 합계 | 182,739 |

### 변환 규칙

- 입고 기록은 `GR_ACCRUAL`(+), 송장 기록은 `INVOICE_MATCH`(−)로 바꾼다.
- 취소는 같은 라인에서 직전의 취소되지 않은 원장을 `CANCEL_OFFSET`으로 상쇄한다.
- `3-way match, invoice before GR` 유형은 이벤트마다 라인 총액이 반복 기록된 것으로 보고, 취소되지 않은 입고 수와 송장 수로 각각 균등하게 나눈다. **균등 분할은 원본에 없는 가정이다.**
- `3-way match, invoice after GR` 유형은 이벤트에 기록된 금액을 그대로 쓴다.
- 전표일은 원본에 기록된 날짜를 쓴다.
- 원본에 수량이 없어 1로 채우고, 이벤트마다 입고 또는 송장 문서를 하나씩 만든다. FK와 CHECK 제약은 끄지 않았다.

### 제외 기준

| 대상 | 건수 | 이유 |
|---|---:|---|
| 위탁·2-way 라인의 이벤트 | 16,383 | 송장 또는 입고가 없어 잔액이 정리되지 않음 |
| 2019년 입고·송장 | 17,856 | 측정 기간 밖 |
| 2019년 취소 | 281 | 측정 기간 밖 |
| 원본을 찾을 수 없는 취소 | 1,989 | 상쇄할 원장이 없음 |
| 금액이 0인 입고·송장 | 1,186 | 잔액에 영향이 없음 |

## 실행 환경

| 항목 | 값 |
|---|---|
| 장비 | Apple M4, 메모리 16GB, macOS 27.2.1 |
| 애플리케이션 | Temurin 21.0.12.1, 힙 2GB 고정, Hibernate 7.4.5, Connector/J 9.7.0 |
| DB | MySQL 8.4.13, Docker Desktop 4.103.0 (CPU 10개, 메모리 약 7.7GiB) |
| DB 설정 | 이미지 기본값. 버퍼 풀 128MB, `innodb_flush_log_at_trx_commit=1`, `sync_binlog=1` |
| 테이블 크기 | `accrual_entry` 데이터 73MB, 인덱스 162MB |

측정 전용 컨테이너를 3318 포트에 따로 띄웠다. 측정하는 동안 개발 DB 컨테이너도 켜져 있었다.

## 측정 방법

1. 회차마다 스냅샷, 실행 이력, 마감 기간을 비운다. 원장은 그대로 둔다.
2. 1월부터 12월까지 차례로 마감한다.
3. 워밍업 1회를 버리고 5회를 측정한다.

아래 절차를 현재 코드로 실행하면 배치 저장을 적용한 결과가 나온다. 이 문서의 값을 재현하려면 `4106278` 커밋에서 실행한다.

측정 코드는 `backend/src/benchmark`에 있으며 `./gradlew test`와 CI에서 실행되지 않는다. 구간별 시간은 리포지토리 빈을 감싸서 쟀다.

```bash
docker run -d --name procurement-bench-mysql -p 127.0.0.1:3318:3306 \
  -e MYSQL_DATABASE=procurement_bench -e MYSQL_USER=procurement \
  -e MYSQL_PASSWORD=procurement -e MYSQL_ROOT_PASSWORD=root \
  -e TZ=Asia/Seoul mysql:8.4

cd backend
mkdir -p ~/datasets/bpi-2019/extracted
python3 -I src/benchmark/scripts/extract_bpi2019.py ~/datasets/bpi-2019/BPIC19_ocel2.zip ~/datasets/bpi-2019/extracted
python3 -I src/benchmark/scripts/convert_bpi2019.py ~/datasets/bpi-2019/extracted ~/datasets/bpi-2019/tsv
./gradlew benchmarkMigrate
src/benchmark/scripts/load.sh ~/datasets/bpi-2019/tsv
./gradlew benchmarkClose   # 결과: build/benchmark-close.csv
```

## 한계

- 금액 일부가 가정으로 나눈 값이므로 잔액을 실제 기업의 수치로 해석할 수 없다. 이 데이터는 마감 시간을 재는 용도로만 쓴다.
- 1년 치 원장을 모두 넣고 측정했다. 실제 1월 마감 시점에는 2월 이후 원장이 없으므로, 앞쪽 달의 집계 시간은 실제보다 길 수 있다.
- HOLD 데이터가 없어 HOLD 스냅샷 비용은 측정하지 못했다.
- 한 장비에서 앱과 DB를 함께 실행했다. DB가 원격에 있으면 한 건씩 저장하는 비용이 달라진다.
- 마감과 동시에 들어오는 입고·송장 요청의 영향은 측정하지 않았다.
