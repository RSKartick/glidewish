"""Glidewish | Local Android assistant. Default runs on synthetic screens."""
import argparse
import json
import re

from agent import Session, terminal
from device import AdbDevice
from model import gemini, Paused
from scenarios import Scenario, offline
from scope import NATIVE, read_json, resolve


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--goal")
    parser.add_argument("--live", action="store_true", help="Use the configured free Gemini 4 Live key")
    parser.add_argument("--package", choices=list(NATIVE))
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--emulator", help="Serial of an isolated test emulator")
    modes.add_argument("--notes", metavar="SERIAL", help="One Gemini action in a prepared blank Vivo note")
    modes.add_argument("--verify-note", metavar="SERIAL", help="Check the test text locally without typing")
    args = parser.parse_args(argv)
    cfg = read_json("config.json")
    if cfg["max_batch"] != 1:
        print("Blocked. Only one proposal per turn is supported.")
        return 1
    if args.notes is not None or args.verify_note is not None:
        if args.package or args.goal or args.emulator or bool(args.notes) != args.live:
            print("Use --live --notes SERIAL to write or --verify-note SERIAL for a local check.")
            return 1
        from notes_test import execute
        planner = gemini(cfg) if args.notes else None
        result = execute(args.notes or args.verify_note, planner)
        print(json.dumps(dict(status=result, model_calls=getattr(planner, "calls", 0))))
        if result == "unverified":
            print("Do not repeat input. Hide the keyboard and use launcher option 4 or --verify-note SERIAL.")
        return 0 if result == "success" else 1
    if bool(args.package) != bool(args.emulator) or (args.emulator and (
            not args.live or not re.fullmatch(r"emulator-\d+", args.emulator))):
        print("Blocked. Device mode requires --live, --emulator emulator-N and --package.")
        return 1
    tasks = read_json("tasks.json")
    goal = args.goal
    if not goal:
        print("Glidewish   /   " + (args.package or "synthetic screens"))
        for task in tasks:
            print(f"  {task['id']}  {task['goal']}")
        goal = input("Task number or exact goal > ").strip()
    goal = next((t["goal"] for t in tasks if str(t["id"]) == goal), goal)
    try:
        scope = resolve(goal, native=args.package)
    except (PermissionError, ValueError):
        print("Blocked. Check the exact goal and local package allowlist.")
        return 1
    if args.emulator and scope.task_id not in (1, 2, 4):
        print("Blocked. No verified native workflow for this task.")
        return 1
    planner = gemini(cfg) if args.live else offline
    if args.emulator:
        if not terminal("Confirm this is a dedicated test emulator with no personal accounts or payment data"):
            return 1
        from probe import main as probe
        if probe(["--serial", args.emulator, "--package", args.package]):
            return 1
        device = AdbDevice(authorized={args.emulator}, serial=args.emulator)
    else:
        device = Scenario(next(t for t in tasks if t["id"] == scope.task_id))
    session = Session(goal, device, native=args.package)
    result = session.run(planner, steps=cfg["max_steps"], duration_ms=cfg["duration_ms"])
    print(json.dumps({"device": "emulator" if args.emulator else "synthetic",
                      "planner": cfg["model"] if args.live else "offline",
                      "status": result, "model_calls": getattr(planner, "calls", 0),
                      "rate_limit_wait_ms": getattr(planner, "wait_ms", 0),
                      "user_wait_ms": session.user_wait_ms, "confirms": session.confirms}))
    return 0 if result == "success" else 1


if __name__ == "__main__":
    try:
        status = main()
    except (KeyboardInterrupt, EOFError):
        print("Cancelled")
        status = 130
    except Paused:
        print("Quota paused. No automatic replay.")
        status = 1
    except PermissionError:
        print("Blocked. Check the selected device, foreground window and empty focused editor.")
        status = 1
    except FileNotFoundError:
        print("Check that Android platform-tools is on PATH and the project files are present.")
        status = 1
    except Exception:
        print("Stopped. Check configuration, free API access and device availability.")
        status = 1
    raise SystemExit(status)
