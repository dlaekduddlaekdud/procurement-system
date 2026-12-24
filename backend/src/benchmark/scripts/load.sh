#!/usr/bin/env bash
# 측정 전용 컨테이너에만 적재한다. 스키마는 benchmarkMigrate가 먼저 만들어야 한다.
set -euo pipefail
TSV_DIR="$1"
CONTAINER=procurement-bench-mysql
DATABASE=procurement_bench

run_sql() { docker exec -i -e MYSQL_PWD=root "$CONTAINER" mysql --default-character-set=utf8mb4 -uroot "$DATABASE" "$@"; }

existing=$(run_sql -N -e "select count(*) from accrual_entry")
if [ "$existing" != "0" ]; then
  echo "이미 원장 ${existing}건이 있어 적재하지 않습니다." >&2
  exit 1
fi

docker exec "$CONTAINER" mkdir -p /var/lib/mysql-files/bpi
docker cp -q "$TSV_DIR/." "$CONTAINER:/var/lib/mysql-files/bpi/"

run_sql <<'SQL'
insert into app_user (id, email, password_hash, name) values (1, 'benchmark@example.com', 'not-a-login', '측정용 사용자');
insert into item (id, code, name, unit) values (1, 'BPI-ITEM', '측정용 품목', 'EA');
SQL

load() { run_sql -e "load data infile '/var/lib/mysql-files/bpi/$1.tsv' into table $1 character set utf8mb4 ($2)"; echo "적재: $1"; }

load vendor "id, code, name, business_registration_number"
load purchase_request "id, request_number, requester_id, department_id, title, status, request_date"
load purchase_request_line "id, purchase_request_id, line_number, item_id, quantity, unit, estimated_unit_price, estimated_amount"
load purchase_order "id, order_number, purchase_request_id, vendor_id, buyer_id, warehouse_id, status, order_date, currency"
load purchase_order_line "id, purchase_order_id, purchase_request_line_id, line_number, item_id, quantity, unit, unit_price, supply_amount, tax_amount, total_amount"

load_receipts() {
  load goods_receipt "id, receipt_number, purchase_order_id, warehouse_id, received_by, status, posting_date, received_at"
  load goods_receipt_line "id, goods_receipt_id, purchase_order_line_id, line_number, quantity"
}
load_invoices() {
  load invoice "id, invoice_number, purchase_order_id, vendor_id, received_by, status, invoice_date, posting_date, currency, supply_amount, tax_amount, total_amount"
  load invoice_line "id, invoice_id, purchase_order_line_id, line_number, quantity, unit_price, supply_amount, tax_amount, total_amount"
}
load_receipts & receipts=$!
load_invoices & invoices=$!
wait "$receipts"
wait "$invoices"

load accrual_entry "id, entry_number, entry_type, purchase_order_line_id, goods_receipt_line_id, invoice_line_id, reversal_of_id, amount, currency, posting_date, period, created_by"
run_sql -e "analyze table accrual_entry, purchase_order_line"
docker exec "$CONTAINER" rm -r /var/lib/mysql-files/bpi
