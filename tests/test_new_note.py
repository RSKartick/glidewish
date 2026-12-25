import unittest
from unittest.mock import Mock, patch
from dataclasses import replace
from domain import Screen, Node
from scope import NEW_NOTE
from new_note import Creator, create


class Creation(unittest.TestCase):
    def test_planner_is_not_forced_to_launch(self):
        from privacy import new_note_request
        from model import declaration_for
        import json
        body = new_note_request(1)
        self.assertNotIn("app", json.loads(body))
        params = declaration_for(body)["parameters"]
        self.assertNotIn("app", params["required"])
        self.assertIn("ASK", params["properties"]["act"]["enum"])
        self.assertIn("OPEN_APP", params["properties"]["act"]["enum"])
        self.setup_case()
        with self.assertRaises(PermissionError):
            create(self.dev, lambda _: dict(act="ASK", obs_id=1))
        self.dev.open_editor.assert_not_called()

    def test_widget_launch_is_fixed_and_reuse_blocked(self):
        from gate import parse
        self.setup_case()
        dev = Mock()
        dev.foreground.return_value = "abc"
        dev._run.return_value = "Status: ok"
        dev._window.return_value = "abc u0 com.vivo.notes/com.vivo.notes.EditWidget"
        with patch("new_note.time.sleep"), self.assertRaises(PermissionError):
            Creator.open_editor(dev, parse(self.begin), 1, "abc")
        self.assertEqual(dev._run.call_args.args[0][-1],
                         "am start -W -a android.intent.action.MAIN -f 0x18000000 -n com.vivo.notes/.EditWidget")
        dev._perform.assert_not_called()

    def test_only_open_app_before_creation(self):
        self.setup_case()
        with self.assertRaises(PermissionError):
            create(self.dev, lambda _: dict(self.begin, obs_id=2))
        self.dev.open_editor.assert_not_called()
    def setup_case(self):
        self.dev = Mock()
        self.dev.open_editor.return_value = "new"
        self.node = Node(9, NEW_NOTE.role, "", (0,0,200,60), True, False, NEW_NOTE.target, None, True)
        self.page = Screen(2, NEW_NOTE.package, (self.node,), "new")
        self.text = "The flowers face the rising sun."
        self.begin = dict(act="OPEN_APP", app="Notes", obs_id=1)
        self.write = dict(act="TYPE", node_id=9, text=self.text, obs_id=2)

    def test_two_model_commands(self):
        self.setup_case()
        plan = Mock(side_effect=[self.begin,self.write])
        self.dev._observe.side_effect = [self.page,replace(self.page,obs_id=3),
            replace(self.page,obs_id=4,nodes=(replace(self.node,label=self.text),))]
        with patch("builtins.print"):
            self.assertEqual(create(self.dev,plan), self.text)
        self.assertEqual(plan.call_count, 2)
        self.assertNotIn(self.text, str(plan.call_args_list))
        self.dev._perform.assert_called_once()

    def test_reject_wrong_package(self):
        self.setup_case()
        with self.assertRaises(ValueError):
            create(self.dev, lambda _: dict(self.begin,app="other"))
        self.dev.open_editor.assert_not_called()

    def test_no_overwrite_or_command_text(self):
        self.setup_case()
        for label, window, value in (("existing","new",self.text),("","old",self.text),
                                     ("","new","test; reboot"),("","new","https://example.org")):
            self.dev._observe.side_effect = [self.page,replace(self.page,window=window,
                nodes=(replace(self.node,label=label),))]
            with patch("builtins.print"), self.assertRaises(PermissionError):
                create(self.dev, Mock(side_effect=[self.begin,dict(self.write,text=value)]))
            self.dev._perform.assert_not_called()
