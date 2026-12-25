"""Gemini opens one new Vivo Notes editor and writes only to that fresh window."""
import logging
import re
import time
from dataclasses import replace

from domain import Verdict
from gate import allow_new_note, decide, parse
from model import gemini, now_ms
from notes_test import NotesDevice, field
from privacy import new_note_request
from scope import NEW_NOTE, permitted, read_json


class Creator(NotesDevice):
    def _window(self, task):
        from device import window_id
        if task != NEW_NOTE or not permitted(task):
            raise PermissionError("Notes disabled")
        window = window_id(self._window_report(), task.package, notes_keyboard=True)
        if window.split()[2] != "com.vivo.notes/com.vivo.notes.EditWidget":
            raise PermissionError("Not the new widget editor")
        return window

    def foreground(self):
        if not permitted(NEW_NOTE):
            raise PermissionError("Notes disabled")
        report = self._window_report()
        tokens = re.findall(r"mCurrentFocus=Window\{([0-9a-fA-F]+) u0 ", report)
        if len(tokens) != 1 or "mShowingLockscreen=true" in report:
            raise PermissionError("Uncertain or locked foreground")
        return tokens[0]

    def open_editor(self, command, observation, previous):
        if not allow_new_note(command, observation) or self.foreground() != previous:
            raise PermissionError("Launch denied or foreground changed")
        # Public widget entry point. Do not pass a note ID, data URI or text.
        result = self._run(["adb", "-s", self.serial, "shell",
                            "am start -W -a android.intent.action.MAIN -f 0x18000000 -n com.vivo.notes/.EditWidget"])
        if "Status: ok" not in result or "Error:" in result or "Warning:" in result:
            raise PermissionError("Widget launch not confirmed")
        time.sleep(0.6)
        window = self._window(NEW_NOTE)
        if window.split()[0] == previous:
            raise PermissionError("Existing editor reused")
        return window


def empty(screen, window):
    if screen.window != window:
        raise PermissionError("Editor changed")
    node = field(screen)
    if not node.clickable or not node.usable_bounds:
        raise PermissionError("Editor not writable")
    return node


def create(device, planner):
    before = device.foreground()
    launch = parse(planner(new_note_request(1)))
    if not allow_new_note(launch, 1):
        raise PermissionError("Expected a Notes launch")
    print("Gemini proposed OPEN_APP Notes. Using the Vivo widget shortcut.", flush=True)
    window = device.open_editor(launch, 1, before)
    return compose(device, planner, window)


def compose(device, planner, window):
    device._serial = 1
    first = device._observe(NEW_NOTE, approved=True)
    target = empty(first, window)
    print("Verified new blank editor", flush=True)
    proposed = parse(planner(new_note_request(first.obs_id, target)))
    if proposed.node_id != target.id or decide(NEW_NOTE, first, proposed) != Verdict.SAFE:
        raise PermissionError("Composition rejected")
    fresh = device._observe(NEW_NOTE, approved=True)
    current = empty(fresh, window)
    cmd = replace(proposed, obs_id=fresh.obs_id, node_id=current.id)
    if target.identity != current.identity or decide(NEW_NOTE, fresh, cmd) != Verdict.SAFE:
        raise PermissionError("Revalidation failed")
    device._perform(cmd)
    print("Gemini TYPE dispatched once", flush=True)
    after = device._observe(NEW_NOTE, approved=True)
    if after.window != window:
        raise PermissionError("Cannot verify changed window")
    field(after, cmd.text)
    print("Verified exact text:", cmd.text, flush=True)
    return cmd.text


def run():
    from launcher import pinned_phone
    serial = pinned_phone()
    device = Creator(serial=serial, authorized={serial})
    planner = gemini(read_json("config.json"))
    device.deadline = planner.deadline = now_ms() + 90000
    try:
        return create(device, planner)
    finally:
        print("Live calls", planner.calls)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    try:
        run()
    except PermissionError as error:
        print("Stopped:", error)
        raise SystemExit(1)
    except Exception as error:
        print("Stopped:", type(error).__name__)
        raise SystemExit(1)
