#!/usr/bin/env python3
"""Exports every Gatling run under load-tests/target/gatling/ into results.csv."""

import csv
import glob
import html
import os
import re

REPORTS = os.path.join(os.path.dirname(__file__), "..", "..", "load-tests", "target", "gatling")
OUTPUT = os.path.join(os.path.dirname(__file__), "results.csv")
FIELDS = ["run_utc", "strategy", "wallets", "target_rps", "requests", "ok", "errors",
          "error_pct", "p50_ms", "p75_ms", "p95_ms", "p99_ms", "max_ms", "mean_ms"]


def parse(report):
    text = open(report).read()
    text = re.sub(r"<script.*?</script>|<style.*?</style>", "", text, flags=re.S)
    text = re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", text)))
    description = re.search(r"Description: (.*?) Stats ", text)
    stats = re.search(r"All Requests 0 ((?:[\d.,-]+ ){12}[\d.,-]+)", text)
    if not (description and stats):
        return None
    run = re.match(r"(\w+), (\d+) wallets, (\d+) rps", description.group(1))
    if not run:
        return None  # a run started without the benchmark script
    date = re.search(r"Date: (\S+ \S+) GMT", text)
    values = stats.group(1).split()
    strategy, wallets, rps = run.groups()
    return dict(zip(FIELDS, [
        date.group(1) if date else "", strategy, wallets, rps,
        values[0], values[1], values[2], values[3],
        values[6], values[7], values[8], values[9], values[10], values[11],
    ]))


def main():
    rows = []
    for directory in sorted(glob.glob(os.path.join(REPORTS, "transfersimulation-*"))):
        report = os.path.join(directory, "index.html")
        if os.path.exists(report):
            row = parse(report)
            if row:
                rows.append(row)
    if not rows:
        raise SystemExit(f"No Gatling reports found in {REPORTS}")

    rows.sort(key=lambda r: (int(r["wallets"]), int(r["target_rps"]), r["run_utc"]))
    with open(OUTPUT, "w", newline="") as output:
        writer = csv.DictWriter(output, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(rows)
    print(f"{len(rows)} runs written to {OUTPUT}")


if __name__ == "__main__":
    main()
