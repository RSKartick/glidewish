"""Read-only diagnostic for an explicitly selected, locally allowed test app."""
import argparse
import subprocess

from device import AdbDevice, window_id, window_metadata
from domain import Policy
from scope import policy_for, read_json
from screen import parse_screen


def allowed(package):
    return policy_for(package, read_json("config.json")) == Policy.ALLOWED


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Authorized test device serial")
    parser.add_argument("--package", required=True, help="Expected allowlisted foreground package")
    args = parser.parse_args(argv)
    reason = "could not read local policy"
    try:
        if not allowed(args.package):
            print("FAIL - package is not explicitly allowed")
            return 1
        reason = "device selection failed or ADB unavailable"
        device = AdbDevice(serial=args.serial, authorized={args.serial})
        reason = "could not read window metadata"
        report = device._window_report()
        for index, (kind, owner) in enumerate(window_metadata(report)):
            print(f"Window {index} type={kind} package={owner}")
        reason = "foreground window or extra window rejected"
        initial = window_id(report, args.package)
        reason = "UI dump failed"
        xml = device._dump_once()
        reason = "foreground changed or window check failed after dump"
        if window_id(device._window_report(), args.package) != initial or not allowed(args.package):
            print("FAIL - foreground or policy changed")
            return 1
        reason = "UI dump rejected by hierarchy or ownership checks"
        parse_screen(xml, args.package, 1, android=True, window=initial)
    except KeyboardInterrupt:
        print("FAIL - cancelled")
        return 1
    except subprocess.TimeoutExpired:
        print("FAIL - ADB timeout")
        return 1
    except Exception:
        # Raw ADB exceptions can include private UI data. Report only the stage.
        print(f"FAIL - {reason}")
        return 1
    print("PASS - stable approved window and one valid UI dump")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
