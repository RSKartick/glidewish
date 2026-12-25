import os
import re
import shlex
import subprocess
import time
from dataclasses import dataclass
from urllib.parse import quote

from domain import Act, Direction, Policy, Verdict
from gate import decide, parse
from scope import NATIVE, NUMBER_TESTS, permitted
from screen import parse_fixture, parse_screen


@dataclass(frozen=True)
class Frame:
    package: str
    xml: str
    trusted_window: bool = True


class FakeDevice:
    def __init__(self, *frames):
        self.frames = list(frames)
        self.actions = []
        self.reads = 0
        self._serial = 0

    def _observe(self, scope, *, approved=False):
        if not self.frames:
            raise PermissionError("No device")
        frame = self.frames[0]
        if (not permitted(scope) or (scope.policy == Policy.ASK and approved is not True)
                or frame.package != scope.package or frame.trusted_window is not True):
            raise PermissionError("Foreground or window denied")
        if len(self.frames) > 1:
            self.frames.pop(0)
        self.reads += 1
        self._serial += 1
        return parse_fixture(frame.xml, scope.package, self._serial)

    def _perform(self, cmd, *, confirmed=False):
        self.actions.append(cmd)


SEARCH_URLS = {
    "in.amazon.mShop.android.shopping": "https://www.amazon.in/s?k=",
    "fixture.amazon": "https://www.amazon.com/s?k=",
    "fixture.youtube": "https://www.youtube.com/results?search_query=",
    "fixture.maps": "https://www.google.com/maps/dir/?api=1&destination=",
}


def input_text(value):
    # Android input text expands %s to a space. Reject ambiguous escapes.
    if not re.fullmatch(r"[ -~]{1,256}", value) or "%" in value or value.startswith("-"):
        raise ValueError("Unsupported input text")
    return shlex.join(["input", "text", value.replace(" ", "%s")])


def operation(scope, screen, cmd):
    if cmd.act == Act.TAP:
        return shlex.join(["input", "tap", *map(str, screen.nodes[cmd.node_id-1].point)])
    if cmd.act == Act.TYPE:
        focused = [n.id for n in screen.nodes if n.focused]
        if focused != [cmd.node_id]:
            raise PermissionError("Draft field is not uniquely focused")
        separator = " " if scope in NUMBER_TESTS and scope.label else ""
        return input_text(separator + cmd.text)
    if cmd.act == Act.SEARCH:
        template = SEARCH_URLS.get(scope.package) or SEARCH_URLS[NATIVE[scope.package]]
        url = template + quote(cmd.text, safe="")
        return shlex.join(["am", "start", "-a", "android.intent.action.VIEW",
                           "-d", url, "-p", scope.package])
    if cmd.act == Act.SCROLL:
        root = screen.nodes[0]
        x = root.point[0]
        _, top, _, bottom = root.bounds
        delta = (bottom - top) // 4
        if not delta:
            raise PermissionError("No scroll area")
        start, end = top + delta, bottom - delta
        if cmd.dir == Direction.DOWN:
            start, end = end, start
        return f"input swipe {x} {start} {x} {end} 300"
    raise PermissionError("Unsupported operation")


def select_device(listing, serial, authorized):
    lines = listing.strip().splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise PermissionError("Unrecognized device list")
    rows = [line.split() for line in lines[1:] if line.strip()]
    if not rows or any(len(row) != 2 for row in rows):
        raise PermissionError("Missing or ambiguous device")
    if serial is None:
        if len(rows) != 1:
            raise PermissionError("Specify a device serial")
        serial = rows[0][0]
    if (not isinstance(authorized, (set, frozenset, list, tuple)) or serial not in authorized
            or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._:-]*", serial)
            or [state for name, state in rows if name == serial] != ["device"]):
        raise PermissionError("Device is not an authorized online test device")
    return serial


PACKAGE_NAME = r"[a-zA-Z_]\w*(?:\.[a-zA-Z_]\w*)*"


def _window_blocks(report):
    for block in re.split(r"(?m)^[ \t]*Window #\d+ Window\{", report)[1:]:
        name, sep, body = block.partition("}:")
        if not sep or "\n" in name:
            raise PermissionError("Malformed window metadata")
        kinds = set(re.findall(r"\bty=([A-Z0-9_]+)(?=[\s}]|$)", body))
        owners = set(re.findall(r"(?<!\S)package=([^\s}]*)", body))
        kind = next(iter(kinds)) if len(kinds) == 1 else "unknown"
        owner = next(iter(owners)) if len(owners) == 1 else None
        if not owner or not re.fullmatch(PACKAGE_NAME, owner, re.ASCII):
            owner = None
        yield name, body, kind, owner


def window_metadata(report):
    """Expose only typed fields. Window titles and raw bodies are never returned."""
    for name, _, kind, owner in _window_blocks(report):
        if not owner:
            component = re.fullmatch(r"[a-fA-F0-9]+ u\d+ (" + PACKAGE_NAME + r")/[\w.$]+",
                                     name, re.ASCII)
            owner = component[1] if component else "unknown"
        yield kind, owner


def window_id(report, package, *, notes_keyboard=False, launcher=False, trusted_keyboard=None):
    """Accept one focused base application and recognized system surfaces."""
    component = re.escape(package) + r"/[\w.$]+"
    focus = re.findall(r"mCurrentFocus=Window\{([a-fA-F0-9]+ u0 " + component + r"(?: type=1)?)\}", report)
    app = re.findall(r"mFocusedApp=ActivityRecord\{\S+ u0 (" + component + r")\s", report)
    if (report.count("mCurrentFocus=") != 1 or report.count("mFocusedApp=") != 1
            or len(focus) != 1 or len(app) != 1
            or focus[0].split()[2].replace("/.", "/" + package + ".")
            != app[0].replace("/.", "/" + package + ".")):
        raise PermissionError("Uncertain foreground application")
    found = False
    for name, body, kind, owner in _window_blocks(report):
        if name != focus[0]:
            if (launcher and kind == "DRAWN_APPLICATION" and owner == package
                    and re.search(r"\balpha=0\.0\b", body) and "NOT_TOUCHABLE" in body):
                continue
            if (launcher and kind == "WALLPAPER" and owner == "com.android.systemui"
                    and "NOT_TOUCHABLE" in body and "NOT_FOCUSABLE" in body):
                continue
            keyboard = trusted_keyboard or (
                "com.google.android.inputmethod.latin" if notes_keyboard and package == "com.vivo.notes" else None)
            if (keyboard and kind == "INPUT_METHOD" and owner == keyboard
                    and "isVisible=true" in body and "isOnScreen=true" in body):
                continue
            if ("mHasSurface=false" in body and "isOnScreen=true" not in body
                    and "isVisible=true" not in body):
                continue
            # System bars are not application windows.
            if kind in ("STATUS_BAR", "NAVIGATION_BAR"):
                continue
            if kind == "NAVIGATION_BAR_PANEL" and owner == "com.android.systemui":
                continue
            if (kind == "WALLPAPER" and owner == "com.android.systemui"
                    and "isOnScreen=false" in body and "isVisible=false" in body
                    and "isOnScreen=true" not in body and "isVisible=true" not in body):
                continue
            raise PermissionError("Unverified extra window")
        if (found or kind != "BASE_APPLICATION" or (owner and owner != package)
                or "mHasSurface=true" not in body or "isOnScreen=true" not in body
                or "isVisible=true" not in body or re.search(r"\b(?:FLAG_)?SECURE\b", body)):
            raise PermissionError("Protected or ambiguous foreground window")
        found = True
    if not found:
        raise PermissionError("Missing foreground window")
    return focus[0]


class AdbDevice:
    deadline = None

    def __init__(self, *, authorized, serial=None):
        self.serial = select_device(self._run(["adb", "devices"]), serial, authorized)
        self._serial = 0
        self._last = None

    @classmethod
    def listing(cls):
        return cls._invoke(["adb", "devices"], 10)

    def _run(self, argv):
        timeout = 10
        if self.deadline is not None:
            remaining = self.deadline - time.monotonic_ns() // 1_000_000
            if remaining <= 0:
                raise TimeoutError
            timeout = min(timeout, remaining / 1000)
        return self._invoke(argv, timeout)

    @staticmethod
    def _invoke(argv, timeout):
        env = {k: v for k, v in os.environ.items() if k.upper() != "GEMINI_API_KEY"}
        result = subprocess.run(argv, shell=False, capture_output=True, timeout=timeout,
                                encoding="utf-8", env=env, stdin=subprocess.DEVNULL)
        if result.returncode:
            raise RuntimeError("ADB command failed")
        return result.stdout

    def _window_report(self):
        return self._run(["adb", "-s", self.serial, "shell", "dumpsys window"])

    def current_window_report(self):
        return "\n".join(self._run(["adb", "-s", self.serial, "shell", command])
                         for command in ("dumpsys window displays", "dumpsys window windows"))

    def media_session(self, scope):
        if (scope.task_id != 2 or scope.package != "com.google.android.youtube"
                or not self.serial.startswith("emulator-") or not permitted(scope)):
            raise PermissionError("Media verification is restricted to the test emulator")
        before = self._window(scope)
        report = self._run(["adb", "-s", self.serial, "shell", "dumpsys media_session"])
        if self._window(scope) != before:
            raise PermissionError("Player window changed")
        return report

    def _window(self, scope):
        if not permitted(scope):
            raise PermissionError("Package denied")
        return window_id(self._window_report(), scope.package)

    def _dump_once(self):
        output = self._run(["adb", "-s", self.serial, "shell", "-tt",
                            "uiautomator dump /dev/tty"])
        if not output.strip() or output.strip().startswith("ERROR: could not get idle state"):
            raise RuntimeError("UI dump unavailable")
        return re.sub(r"UI (?:hierchary|hierarchy) dumped to: /dev/tty\s*$", "", output.strip())

    def _observe(self, scope, *, approved=False):
        self._last = None
        if scope.policy == Policy.ASK and approved is not True:
            raise PermissionError("Read approval required")
        window = self._window(scope)
        for attempt in range(3):
            if attempt and self._window(scope) != window:
                raise PermissionError("Foreground changed")
            try:
                xml = self._dump_once()
            except (subprocess.TimeoutExpired, RuntimeError):
                continue
            if self._window(scope) != window:
                raise PermissionError("Foreground changed during observation")
            self._serial += 1
            screen = parse_screen(xml, scope.package, self._serial, android=True, window=window)
            self._last = scope, screen
            return screen
        raise RuntimeError("UI dump failed after three attempts")

    def _perform(self, cmd, *, confirmed=False):
        if self._last is None:
            raise PermissionError("No current observation")
        scope, screen = self._last
        self._last = None
        # Validate the complete command again before constructing any shell input.
        raw = {k: v for k, v in vars(cmd).items() if v is not None}
        raw["act"] = cmd.act.name
        if cmd.dir is not None:
            if type(cmd.dir) is not Direction:
                raise ValueError("Invalid direction")
            raw["dir"] = cmd.dir.value
        if parse(raw) != cmd:
            raise ValueError("Invalid command")
        verdict = decide(scope, screen, cmd)
        if verdict == Verdict.BLOCK or (verdict == Verdict.CONFIRM and confirmed is not True):
            raise PermissionError("Action denied")
        command = operation(scope, screen, cmd)
        if self._window(scope) != screen.window:
            raise PermissionError("Foreground changed before action")
        self._run(["adb", "-s", self.serial, "shell", command])
