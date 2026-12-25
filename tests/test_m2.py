import shlex
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import device
from agent import Session
from gate import decide, parse
from domain import Verdict
from scope import resolve, read_json
from screen import parse_fixture

GOAL = read_json("tasks.json")[0]["goal"]
PACKAGE = "fixture.amazon"
TAP = {"act": "TAP", "node_id": 2, "obs_id": 1}
WINDOW = """mCurrentFocus=Window{abc u0 fixture.amazon/.Main}
mFocusedApp=ActivityRecord{aa u0 fixture.amazon/.Main t1}
  Window #0 Window{abc u0 fixture.amazon/.Main}:
    mAttrs={(0,0) ty=BASE_APPLICATION}
    mHasSurface=true
    isOnScreen=true
    isVisible=true
"""


def element(label="", children="", role="android.view.View", clickable="true",
            resource="item", bounds="[0,0][100,100]", password="false", focused="false"):
    return (f'<node package="{PACKAGE}" class="{role}" text="{label}" resource-id="{resource}" '
            f'clickable="{clickable}" enabled="true" focused="{focused}" password="{password}" '
            f'bounds="{bounds}">{children}</node>')


def xml(children):
    return '<hierarchy rotation="0">' + element(children=children, resource="root",
                                                bounds="[0,0][400,800]") + '</hierarchy>'


class TreeTests(unittest.TestCase):
    def screen(self, children):
        return parse_fixture(xml(children), PACKAGE, 1)

    def verdict(self, children):
        return decide(resolve(GOAL), self.screen(children), parse(TAP))

    def test_tree_label_and_custom_clickable_role(self):
        child = element("Find", clickable="false", resource="caption")
        parent = element(children=child, role="custom.Card")
        screen = self.screen(parent)
        self.assertEqual([n.parent_id for n in screen.nodes], [None, 1, 2])
        self.assertEqual(screen.nodes[1].label, "Find")
        self.assertEqual(self.verdict(parent), Verdict.CONFIRM)

    def test_clickable_child_and_sibling_cover(self):
        self.assertEqual(self.verdict(element(children=element("child"))), Verdict.BLOCK)
        self.assertEqual(self.verdict(element() + element("banner", clickable="false")), Verdict.BLOCK)
        self.assertEqual(self.verdict(element() + element(bounds="[50,50][80,80]")), Verdict.BLOCK)
        self.assertEqual(self.verdict(element() + element(bounds="[0,0][50,50]")), Verdict.CONFIRM)

    def test_repeated_resource_distinct_identity(self):
        self.assertEqual(self.verdict(element("a") + element("b", bounds="[110,0][210,100]")),
                         Verdict.CONFIRM)

    def test_password_subtree_and_child_danger(self):
        secret = element("hidden", password="true", clickable="false")
        self.assertNotIn("hidden", self.screen(element(children=secret)).nodes[1].label)
        self.assertEqual(self.verdict(element("Go", element("Delete", clickable="false"))), Verdict.BLOCK)

    def test_invalid_ownership_and_xml(self):
        valid = xml(element())
        for bad in (valid.replace(PACKAGE, "foreign", 1), valid.replace("password", "unknown"),
                    valid.replace("android.view.View", "android.app.Dialog"),
                    valid.replace("[0,0]", "[bad,0]"), "<!DOCTYPE test>" + valid, valid[:-3]):
            with self.assertRaises(PermissionError):
                parse_fixture(bad, PACKAGE, 1)

    def test_sign_in_and_permission_prompt(self):
        for label in ("Sign in to continue", "Allow access to your contacts?"):
            with self.assertRaises(PermissionError):
                self.screen(element(label))

    def test_password_parent_drops_child_text(self):
        screen = self.screen(element(children=element("private"), password="true"))
        self.assertTrue(screen.nodes[2].is_password)
        self.assertFalse(any("private" in n.label for n in screen.nodes))


class AdbTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.calls = []
        self.devices = "List of devices attached\nemulator-5554\tdevice\n"
        self.windows = [WINDOW]
        self.dumps = [xml(element("Find")) + "UI hierchary dumped to: /dev/tty\n"]
        mock = patch("device.subprocess.run", side_effect=self.run_adb, create=True)
        mock.start()
        self.addCleanup(mock.stop)

    def run_adb(self, args, **opts):
        self.assertIs(opts["shell"], False)
        self.assertGreater(opts["timeout"], 0)
        self.calls.append(args)
        if args[1:] == ["devices"]:
            result = self.devices
        elif args[-1] == "dumpsys window":
            result = self.windows.pop(0) if len(self.windows) > 1 else self.windows[0]
        elif args[-1] == "uiautomator dump /dev/tty":
            result = self.dumps.pop(0) if len(self.dumps) > 1 else self.dumps[0]
        else:
            result = ""
        return subprocess.CompletedProcess(args, 0, result, "")

    def connect(self, serial=None):
        return device.AdbDevice(serial=serial, authorized={"emulator-5554"})

    def step(self, raw=TAP, yes=True):
        session = Session(GOAL, self.connect(), lambda _: yes, Path(self.tmp.name) / "audit")
        return session.step(lambda _: raw)

    def actions(self):
        return [a[-1] for a in self.calls if a[-1].startswith(("input ", "am "))]

    def test_selection_and_explicit_serial(self):
        self.devices += "extra\toffline\n"
        with self.assertRaises(PermissionError):
            self.connect()
        self.assertEqual(self.connect("emulator-5554").serial, "emulator-5554")
        for serial in ("extra", "missing", "-d", "x;echo"):
            with self.assertRaises(PermissionError):
                self.connect(serial)

    def test_unauthorized_or_offline(self):
        for row in ("", "other\tdevice", "emulator-5554\tunauthorized", "emulator-5554\toffline"):
            self.devices = "List of devices attached\n" + row
            with self.assertRaises(PermissionError):
                self.connect()

    def test_pinned_serial_and_tap(self):
        self.assertEqual(self.step(), "executed")
        self.assertEqual(self.actions(), ["input tap 50 50"])
        for call in self.calls[1:]:
            self.assertEqual(call[1:3], ["-s", "emulator-5554"])

    def test_denied_confirmation_or_invalid_proposal(self):
        for raw in (TAP, dict(TAP, node_id=99), dict(TAP, act="shell")):
            self.assertEqual(self.step(raw, False), "blocked")
        self.assertFalse(self.actions())

    def test_uncertain_window_no_dump(self):
        for window in ("", WINDOW.replace(PACKAGE, "bank"), WINDOW + WINDOW,
                       WINDOW.replace("BASE_APPLICATION", "APPLICATION_ATTACHED_DIALOG"),
                       WINDOW + "  Window #1 Window{def u0 overlay}:\n    isOnScreen=true\n",
                       WINDOW + " FLAG_SECURE"):
            self.windows = [window]
            self.assertEqual(self.step(), "blocked")
        self.assertFalse(any("uiautomator" in a[-1] for a in self.calls))

    def test_changed_focus_after_dump(self):
        self.windows = [WINDOW, WINDOW.replace("abc", "def")]
        self.assertEqual(self.step(), "blocked")
        self.assertFalse(self.actions())

    def test_three_attempts(self):
        self.dumps = ["ERROR: could not get idle state."]
        self.assertEqual(self.step(), "failed")
        self.assertEqual(sum("uiautomator" in a[-1] for a in self.calls), 3)
        self.assertFalse(self.actions())

    def test_quoted_android_arguments(self):
        for char in (";", "&", "|", "$", chr(96), "'", '"'):
            value = "a" + char + "b"
            self.assertEqual(shlex.split(device.input_text(value)), ["input", "text", value])
            self.assertEqual(self.step(dict(act="SEARCH", obs_id=1, text=value)), "blocked")
        for value in ("x\ny", "x\ry", "x\0y", "%s"):
            with self.assertRaises(ValueError):
                device.input_text(value)
        self.assertFalse(self.actions())

    def test_scroll_both_directions(self):
        for direction in (0, 1):
            self.assertEqual(self.step(dict(act="SCROLL", obs_id=1, dir=direction)), "executed")
        up, down = [a.split() for a in self.actions()]
        self.assertEqual(up[:2], ["input", "swipe"])
        self.assertGreater(int(up[5]), int(up[3]))
        self.assertEqual(up[3], down[5])

    def test_fixed_search_and_encoded_query(self):
        raw = dict(act="SEARCH", obs_id=1, text="USB cable")
        self.assertEqual(self.step(raw), "executed")
        self.assertEqual(shlex.split(self.actions()[0]), [
            "am", "start", "-a", "android.intent.action.VIEW",
            "-d", "https://www.amazon.com/s?k=USB%20cable", "-p", PACKAGE])
        from dataclasses import replace
        value = "a&b;|'\"$" + chr(96)
        scope = replace(resolve(GOAL), argument=value)
        url = shlex.split(device.operation(scope, None, parse(dict(raw, text=value))))[5]
        self.assertEqual(url, "https://www.amazon.com/s?k=a%26b%3B%7C%27%22%24%60")

    def test_focused_draft_only(self):
        goal = read_json("tasks.json")[4]["goal"]
        self.windows = [WINDOW.replace(PACKAGE, "fixture.chat")]
        for focused, status in (("false", "blocked"), ("true", "executed")):
            edit = element("Draft", resource="draft", role="android.widget.EditText", focused=focused)
            self.dumps = [xml(edit).replace(PACKAGE, "fixture.chat")]
            session = Session(goal, self.connect(), lambda _: True, Path(self.tmp.name) / "audit")
            self.assertEqual(session.step(lambda _: dict(TAP, act="TYPE", text="running late")), status)
        self.assertEqual(self.actions(), ["input text running%slate"])

    def test_replay_and_unconfirmed_command(self):
        adb = self.connect()
        adb._observe(resolve(GOAL))
        with self.assertRaises(PermissionError):
            adb._perform(parse(TAP))
        with self.assertRaises(PermissionError):
            adb._perform(parse(TAP), confirmed=True)
        self.assertFalse(self.actions())

    def test_window_changes_before_dispatch(self):
        self.windows = [WINDOW] * 6 + [WINDOW.replace("abc", "def")]
        self.assertEqual(self.step(), "blocked")
        self.assertFalse(self.actions())

    def test_retry_recovers_and_package_mismatch_stops(self):
        self.dumps.insert(0, "ERROR: could not get idle state.")
        self.assertEqual(self.step(), "executed")
        self.dumps = [xml(element()).replace(PACKAGE, "foreign")]
        self.assertEqual(self.step(), "blocked")
        self.assertEqual(len(self.actions()), 1)

    def test_blocked_and_unapproved_do_not_read_windows(self):
        from dataclasses import replace
        from domain import Policy
        adb = self.connect()
        for policy in (Policy.BLOCKED, Policy.ASK):
            with self.assertRaises(PermissionError):
                adb._observe(replace(resolve(GOAL), policy=policy))
        self.assertEqual(self.calls, [["adb", "devices"]])

