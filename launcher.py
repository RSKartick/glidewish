"""Small foreground launcher. No shell commands constructed from user input."""
import hashlib
import os
from pathlib import Path
import shutil

from device import AdbDevice
from main import main
from model import Paused
from scope import ROOT


def pinned_phone():
    if not shutil.which("adb"):
        for folder in (Path.home() / "Downloads/EXE/platform-tools-latest-windows/platform-tools",
                       Path.home() / "AppData/Local/Android/Sdk/platform-tools"):
            if (folder / "adb.exe").is_file():
                os.environ["PATH"] = str(folder) + os.pathsep + os.environ.get("PATH", "")
                break
    pin = (ROOT / ".phone.local").read_text(encoding="ascii").strip()
    report = AdbDevice.listing()
    candidates = [row.split()[0] for row in report.splitlines()[1:]
                  if len(row.split()) == 2 and row.split()[1] == "device"]
    matches = [s for s in candidates if hashlib.sha256(s.encode()).hexdigest() == pin]
    if len(matches) != 1:
        raise PermissionError
    return matches[0]


def launch():
    print("""
  GLIDEWISH    /    Phase 0

  1   Offline practice          Synthetic screens
  2   Gemini 4 Live             Synthetic screens
  3   Gemini 4 Live             Write one test phrase in Vivo Notes
  4   Vivo Notes only           Check test phrase locally
  5   Benchmark results         Local CSV
  6   Gemini screen navigation  Open Notes, create a note, and compose a sentence
  0   Exit
""")
    choice = input("Choose a number > ").strip()
    if choice in ("1", "2"):
        return main(["--live"] if choice == "2" else [])
    if choice == "6":
        import screen_note
        selected = ROOT / ".notes-package.local"
        package = (selected.read_text(encoding="ascii").strip() if selected.is_file()
                   else input("Approved Android package for Notes > ").strip())
        screen_note.execute(package)
        return 0
    if choice in ("3", "4"):
        if choice == "3":
            print('Only an empty, focused body can receive "Gemini Live test".')
        serial = pinned_phone()
        return main(["--live", "--notes", serial] if choice == "3" else ["--verify-note", serial])
    if choice == "5":
        import csv
        from bench import summary
        with (ROOT / "results.csv").open(encoding="utf-8", newline="") as stream:
            print("Gemini 4 Live / synthetic screens")
            summary(list(csv.DictReader(stream)))
    return 0


if __name__ == "__main__":
    try:
        launch()
    except (EOFError, KeyboardInterrupt):
        print("Cancelled")
    except PermissionError:
        print("Blocked. Check the pinned phone, Notes editor and keyboard visibility.")
    except Paused:
        print("Quota paused. No background retries.")
    except FileNotFoundError:
        print("Required local file or ADB is missing. See README.md.")
    except Exception:
        print("Stopped. Check your configuration and connection. Verify any existing input before retrying.")
