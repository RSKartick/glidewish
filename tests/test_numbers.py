import json
import unittest
from unittest.mock import patch

from device import FakeDevice, Frame
from notes_numbers import count
from scope import NUMBER_TESTS, NOTE_TEST
from test_m2 import element, xml


def editor(label):
    body = element(label, role=NOTE_TEST.role, resource=NOTE_TEST.target, focused="true")
    return Frame(NOTE_TEST.package, xml(body).replace("fixture.amazon", NOTE_TEST.package))


class Numbers(unittest.TestCase):
    def test_ten_separate_goals_no_note_contents(self):
        frames = [editor(NOTE_TEST.expected)]
        for step in NUMBER_TESTS[:10]:
            frames.extend([editor(step.label), editor(step.expected)])
        device = FakeDevice(*frames)
        goals = set()

        def propose(body):
            data = json.loads(body)
            self.assertNotIn(NOTE_TEST.expected, body)
            self.assertNotIn("argument", data)
            goals.add(data["goal"])
            propose.calls += 1
            return dict(act="TYPE", obs_id=data["obs_id"], node_id=2, text=str(propose.calls))

        propose.calls = 0
        with patch("builtins.print"):
            count(device, propose)
        self.assertEqual(len(goals), 10)
        self.assertEqual([cmd.text for cmd in device.actions], list(map(str, range(1, 11))))

    def test_wrong_answer_or_changed_note_stops(self):
        for answer, second in [("9", NOTE_TEST.expected), ("1", "other")]:
            device = FakeDevice(editor(NOTE_TEST.expected), editor(second))
            with self.assertRaises(PermissionError):
                count(device, lambda _: dict(act="TYPE", obs_id=1, node_id=2, text=answer))
            self.assertFalse(device.actions)

    def test_never_repeat_confirmed_number(self):
        device = FakeDevice(editor(NUMBER_TESTS[9].expected))
        with patch("builtins.print"):
            count(device, lambda _: self.fail("Unexpected proposal"))
        self.assertFalse(device.actions)
