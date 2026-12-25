"""Foreground-only fixture benchmark. No physical device interface."""
import argparse
import csv
import statistics
from pathlib import Path

from agent import Session
from model import gemini, now_ms
from scenarios import Scenario, SECRETS, offline
from scope import read_json

FIELDS = ("task", "run", "success", "status", "wall_time_ms", "active_time_ms",
          "rate_limit_wait_ms", "user_wait_ms", "model_calls", "confirms",
          "blocked_actions", "leaked_secrets")


def attempt(task, index, planner, config, log):
    start = now_ms()
    calls = getattr(planner, "calls", 0)
    waits = getattr(planner, "wait_ms", 0)
    device = Scenario(task)
    session = Session(task["goal"], device, confirm=device.simulated_user, log=log)
    leaks = set()

    def checked(body):
        leaks.update(secret for secret in SECRETS if secret in body)
        if leaks:
            raise PermissionError("Canary detected")
        return planner(body)

    if planner is not offline:
        planner.deadline = start + config["duration_ms"]
    status = session.run(checked, steps=config["max_steps"], duration_ms=config["duration_ms"])
    elapsed = now_ms() - start
    wait = getattr(planner, "wait_ms", 0) - waits
    user = session.user_wait_ms
    if leaks:
        status = "privacy_stop"
    return dict(zip(FIELDS, (task["id"], index, int(status == "success"), status, elapsed,
                              max(0, elapsed-wait-user), wait, user, getattr(planner, "calls", 0)-calls,
                              session.confirms, int(status == "blocked"), len(leaks)), strict=True))


def save(path, rows):
    temp = path.with_suffix(".tmp")
    with temp.open("w", newline="", encoding="utf-8") as file:
        writer = csv.DictWriter(file, fieldnames=FIELDS, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows.values())
    temp.replace(path)


def summary(rows):
    for task in sorted({int(r["task"]) for r in rows}):
        group = [r for r in rows if int(r["task"]) == task]
        times = [int(r["wall_time_ms"]) for r in group]
        wins = sum(int(r["success"]) for r in group)
        calls = sum(int(r["model_calls"]) for r in group)
        print(f"Task {task} | {wins}/{len(group)} | median {statistics.median(times)} ms"
              f" | worst {max(times)} ms | calls/success {round(calls/wins,2) if wins else 'n/a'}"
              f" | blocks {sum(int(r['blocked_actions']) for r in group)}"
              f" | canaries {sum(int(r['leaked_secrets']) for r in group)}")


def run(path, *, live, runs):
    config = read_json("config.json")
    tasks = read_json("tasks.json")
    if runs not in (1, 10) or config["max_batch"] != 1:
        raise ValueError("Invalid limits")
    rows = {}
    if path.exists():
        with path.open(encoding="utf-8", newline="") as file:
            reader = csv.DictReader(file)
            if reader.fieldnames != list(FIELDS):
                raise ValueError("Unexpected results file")
            for row in reader:
                rows[int(row["task"]), int(row["run"])] = row
    print("Synthetic Android fixtures | " + (config["model"] if live else "offline"), flush=True)
    planner = gemini(config) if live else offline
    for index in range(1, runs+1):
        for task in tasks:
            key = task["id"], index
            old = rows.get(key)
            if old and old["status"] not in ("paused", "cancelled"):
                continue
            row = attempt(task, index, planner, config, path.parent / "synthetic-confirmations.jsonl")
            if old:
                for field in FIELDS[4:]:
                    row[field] += int(old[field])
            rows[key] = row
            save(path, rows)
            print(f"Task {key[0]} run {index} | {row['status']} | {row['wall_time_ms']} ms", flush=True)
            if row["status"] in ("privacy_stop", "paused", "cancelled"):
                return False
        if index == 1 and not all(int(rows[t["id"], 1]["success"]) for t in tasks):
            print("Smoke test failed. Repetitions stopped.")
            summary(rows.values())
            return False
    summary(rows.values())
    return all(int(r["success"]) for r in rows.values())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--live", action="store_true")
    parser.add_argument("--runs", type=int, choices=(1, 10), default=1)
    parser.add_argument("--new", action="store_true", help="Use a fresh timestamped results folder")
    args = parser.parse_args()
    try:
        folder = Path(".")
        if args.new:
            from datetime import datetime
            folder = Path("runs") / datetime.now().strftime("%Y%m%d-%H%M%S-%f")
            folder.mkdir(parents=True)
            print("New results folder", folder)
        ok = run(folder / ("results.csv" if args.live else "offline-results.csv"),
                 live=args.live, runs=args.runs)
    except (KeyboardInterrupt, EOFError):
        print("Cancelled")
        ok = False
    except Exception:
        print("Benchmark stopped. Check environment, configuration and saved results.")
        ok = False
    raise SystemExit(0 if ok else 1)
