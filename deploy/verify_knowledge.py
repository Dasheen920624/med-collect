"""Read the latest active collector version of each synced business record."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import getpass
import json
import os
from pathlib import Path
import sys
import time

from collect_urls import Collector, report_lock, save


def latest_synced(collector):
    rows = []
    expected_total = None
    while True:
        page = collector.request("/api/knowledge?status=SYNCED&size=100&page=" + str(len(rows) // 100 + 1))
        if expected_total is not None and page["total"] != expected_total:
            raise ValueError("已同步列表在核验期间发生变化，请重新读取")
        expected_total = page["total"]
        rows.extend(page["rows"])
        if len(rows) == expected_total:
            break
        if len(page["rows"]) < 100:
            raise ValueError("已同步列表在核验期间发生变化，请重新读取")
    if len({row["id"] for row in rows}) != len(rows):
        raise ValueError("已同步列表分页出现重复稿件，请重新读取")

    latest = {}
    for row in sorted(rows, key=lambda item: (item.get("versionNo") or 0, item["updatedAt"]), reverse=True):
        if row.get("remoteId"):
            latest.setdefault(row["remoteId"], row)
    return len(rows), list(latest.values())


def verify(collector, row):
    result = {key: row[key] for key in ("id", "materialId", "remoteId", "title", "typeCode", "knowledgeClass")}
    for delay in (0, 1):
        if delay:
            time.sleep(delay)
        try:
            receipt = collector.request("/api/knowledge/" + row["id"] + "/sync-receipt")
            if receipt.get("remoteId") != row["remoteId"] or not receipt.get("baseline"):
                raise ValueError("收到的回执缺少业务主键或核验依据，请核对服务版本")
            result.pop("error", None)
            result["receipt"] = receipt
            break
        except (OSError, ValueError, AttributeError) as exc:
            result["error"] = str(exc)
    return result


def summarize(records):
    checks = ("categoryMatches", "titleMatches", "summaryMatches", "sourceMatches",
              "fieldsMatch", "relationsMatch", "originalMatches", "pdfMatches")
    states = Counter()
    findings = Counter()
    for row in records:
        receipt = row.get("receipt")
        if receipt is None:
            states["readErrors"] += 1
            continue
        issues = receipt.get("qualityIssues", [])
        findings.update(issues)
        if any(receipt.get(key) is False for key in checks) or issues or receipt.get("validFlag") == "9":
            states["needsReview"] += 1
        else:
            states["noAutomatedFindings"] += 1
    return {"readErrors": states["readErrors"], "needsReview": states["needsReview"],
            "noAutomatedFindings": states["noAutomatedFindings"], "qualityIssues": dict(findings)}


def main():
    parser = argparse.ArgumentParser(description="逐个回读当前 4.23 业务知识，保存核验差异和质量提示。")
    parser.add_argument("--base", default=os.environ.get("MEDCOLLECT_BASE", "http://127.0.0.1:18085"))
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--workers", type=int, choices=(1, 2, 3, 4), default=2)
    parser.add_argument("--password-stdin", action="store_true", help="从标准输入读取账号和密码，每行一项")
    args = parser.parse_args()
    if args.password_stdin:
        user = sys.stdin.readline().strip()
        password = sys.stdin.readline().rstrip("\r\n")
    else:
        user = input("采集账号 ").strip()
        password = getpass.getpass("采集密码 ")
    collector = Collector(args.base, user, password)
    draft_count, rows = latest_synced(collector)
    report = {"observedAt": datetime.now(timezone.utc).isoformat(), "base": args.base,
              "syncedDrafts": draft_count, "businessIds": len(rows)}
    with report_lock(args.report), ThreadPoolExecutor(max_workers=args.workers) as pool:
        records = []
        for record in pool.map(lambda row: verify(collector, row), rows):
            records.append(record)
            if len(records) % 50 == 0:
                print("已核验 {}/{} 个业务 ID".format(len(records), len(rows)), file=sys.stderr, flush=True)
        summary = summarize(records)
        report.update(summary=summary, records=records)
        save(args.report, report)
    print(json.dumps({"syncedDrafts": draft_count, "businessIds": len(rows), **summary}, ensure_ascii=False))
    return 1 if summary["readErrors"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
