#!/usr/bin/env python3
"""Exports every Gatling run under load-tests/target/gatling/ into results.csv."""

import csv
import glob
import html
import os
import re

REPORTS = os.path.join(os.path.dirname(__file__), "..", "..", "load-tests", "target", "gatling")
OUTPUT = os.path.join(os.path.dirname(__file__), "results.csv")
FIELDS = ["run_utc", "scenario", "strategy", "wallets", "merchant_shards", "hot_ratio", "target_rps",
          "requests", "ok", "errors", "error_pct", "p50_ms", "p75_ms", "p95_ms", "p99_ms",
          "max_ms", "mean_ms"]

# "ATOMIC, 1000 wallets, 1000 rps"  or  "HOT PESSIMISTIC, 16 shards, 800 rps, 1000 wallets, hot=1.0"
DESCRIPTION = re.compile(r"(HOT )?(\w+), (\d+) (wallets|shards), (\d+) rps")


def parse(report, simulation):
    """Reads one Gatling report. `simulation` is the class that actually ran,
    taken from the report directory name: a run whose description disagrees with
    it is stale (an earlier version of the scripts could mislabel a run), so it
    is skipped rather than quietly recorded as something it was not."""
    text = open(report).read()
    text = re.sub(r"<script.*?</script>|<style.*?</style>", "", text, flags=re.S)
    text = re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", " ", text)))
    description = re.search(r"Description: (.*?) Stats ", text)
    stats = re.search(r"All Requests 0 ((?:[\d.,-]+ ){12}[\d.,-]+)", text)
    if not (description and stats):
        return None
    run = DESCRIPTION.match(description.group(1))
    if not run:
        return None  # a run started without the benchmark scripts

    hot, strategy, count, unit, rps = run.groups()
    scenario = "hot" if hot else "uniform"
    actually_hot = simulation.startswith("hotmerchantsimulation")
    if bool(hot) != actually_hot:
        print(f"  skipping {os.path.basename(os.path.dirname(report))}: "
              f"described as '{description.group(1)}' but {simulation} ran")
        return None
    shards = count if unit == "shards" else "1"
    wallets = count if unit == "wallets" else ""
    # Later runs append the wallet count and hot ratio; older ones used the defaults.
    extra_wallets = re.search(r"rps, (\d+) wallets", description.group(1))
    if extra_wallets:
        wallets = extra_wallets.group(1)
    hot_ratio = re.search(r"hot=([\d.]+)", description.group(1))

    date = re.search(r"Date: (\S+ \S+) GMT", text)
    values = stats.group(1).split()
    return dict(zip(FIELDS, [
        date.group(1) if date else "", scenario, strategy, wallets, shards,
        hot_ratio.group(1) if hot_ratio else "", rps,
        values[0], values[1], values[2], values[3],
        values[6], values[7], values[8], values[9], values[10], values[11],
    ]))


def main():
    rows = []
    for directory in sorted(glob.glob(os.path.join(REPORTS, "*simulation-*"))):
        report = os.path.join(directory, "index.html")
        if os.path.exists(report):
            row = parse(report, os.path.basename(directory))
            if row:
                rows.append(row)
    if not rows:
        raise SystemExit(f"No Gatling reports found in {REPORTS}")

    rows.sort(key=lambda r: (r["scenario"], int(r["target_rps"]), r["run_utc"]))
    with open(OUTPUT, "w", newline="") as output:
        writer = csv.DictWriter(output, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(rows)
    print(f"{len(rows)} runs written to {OUTPUT}")


if __name__ == "__main__":
    main()
