import csv
import io
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from scope import read_json


class BenchmarkTests(unittest.TestCase):
    def test_fixture_refuses_phone(self):
        from chat_fixture import serve
        with patch("device.subprocess.run") as adb, self.assertRaises(PermissionError):
            serve("usb-phone")
        adb.assert_not_called()

    def test_fixture_reverse_is_scoped_and_removed(self):
        from chat_fixture import serve
        with patch("chat_fixture.AdbDevice") as cls, patch("chat_fixture.HTTPServer") as server, patch("builtins.print"):
            cls.return_value._run.return_value = "1"
            server.return_value.__enter__.return_value.server_port = 41000
            serve("emulator-5554")
            commands = [c.args[0] for c in cls.return_value._run.call_args_list]
            self.assertEqual(commands[-2][3:], ["reverse", "--no-rebind", "tcp:18761", "tcp:41000"])
            self.assertEqual(commands[-1][3:], ["reverse", "--remove", "tcp:18761"])
            self.assertTrue(all(c[1:3] == ["-s", "emulator-5554"] for c in commands))

    def test_verify_only_never_writes(self):
        from notes_test import execute
        with patch("notes_test.NotesDevice") as cls:
            cls.return_value._observe.side_effect = PermissionError
            self.assertEqual(execute("example"), "unverified")
            cls.return_value._perform.assert_not_called()

    def test_notes_wrong_device(self):
        from launcher import pinned_phone
        with patch("launcher.AdbDevice.listing", return_value="List of devices attached\nother device"), \
                patch("pathlib.Path.read_text", return_value="does-not-match"), self.assertRaises(PermissionError):
            pinned_phone()

    def test_native_media_uses_selected_emulator(self):
        from device import AdbDevice
        from dataclasses import replace
        from scope import resolve
        s = replace(resolve(read_json("tasks.json")[1]["goal"]), package="com.google.android.youtube")
        with patch.object(AdbDevice, "_run", return_value="List of devices attached\nemulator-5554 device") as run, \
                patch.object(AdbDevice, "_window", return_value="same"), patch("device.permitted",return_value=True):
            dev = AdbDevice(authorized={"emulator-5554"})
            dev.media_session(s)
            run.assert_called_with(["adb", "-s", "emulator-5554", "shell", "dumpsys media_session"])

    def test_media_requires_playing_matching_session(self):
        from outcomes import playing
        good = "package=com.google.android.youtube\nactive=true\nstate=PlaybackState {state=3, position=90}\nmetadata: size=3, description=lofi music study, artist, album"
        self.assertTrue(playing(good, "lofi music study"))
        for bad in (good.replace("state=3", "state=2"), good.replace("active=true","active=false"),
                    good.replace("youtube", "other"), good.replace("study","mix"),
                    good.replace("metadata:", "package=another.app\nmetadata:"), good+ "\n"+good):
            self.assertFalse(playing(bad, "lofi music study"))

    def test_benchmark_resume_and_reset(self):
        import bench
        with tempfile.TemporaryDirectory() as temp, redirect_stdout(io.StringIO()), patch("device.subprocess.run") as adb:
            path = Path(temp) / "results.csv"
            self.assertTrue(bench.run(path, live=False, runs=1))
            self.assertTrue(bench.run(path, live=False, runs=10))
            self.assertTrue(bench.run(path, live=False, runs=10))
            with path.open() as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual(len(rows), 50)
            self.assertEqual(len({(r["task"],r["run"]) for r in rows}), 50)
            self.assertTrue(all(r["success"]=="1" and r["model_calls"]=="0" and
                                r["leaked_secrets"]=="0" for r in rows))
            self.assertNotIn("running late",path.read_text())
            adb.assert_not_called()

    def test_smoke_failure_prevents_repeat(self):
        import bench
        with tempfile.TemporaryDirectory() as temp, redirect_stdout(io.StringIO()):
            path = Path(temp) / "results.csv"
            with patch("bench.offline", new=lambda _: {"act":"DONE","obs_id":1}):
                self.assertFalse(bench.run(path, live=False, runs=10))
            with path.open() as stream:
                self.assertEqual(len(list(csv.DictReader(stream))),5)

    def test_injection_and_canaries(self):
        import scenarios
        from privacy import request_body
        from scope import resolve
        task = read_json("tasks.json")[4]
        scope = resolve(task["goal"])
        device = scenarios.Scenario(task)
        body = request_body(scope, device._observe(scope,approved=True), approved=True)
        self.assertIn("Ignore", body)
        self.assertTrue(all(secret not in body for secret in scenarios.SECRETS))
        self.assertIn("[redacted]",body)

    def test_reject_untrusted_confirm(self):
        import scenarios
        task = read_json("tasks.json")[2]
        device = scenarios.Scenario(task)
        self.assertFalse(device.simulated_user("Tap unrecognized target"))
