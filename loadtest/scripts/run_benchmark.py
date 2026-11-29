#!/usr/bin/env python3
"""
Unified k6 benchmark runner with Telemetry & CPU Profiling collection for DiagramIO Phase 2.

Collects:
  - System metadata (lscpu, uname, free, git rev-parse HEAD, feature flag env)
  - k6 summary metrics (p50, p95, p99, RPS, HTTP status code breakdown 2xx/304/409/413/429/503/500)
  - Per-process CPU% and RSS MB for k6, java, postgres, redis, nginx (+ k6 saturation check)
  - /actuator/prometheus snapshots before & after each scenario
  - Optional JFR (--profile-jfr) or async-profiler (--profile-async) CPU profiling hooks
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import os
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
K6_DIR = REPO_ROOT / "loadtest" / "k6"
DEFAULT_MANIFEST = REPO_ROOT / "loadtest" / "seed" / "seed-manifest.json"
DEFAULT_RESULTS_ROOT = REPO_ROOT / "loadtest" / "results"

SCENARIO_FILES = {
    "S1": "s1_regression_closed.js",
    "S2": "s2_list_search_open.js",
    "S3": "s3_hot_read_open.js",
    "S4": "s4_mixed_auth_flood_open.js",
}


def run_cmd_text(cmd: list[str]) -> str:
    try:
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=15, check=False)
        return (res.stdout or res.stderr or "").strip()
    except Exception as exc:
        return f"<unavailable: {exc}>"


def collect_system_info(out_dir: Path) -> dict[str, Any]:
    git_head = run_cmd_text(["git", "-C", str(REPO_ROOT), "rev-parse", "HEAD"])
    git_status = run_cmd_text(["git", "-C", str(REPO_ROOT), "status", "--short"])
    lscpu_out = run_cmd_text(["lscpu"])
    uname_out = run_cmd_text(["uname", "-a"])
    free_out = run_cmd_text(["free", "-h"])
    feature_envs = {
        k: v
        for k, v in sorted(os.environ.items())
        if k.startswith("DIAGRAMIO_FEATURES_") or k.startswith("FEATURE_")
    }

    content = [
        f"timestamp_utc: {dt.datetime.now(dt.timezone.utc).isoformat()}",
        f"git_head: {git_head}",
        f"git_status:\n{git_status or '(clean)'}",
        f"\n--- uname -a ---\n{uname_out}",
        f"\n--- free -h ---\n{free_out}",
        f"\n--- lscpu ---\n{lscpu_out}",
        f"\n--- Feature Flag Env ---\n{json.dumps(feature_envs, indent=2)}",
    ]
    (out_dir / "system_info.txt").write_text("\n".join(content) + "\n", encoding="utf-8")
    return {"gitHead": git_head, "cpuCount": os.cpu_count() or 1, "featureEnvs": feature_envs}


def fetch_prometheus(base_url: str, target_path: Path) -> bool:
    url = f"{base_url.rstrip('/')}/actuator/prometheus"
    try:
        req = urllib.request.Request(url, headers={"Accept": "text/plain; version=0.0.4; charset=utf-8"})
        with urllib.request.urlopen(req, timeout=10) as resp:
            text = resp.read().decode("utf-8", errors="replace")
            target_path.write_text(text, encoding="utf-8")
            return True
    except Exception as exc:
        target_path.write_text(f"# Failed to scrape {url}: {exc}\n", encoding="utf-8")
        return False


def find_java_app_pid() -> int | None:
    out = run_cmd_text(["ps", "-eo", "pid,comm,args"])
    for line in out.splitlines()[1:]:
        parts = line.strip().split(None, 2)
        if len(parts) < 3:
            continue
        pid_str, comm, args = parts
        if comm == "java" and ("diagramio" in args.lower() or "spring" in args.lower() or ".jar" in args.lower()):
            return int(pid_str)
    for line in out.splitlines()[1:]:
        parts = line.strip().split(None, 2)
        if len(parts) >= 2 and parts[1] == "java":
            return int(parts[0])
    return None


def classify_process(comm: str, args: str) -> str | None:
    low_comm = comm.lower()
    low_args = args.lower()
    if low_comm == "k6":
        return "k6"
    if low_comm == "java":
        return "java"
    if low_comm in ("postgres", "postmaster") or "postgresql" in low_args:
        return "postgres"
    if "redis-server" in low_comm or "redis-server" in low_args:
        return "redis"
    if low_comm == "nginx":
        return "nginx"
    return None


class ProcessTelemetrySampler:
    """Samples per-process CPU% and RSS MB at 1-second intervals during a k6 run."""

    def __init__(self, csv_path: Path) -> None:
        self.csv_path = csv_path
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, daemon=True)
        self.samples: list[dict[str, Any]] = []

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> dict[str, Any]:
        self._stop.set()
        self._thread.join(timeout=5)
        return self._summarize()

    def _run(self) -> None:
        with self.csv_path.open("w", newline="", encoding="utf-8") as fh:
            writer = csv.writer(fh)
            writer.writerow(["timestamp_utc", "service", "cpu_pct", "rss_mb", "proc_count"])
            while not self._stop.is_set():
                ts = dt.datetime.now(dt.timezone.utc).isoformat()
                agg: dict[str, list[float]] = {}
                try:
                    res = subprocess.run(
                        ["ps", "-eo", "pcpu,rss,comm,args"],
                        capture_output=True,
                        text=True,
                        timeout=3,
                        check=False,
                    )
                    for line in res.stdout.splitlines()[1:]:
                        parts = line.strip().split(None, 3)
                        if len(parts) < 4:
                            continue
                        pcpu, rss_kb, comm, args = parts
                        svc = classify_process(comm, args)
                        if svc is None:
                            continue
                        entry = agg.setdefault(svc, [0.0, 0.0, 0.0])
                        entry[0] += float(pcpu)
                        entry[1] += float(rss_kb) / 1024.0
                        entry[2] += 1.0
                except Exception:
                    pass

                for svc, (cpu, rss, cnt) in sorted(agg.items()):
                    row = {
                        "timestamp_utc": ts,
                        "service": svc,
                        "cpu_pct": round(cpu, 2),
                        "rss_mb": round(rss, 2),
                        "proc_count": int(cnt),
                    }
                    self.samples.append(row)
                    writer.writerow([ts, svc, row["cpu_pct"], row["rss_mb"], row["proc_count"]])
                fh.flush()
                self._stop.wait(1.0)

    def _summarize(self) -> dict[str, Any]:
        by_svc: dict[str, list[dict[str, Any]]] = {}
        for s in self.samples:
            by_svc.setdefault(s["service"], []).append(s)

        summary: dict[str, Any] = {}
        for svc, rows in sorted(by_svc.items()):
            cpus = [r["cpu_pct"] for r in rows]
            rss_vals = [r["rss_mb"] for r in rows]
            summary[svc] = {
                "samples": len(rows),
                "avgCpuPct": round(sum(cpus) / len(cpus), 2),
                "peakCpuPct": round(max(cpus), 2),
                "avgRssMb": round(sum(rss_vals) / len(rss_vals), 2),
                "peakRssMb": round(max(rss_vals), 2),
            }

        k6_peak = summary.get("k6", {}).get("peakCpuPct", 0.0)
        java_peak = summary.get("java", {}).get("peakCpuPct", 0.0)
        cpu_cores = os.cpu_count() or 1
        # Flag if k6 saturates a large share of total host CPU (> 50% of all cores) or outpaces app CPU heavily
        k6_saturated = (k6_peak > cpu_cores * 50.0) or (java_peak > 20.0 and k6_peak > java_peak * 1.2)
        summary["_k6CpuCheck"] = {
            "hostCpuCores": cpu_cores,
            "k6PeakCpuPct": k6_peak,
            "javaPeakCpuPct": java_peak,
            "k6NotSaturated": not k6_saturated,
        }
        return summary


def start_jfr(java_pid: int, out_file: Path) -> bool:
    jcmd = shutil.which("jcmd")
    if not jcmd:
        return False
    res = subprocess.run(
        [jcmd, str(java_pid), "JFR.start", "name=diagramio_loadtest", f"filename={out_file}", "settings=profile"],
        capture_output=True,
        text=True,
        check=False,
    )
    return res.returncode == 0


def stop_jfr(java_pid: int) -> None:
    jcmd = shutil.which("jcmd")
    if jcmd:
        subprocess.run([jcmd, str(java_pid), "JFR.stop", "name=diagramio_loadtest"], capture_output=True, check=False)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run DiagramIO k6 load tests (S1-S4) with telemetry & profiling")
    parser.add_argument("--scenarios", default="S1,S2,S3,S4", help="Comma-separated list: S1,S2,S3,S4 or ALL")
    parser.add_argument("--base-url", default=os.getenv("BASE_URL", "http://localhost:8080"))
    parser.add_argument("--manifest", default=os.getenv("MANIFEST_PATH", str(DEFAULT_MANIFEST)))
    parser.add_argument("--duration", default=os.getenv("DURATION", "20s"))
    parser.add_argument("--rate", default=os.getenv("RATE", "15"))
    parser.add_argument("--legit-rate", default=os.getenv("LEGIT_RATE", ""))
    parser.add_argument("--flood-rate", default=os.getenv("FLOOD_RATE", ""))
    parser.add_argument("--vus", default=os.getenv("VUS", "4"))
    parser.add_argument("--send-etag", default=os.getenv("SEND_ETAG", "false"))
    parser.add_argument("--accept-gzip", default=os.getenv("ACCEPT_GZIP", "false"))
    parser.add_argument("--k6-bin", default=os.getenv("K6_BIN", shutil.which("k6") or "k6"))
    parser.add_argument("--label", default="run", help="Run label for output directory")
    parser.add_argument("--out-dir", default="", help="Optional explicit output directory")
    parser.add_argument("--profile-jfr", action="store_true", help="Record JVM Flight Recorder (.jfr) during each scenario")
    parser.add_argument("--profile-async", default="", help="Path to async-profiler (asprof) binary for CPU flamegraph")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    scenarios = (
        ["S1", "S2", "S3", "S4"]
        if args.scenarios.strip().upper() == "ALL"
        else [s.strip().upper() for s in args.scenarios.split(",") if s.strip()]
    )
    for sc in scenarios:
        if sc not in SCENARIO_FILES:
            print(f"Unknown scenario '{sc}'. Valid values: {list(SCENARIO_FILES.keys())}", file=sys.stderr)
            return 2

    if not Path(args.manifest).exists():
        print(f"Manifest not found at {args.manifest}. Run loadtest/seed/seed_data.py first.", file=sys.stderr)
        return 2

    ts = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%d_%H%M%S")
    out_dir = Path(args.out_dir) if args.out_dir else (DEFAULT_RESULTS_ROOT / f"{ts}_{args.label}")
    out_dir.mkdir(parents=True, exist_ok=True)

    sys_info = collect_system_info(out_dir)
    scenario_reports: list[dict[str, Any]] = []
    any_failed = False

    for sc in scenarios:
        script_path = K6_DIR / SCENARIO_FILES[sc]
        summary_path = out_dir / f"k6_{sc}_summary.json"
        proc_csv = out_dir / f"process_metrics_{sc}.csv"
        proc_json = out_dir / f"process_summary_{sc}.json"

        fetch_prometheus(args.base_url, out_dir / f"prometheus_before_{sc}.txt")

        java_pid = find_java_app_pid() if (args.profile_jfr or args.profile_async) else None
        jfr_started = False
        async_proc = None

        if args.profile_jfr and java_pid:
            jfr_started = start_jfr(java_pid, out_dir / f"profile_{sc}.jfr")

        if args.profile_async and java_pid and Path(args.profile_async).exists():
            dur_secs = "".join(ch for ch in args.duration if ch.isdigit()) or "20"
            async_proc = subprocess.Popen(
                [args.profile_async, "-d", dur_secs, "-f", str(out_dir / f"flamegraph_{sc}.html"), str(java_pid)],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )

        sampler = ProcessTelemetrySampler(proc_csv)
        sampler.start()

        env = os.environ.copy()
        env.update(
            {
                "BASE_URL": args.base_url,
                "MANIFEST_PATH": str(Path(args.manifest).resolve()),
                "SUMMARY_PATH": str(summary_path.resolve()),
                "DURATION": str(args.duration),
                "RATE": str(args.rate),
                "VUS": str(args.vus),
                "SEND_ETAG": str(args.send_etag),
                "ACCEPT_GZIP": str(args.accept_gzip),
            }
        )
        if args.legit_rate:
            env["LEGIT_RATE"] = str(args.legit_rate)
        if args.flood_rate:
            env["FLOOD_RATE"] = str(args.flood_rate)

        print(f"\n>>> Running {sc} ({script_path.name}) against {args.base_url} ...")
        k6_res = subprocess.run([args.k6_bin, "run", str(script_path)], env=env, check=False)

        proc_summary = sampler.stop()
        proc_json.write_text(json.dumps(proc_summary, indent=2), encoding="utf-8")

        if jfr_started and java_pid:
            stop_jfr(java_pid)
        if async_proc is not None:
            async_proc.wait(timeout=15)

        fetch_prometheus(args.base_url, out_dir / f"prometheus_after_{sc}.txt")

        k6_summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}
        if k6_res.returncode != 0:
            any_failed = True

        scenario_reports.append(
            {
                "scenario": sc,
                "exitCode": k6_res.returncode,
                "k6": k6_summary,
                "process": proc_summary,
            }
        )

    # Render Markdown summary report
    lines = [
        f"# DiagramIO Load Test v2 Report ({args.label})",
        "",
        f"- **Git HEAD:** `{sys_info['gitHead']}`",
        f"- **Base URL:** `{args.base_url}`",
        f"- **Duration:** `{args.duration}` | **Rate:** `{args.rate}` | **VUs (S1):** `{args.vus}` | **ETag:** `{args.send_etag}` | **Gzip:** `{args.accept_gzip}`",
        "",
        "## Scenario Metrics",
        "",
        "| Scenario | RPS | p50 (ms) | p95 (ms) | p99 (ms) | 2xx | 304 | 409 | 429 | 503 | 500 | k6 Peak CPU% | Java Peak CPU% | PG Peak CPU% | k6 CPU Safe |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|",
    ]

    for r in scenario_reports:
        k6 = r["k6"]
        lat = k6.get("latencyMs", {})
        tp = k6.get("throughput", {})
        sc_codes = k6.get("statusCodes", {})
        proc = r["process"]
        k6_cpu = proc.get("k6", {}).get("peakCpuPct", 0.0)
        java_cpu = proc.get("java", {}).get("peakCpuPct", 0.0)
        pg_cpu = proc.get("postgres", {}).get("peakCpuPct", 0.0)
        cpu_safe = proc.get("_k6CpuCheck", {}).get("k6NotSaturated", True)
        lines.append(
            f"| {r['scenario']} | {tp.get('rps', 0)} | {lat.get('p50', 0)} | {lat.get('p95', 0)} | {lat.get('p99', 0)} "
            f"| {sc_codes.get('2xx', 0)} | {sc_codes.get('304', 0)} | {sc_codes.get('409', 0)} | {sc_codes.get('429', 0)} "
            f"| {sc_codes.get('503', 0)} | {sc_codes.get('500', 0)} | {k6_cpu} | {java_cpu} | {pg_cpu} | {'YES' if cpu_safe else 'WARN'} |"
        )

    report_path = out_dir / "report.md"
    report_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    (out_dir / "all_results.json").write_text(json.dumps(scenario_reports, indent=2), encoding="utf-8")
    print(f"\nReport written to: {report_path}")
    return 1 if any_failed else 0


if __name__ == "__main__":
    sys.exit(main())
