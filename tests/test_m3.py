import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from agent import Session
from device import FakeDevice
from test_m1 import TASKS, frame, node
from scope import read_json

GOAL = TASKS[0]["goal"]
SEARCH = {"act": "SEARCH", "text": "USB cable"}


def proposal(body):
    return dict(SEARCH, obs_id=json.loads(body)["obs_id"])


class LoopTests(unittest.TestCase):
    def session(self, *frames):
        self.device = FakeDevice(*(frames or [frame()]))
        return Session(GOAL, self.device)

    def test_success_requires_observed_result(self):
        s = self.session(frame(), frame(), frame(node("results for USB cable", "results")))
        self.assertEqual(s.run(proposal), "success")
        self.assertEqual(len(self.device.actions), 1)

    def test_done_is_not_success(self):
        s = self.session()
        self.assertEqual(s.run(lambda _: {"act": "DONE", "obs_id": 1}), "unverified")
        self.assertFalse(self.device.actions)

    def test_no_progress_and_expansion(self):
        sizes = []
        def repeated(body):
            sizes.append(len(json.loads(body)["nodes"]))
            return proposal(body)
        s = self.session(frame(node("item") * 155))
        self.assertEqual(s.run(repeated), "no_progress")
        self.assertEqual(sizes, [40, 80, 150])

    def test_stale_replans_are_bounded(self):
        s = self.session(*[frame(node(str(i))) for i in range(8)])
        self.assertEqual(s.run(proposal, steps=2), "step_limit")
        self.assertFalse(self.device.actions)

    def test_expired_proposal_cannot_execute(self):
        now = [1]
        def slow(body):
            now[0] += 100
            return proposal(body)
        s = self.session()
        with patch("agent.now_ms", side_effect=lambda: now[0]):
            self.assertEqual(s.run(slow, duration_ms=50), "timeout")
        self.assertFalse(self.device.actions)

    def test_interrupt_and_malformed(self):
        def stop(_):
            raise KeyboardInterrupt
        self.assertEqual(self.session().run(stop), "cancelled")
        self.assertEqual(self.session().run(lambda _: [SEARCH, SEARCH]), "blocked")
        self.assertFalse(self.device.actions)


class ModelTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "quota.json"
        self.cfg = dict(model="gemini-4-live", free_tier_verified=True,
                        rpm=10, tpm=100000, rpd=10)
        self.requests = []

    def planner(self, responses):
        from model import Planner
        def send(body, timeout):
            self.requests.append(body)
            result = responses.pop(0)
            if isinstance(result, Exception):
                raise result
            return result
        return Planner(self.cfg, send, self.path, sleep=lambda _: None)

    def test_retry_secrets_and_counts(self):
        from model import ResponseError
        planner = self.planner([ResponseError(503), ResponseError(429), dict(SEARCH, obs_id=1)])
        s = Session(GOAL, FakeDevice(frame(node("OTP 8675309"))))
        self.assertEqual(s.step(planner, history=["fake@example.org"], error="PIN 3210"), "executed")
        self.assertEqual(planner.calls, 3)
        self.assertEqual(len(set(self.requests)), 1)
        for secret in ("8675309", "fake@example.org", "3210", "USB cable"):
            self.assertNotIn(secret, self.path.read_text())
            if secret != "USB cable":
                self.assertNotIn(secret, self.requests[0])

    def test_raw_request_rejected_before_transport(self):
        planner = self.planner([])
        with self.assertRaises(ValueError):
            planner("unfiltered screen text")
        self.assertEqual(planner.calls, 0)
        self.assertFalse(self.requests)

    def test_pause_and_resume_across_instances(self):
        self.cfg["rpd"] = 1
        s = Session(GOAL, FakeDevice(frame()))
        self.assertEqual(s.step(self.planner([dict(SEARCH, obs_id=1)])), "executed")
        self.assertEqual(s.step(self.planner([])), "paused")
        self.assertEqual(len(self.requests), 1)
        with patch("model.wall_ms", return_value=9999999999999):
            self.assertEqual(s.step(self.planner([dict(SEARCH, obs_id=4)])), "executed")

    def test_fail_closed_unverified(self):
        for key in ("free_tier_verified", "tpm", "rpm", "rpd"):
            with self.subTest(key=key), patch.dict(self.cfg, {key: 0}), self.assertRaises(ValueError):
                self.planner([])
        self.assertFalse(self.requests)


    def test_exhausted_quota_and_service_failures(self):
        from model import ResponseError
        for status, expected in ((429, "paused"), (503, "failed")):
            p = self.planner([ResponseError(status)] * 3)
            s = Session(GOAL, FakeDevice(frame()))
            self.assertEqual(s.run(p), expected)
            self.assertEqual(p.calls, 3)
            self.assertFalse(s.device.actions)

    def test_live_sdk_offline(self):
        try:
            from google.genai import live
        except ImportError:
            self.skipTest("Install requirements.txt to exercise SDK serialization")
        from contextlib import asynccontextmanager
        from model import gemini
        calls = [{"name": "propose", "args": dict(SEARCH, obs_id=1)}]
        outbound = []
        class Socket:
            sent_media = False

            async def send(self, data):
                outbound.append(json.loads(data))
            async def recv(self, **kw):
                if len(outbound) == 1:
                    return b'{"setupComplete": {}}'
                if not self.sent_media:
                    self.sent_media = True
                    media = {"inlineData": {"mimeType": "audio/pcm", "data": "AAAA"}}
                    return json.dumps({"serverContent": {"modelTurn": {"parts": [media]}}}).encode()
                if not calls:
                    return b'{"serverContent":{"turnComplete":true}}'
                return json.dumps({"toolCall": {"functionCalls": calls}}).encode()
        @asynccontextmanager
        async def connect(uri, **kw):
            self.assertTrue(uri.startswith("wss://generativelanguage.googleapis.com/ws/"))
            yield Socket()
        with patch.dict("os.environ", {"GEMINI_API_KEY": "synthetic-test-only"}, clear=True), \
                patch.object(live, "ws_connect", connect), \
                patch("socket.getaddrinfo", side_effect=AssertionError("network forbidden")):
            planner = gemini(self.cfg)
            planner.path = self.path
            for count, expected in ((1, "executed"), (2, "blocked"), (0, "blocked")):
                calls[:] = [{"name": "propose", "args": dict(SEARCH, obs_id=1)}] * count
                outbound.clear()
                s = Session(GOAL, FakeDevice(frame(node("OTP 8675309"))))
                self.assertEqual(s.step(planner), expected)
                self.assertEqual(len(s.device.actions), int(expected == "executed"))
                self.assertEqual(len(outbound), 2)
                self.assertNotIn("8675309", str(outbound))
                self.assertNotIn("synthetic-test-only", str(outbound))
                self.assertEqual(outbound[0]["setup"]["model"], "models/gemini-4-live")
                self.assertEqual(outbound[0]["setup"]["generationConfig"]["responseModalities"], ["AUDIO"])
                self.assertEqual(outbound[0]["setup"]["tools"][0]["functionDeclarations"][0]["name"], "propose")
                self.assertIn("[redacted]", str(outbound[1]))

    def test_live_config_and_tpm(self):
        config = read_json("config.json")
        self.assertEqual(config["model"], "gemini-4-live")
        self.assertEqual((config["rpm"], config["tpm"], config["rpd"]), (None, 65000, None))
        self.cfg.update(tpm=5, rpm=None, rpd=None)
        self.assertEqual(Session(GOAL, FakeDevice(frame())).run(self.planner([])), "paused")

        self.assertFalse(self.requests)


class CliTests(unittest.TestCase):
    def test_default_offline_and_physical_serial_rejected(self):
        from main import main
        with patch("main.gemini") as network, patch("device.AdbDevice._run") as adb, patch("builtins.print"):
            self.assertEqual(main(["--goal", GOAL]), 0)
            self.assertEqual(main(["--goal", GOAL, "--live", "--emulator", "usb-phone",
                                   "--package", "in.amazon.mShop.android.shopping"]), 1)
            network.assert_not_called()
            adb.assert_not_called()

    def test_india_search_stays_in_package(self):
        from device import operation
        from scope import resolve
        from gate import parse
        package = "in.amazon.mShop.android.shopping"
        cfg = read_json("config.json")
        cfg["allowed"].append(package)
        with patch("scope.read_json", side_effect=lambda name: cfg if name == "config.json" else TASKS):
            scope = resolve(GOAL, native=package)
            cmd = operation(scope, None, parse(dict(SEARCH, obs_id=1)))
            self.assertIn("https://www.amazon.in/s?k=USB%20cable", cmd)
            self.assertTrue(cmd.endswith("-p " + package))

