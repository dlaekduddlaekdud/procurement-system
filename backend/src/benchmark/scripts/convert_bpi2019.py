"""추출한 BPI 2019 CSV를 측정용 테이블별 TSV로 변환한다.

사용법: python3 -I convert_bpi2019.py <추출 폴더> <TSV 출력 폴더>
규칙과 제외 기준은 docs/performance/monthly-close-baseline.md에 정리했다.
"""
import csv
import json
import os
import sys
import uuid
from collections import Counter, defaultdict

GR, IV = "Record Goods Receipt", "Record Invoice Receipt"
CANCEL_OF = {"Cancel Goods Receipt": GR, "Cancel Invoice Receipt": IV}
CREATE = "Create Purchase Order Item"
INVOICE_BEFORE_GR = "3-way match, invoice before GR"
TARGET_CATEGORIES = {INVOICE_BEFORE_GR, "3-way match, invoice after GR"}
LAST_DATE = "2018-12-31"
NULL = r"\N"


class Posting:
    def __init__(self, case, time, order, kind, cents):
        self.case, self.time, self.order, self.kind, self.cents = case, time, order, kind, cents
        self.cancelled_by = None


def read_cases(folder):
    with open(f"{folder}/cases.csv") as f:
        return {row["case"]: row for row in csv.DictReader(f)}


def read_events(folder, cases, stats):
    events, created = defaultdict(list), {}
    with open(f"{folder}/events.csv") as f:
        for row in csv.DictReader(f):
            kind, case = row["type"], row["case"]
            if kind == CREATE:
                created[case] = min(row["time"], created.get(case, row["time"]))
            elif kind in (GR, IV) or kind in CANCEL_OF:
                if cases[case]["cat"] not in TARGET_CATEGORIES:
                    stats["제외: 위탁·2-way 이벤트"] += 1
                    continue
                cents = round(float(row["amount"]) * 100)
                events[case].append((row["time"], float(row["idx"]), kind, cents))
    return events, created


def pair_cancellations(case, events, stats):
    postings, open_stack = [], {GR: [], IV: []}
    for time, order, kind, cents in sorted(events):
        if kind in (GR, IV):
            posting = Posting(case, time, order, kind, cents)
            postings.append(posting)
            open_stack[kind].append(posting)
        elif open_stack[CANCEL_OF[kind]]:
            open_stack[CANCEL_OF[kind]].pop().cancelled_by = (time, order)
        else:
            stats["제외: 원본 없는 취소"] += 1
    return postings


def split_line_total(postings):
    # 이 유형은 모든 이벤트에 라인 총액이 반복 기록되므로 그대로 쓰면 금액이 중복된다.
    for kind in (GR, IV):
        same_kind = [p for p in postings if p.kind == kind]
        if not same_kind:
            continue
        live = [p for p in same_kind if p.cancelled_by is None]
        total, count = same_kind[0].cents, max(1, len(live))
        for posting in same_kind:
            posting.cents = total // count
        if live:
            live[-1].cents += total - total // count * count


def build_ledger(cases, events, stats):
    ledger = []
    for case, case_events in events.items():
        postings = pair_cancellations(case, case_events, stats)
        if cases[case]["cat"] == INVOICE_BEFORE_GR:
            split_line_total(postings)
        for p in postings:
            if p.time[:10] > LAST_DATE:
                stats["제외: 2019년 입고·송장"] += 1
            elif p.cents == 0:
                stats["제외: 금액 0"] += 1
            else:
                ledger.append((p.time, p.order, p, False))
                if p.cancelled_by and p.cancelled_by[0][:10] > LAST_DATE:
                    stats["제외: 2019년 취소"] += 1
                elif p.cancelled_by:
                    ledger.append((*p.cancelled_by, p, True))
    ledger.sort(key=lambda e: (e[0], e[1], e[2].case, e[3]))
    return ledger


def money(cents):
    sign = "-" if cents < 0 else ""
    return f"{sign}{abs(cents) // 100}.{abs(cents) % 100:02d}"


def when(time):
    return time.replace("T", " ").replace("Z", "")


def write_documents(out, cases, created, ledger):
    used = sorted({entry[2].case for entry in ledger})
    order_total = {}
    for _, _, p, _ in ledger:
        order_total[p.case] = max(order_total.get(p.case, 0), p.cents)
    orders, order_date, vendors = {}, {}, {}
    for case in used:
        po = case.split("_")[0]
        orders.setdefault(po, len(orders) + 1)
        order_date[po] = min(created[case][:10], order_date.get(po, "9999"))
        vendors.setdefault(cases[case]["vendor"], len(vendors) + 1)
    po_vendor = {}
    for case in used:
        po_vendor.setdefault(case.split("_")[0], vendors[cases[case]["vendor"]])
    line_id = {case: i for i, case in enumerate(used, 1)}

    out("vendor", ([i, v, v, v] for v, i in vendors.items()))
    out("purchase_request", ([i, f"PR-{po}", 1, 1, f"BPI {po}", "APPROVED", order_date[po]] for po, i in orders.items()))
    out("purchase_order", ([i, f"PO-{po}", i, po_vendor[po], 1, 1, "SENT", order_date[po], "EUR"] for po, i in orders.items()))

    def lines(columns):
        for case in used:
            po, item = case.split("_")
            yield columns(line_id[case], orders[po], int(item), money(order_total[case]))
    out("purchase_request_line", lines(lambda i, po, no, amt: [i, po, no, 1, 1, "EA", amt, amt]))
    out("purchase_order_line", lines(lambda i, po, no, amt: [i, po, i, no, 1, 1, "EA", amt, amt, 0, amt]))
    return line_id, orders, po_vendor


def write_postings(out, ledger, line_id, orders, po_vendor):
    rows = defaultdict(list)
    entry_id, document_id = {}, Counter()
    for i, (time, _, p, is_cancel) in enumerate(ledger, 1):
        number = "AE-" + str(uuid.uuid5(uuid.NAMESPACE_OID, str(i))).upper()
        day, line = time[:10], line_id[p.case]
        signed = p.cents if p.kind == GR else -p.cents
        source = [NULL, NULL, NULL]
        if is_cancel:
            kind, signed, source[2] = "CANCEL_OFFSET", -signed, entry_id[id(p)]
        else:
            entry_id[id(p)] = i
            document_id[p.kind] += 1
            doc = document_id[p.kind]
            po = p.case.split("_")[0]
            status = "CANCELLED" if p.cancelled_by and p.cancelled_by[0][:10] <= LAST_DATE else None
            if p.kind == GR:
                kind, source[0] = "GR_ACCRUAL", doc
                rows["goods_receipt"].append([doc, f"GR-{doc}", orders[po], 1, 1, status or "POSTED", day, when(time)])
                rows["goods_receipt_line"].append([doc, doc, line, 1, 1])
            else:
                kind, source[1], amt = "INVOICE_MATCH", doc, money(p.cents)
                rows["invoice"].append([doc, f"INV-{doc}", orders[po], po_vendor[po], 1, status or "RECEIVED", day, day, "EUR", amt, 0, amt])
                rows["invoice_line"].append([doc, doc, line, 1, 1, amt, amt, 0, amt])
        rows["accrual_entry"].append([i, number, kind, line, *source, money(signed), "EUR", day, day[:7].replace("-", ""), 1])
    for table, values in rows.items():
        out(table, values)
    return rows["accrual_entry"]


def expected_by_month(entries):
    balance, month_rows, result = Counter(), defaultdict(list), {}
    for row in entries:
        line, amount, period = row[3], row[7], row[10]
        month_rows[period].append((line, round(float(amount) * 100)))
    cumulative = 0
    for month in sorted(month_rows):
        for line, cents in month_rows[month]:
            balance[line] += cents
        cumulative += len(month_rows[month])
        open_items = [v for v in balance.values() if v]
        result[month] = {"ledger": cumulative, "snapshots": len(open_items), "balance": money(sum(open_items))}
    return result


def main():
    source, target = sys.argv[1:]
    os.makedirs(target, exist_ok=True)

    def out(table, rows):
        with open(f"{target}/{table}.tsv", "w") as f:
            f.writelines("\t".join(map(str, row)) + "\n" for row in rows)

    stats = Counter()
    cases = read_cases(source)
    events, created = read_events(source, cases, stats)
    ledger = build_ledger(cases, events, stats)
    line_id, orders, po_vendor = write_documents(out, cases, created, ledger)
    entries = write_postings(out, ledger, line_id, orders, po_vendor)
    with open(f"{target}/expected.json", "w") as f:
        json.dump(expected_by_month(entries), f, indent=1)
    print(json.dumps({"원장": dict(Counter(e[2] for e in entries)), "원장 합계": len(entries),
                      "발주": len(orders), "발주 라인": len(line_id), **stats}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
