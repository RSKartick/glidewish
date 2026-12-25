import io
import json
import unittest
from contextlib import redirect_stdout, redirect_stderr
from unittest.mock import patch

from device import window_id
from domain import Verdict
from gate import decide, parse
from privacy import request_body
from scope import read_json, resolve
from screen import parse_fixture
from test_m2 import GOAL, PACKAGE, TAP, WINDOW, element, xml

PANEL = """  Window #1 Window{def u0 PrivateTitle}:
    mOwnerUid=10100 package=com.android.systemui appop=NONE
    mAttrs={(0,0) ty=NAVIGATION_BAR_PANEL}
    mHasSurface=true
    isOnScreen=true
"""


class Changes(unittest.TestCase):
    def test_model(self):
        self.assertEqual(read_json("config.json")["model"], "gemini-3.5-flash-lite")

    def test_panel_systemui_only(self):
        self.assertEqual(window_id(WINDOW+PANEL, PACKAGE), window_id(WINDOW, PACKAGE))
        for owner in ("", "com.android.systemui.extra", "foreign", "com.android.systemui package=other"):
            with self.subTest(owner=owner), self.assertRaises(PermissionError):
                window_id(WINDOW+PANEL.replace("com.android.systemui", owner), PACKAGE)

    def test_unusable_bounds_preserve_children(self):
        for bounds in ("[-5,0][100,100]", "[0,-5][100,100]", "[0,0][0,0]",
                       "[3,3][1,1]", "[0,0][0,100]"):
            with self.subTest(bounds=bounds):
                screen = parse_fixture(xml(element(children=element("OK"), bounds=bounds)), PACKAGE, 1)
                self.assertEqual(screen.nodes[2].parent_id, 2)
                self.assertFalse(screen.nodes[1].clickable)
                self.assertEqual(decide(resolve(GOAL), screen, parse(TAP)), Verdict.BLOCK)
                self.assertEqual(decide(resolve(GOAL), screen, parse(dict(TAP, node_id=3))), Verdict.CONFIRM)

    def test_negative_sibling_does_not_cover(self):
        screen = parse_fixture(xml(element("OK")+element(bounds="[-5,-1][100,100]")), PACKAGE, 1)
        self.assertEqual(decide(resolve(GOAL), screen, parse(TAP)), Verdict.CONFIRM)

    def labels(self, *values):
        screen = parse_fixture(xml("".join(element(v) for v in values)), PACKAGE, 1)
        return [n["label"] for n in json.loads(request_body(resolve(GOAL), screen))["nodes"]][1:]

    def test_screen_wide_secret(self):
        for trigger in ("OTP", "PIN", "Verify", "one-time password", "codes", "password", "CVV"):
            with self.subTest(trigger=trigger):
                labels = self.labels("Use 1234", "87654321", "123", "123456789", "id1234", trigger)
                self.assertEqual(labels[:5], ["Use [redacted]", "[redacted]", "123", "123456789", "id1234"])
        self.assertEqual(self.labels("1234"), ["1234"])

    def test_trigger_outside_visible_slice(self):
        self.assertEqual(self.labels("654321", *(["noise"]*50), "verification")[0], "[redacted]")

    def test_prices_and_dates_preserved(self):
        values = ["₹1200", "$1234.56", "2026-12-25", "25/12/2026", "1,234.00", "1234.50"]
        self.assertEqual(self.labels("OTP", *values)[1:], values)

    def run_probe(self, window, dump):
        import probe
        output = io.StringIO()
        calls = []

        def adb(argv):
            calls.append(argv[-1])
            if argv[-1] == "devices":
                return "List of devices attached\nemulator-5554\tdevice\n"
            if argv[-1] == "dumpsys window":
                return window
            self.assertEqual(argv[-1], "uiautomator dump /dev/tty")
            return dump

        with patch("device.AdbDevice._run", side_effect=adb), redirect_stdout(output), redirect_stderr(output):
            code = probe.main(["--serial", "emulator-5554", "--package", PACKAGE])
        self.assertNotIn("PrivateTitle", output.getvalue())
        self.assertNotIn("PrivateText", output.getvalue())
        return code, output.getvalue(), calls.count("uiautomator dump /dev/tty")

    def test_probe_one_read_only_dump(self):
        code, out, count = self.run_probe(WINDOW+PANEL, xml(element("PrivateText")))
        self.assertEqual((code, count), (0, 1))
        for value in ("PASS", "BASE_APPLICATION", PACKAGE, "NAVIGATION_BAR_PANEL", "com.android.systemui"):
            self.assertIn(value, out)

    def test_probe_failure_no_retry_or_text(self):
        code, out, count = self.run_probe(WINDOW, "ERROR: could not get idle state. PrivateText")
        self.assertEqual((code, count), (1, 1))
        self.assertIn("FAIL", out)
        self.assertIn("dump", out.lower())

    def test_probe_blocked_window_no_dump(self):
        code, out, count = self.run_probe(WINDOW+PANEL.replace("com.android.systemui", "other.app"), "")
        self.assertEqual((code, count), (1, 0))
        self.assertIn("FAIL", out)
        self.assertIn("other.app", out)

    def test_probe_denied_package_before_adb(self):
        import probe
        with patch("device.AdbDevice._run") as run, redirect_stdout(io.StringIO()) as out:
            code = probe.main(["--serial", "emulator-5554", "--package", "unknown.app"])
        run.assert_not_called()
        self.assertEqual(code, 1)
        self.assertIn("not explicitly allowed", out.getvalue())

    def test_probe_focus_change_and_private_errors(self):
        import probe
        for final in (WINDOW.replace("abc", "def"), RuntimeError("PrivateText")):
            outputs = ["List of devices attached\nemulator-5554\tdevice\n", WINDOW,
                       xml(element("PrivateText")), final]
            out = io.StringIO()
            with patch("device.AdbDevice._run", side_effect=outputs) as run, redirect_stdout(out), redirect_stderr(out):
                code = probe.main(["--serial", "emulator-5554", "--package", PACKAGE])
            self.assertEqual(code, 1)
            self.assertNotIn("PrivateText", out.getvalue())
            self.assertIn("FAIL", out.getvalue())
            self.assertEqual(run.call_count, 4)

    def test_probe_invalid_xml_does_not_print_diagnostics_from_device(self):
        code, out, count = self.run_probe(WINDOW, "<broken>PrivateText")
        self.assertEqual((code, count), (1, 1))
        self.assertIn("hierarchy", out)

