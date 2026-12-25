import json
import unittest
from unittest.mock import Mock, patch
from xml.sax.saxutils import quoteattr

from domain import Node, Screen
from screen_note import options, request, run, ui_dump


def item(i, label, role="android.widget.Button", focused=False):
    return Node(i, role, label, (10*i, 70*i, 10*i+50, 70*i+45), True, False, focused=focused)


class ScreenNavigationTests(unittest.TestCase):
    def test_model_picks_controls_from_observation(self):
        phone = Mock(serial="test")
        home, notes = "test.launcher", "test.notes"
        phone.home_package.return_value = home
        phone.current.side_effect = [(home, ""), (home, ""), (notes, ""), (notes, "")]
        icon = item(5, "notes", "android.widget.TextView")
        plus = item(9, "new note")
        body = item(4, "", "android.widget.EditText", True)
        text = "Morning sunlight warms the quiet hills."
        views = [(home, "launcher", "one", icon, []), (notes, "notes", "two", plus, []),
                 (notes, "editor", "three", body, [""])]
        phone.observe.side_effect = [(Screen(i, pkg, (node,), win), labels)
                                    for i, (pkg, _, win, node, labels) in enumerate(
                                        [view for view in views for _ in range(2)], 1)]
        phone.observe.side_effect = list(phone.observe.side_effect) + [
            (Screen(7, notes, (body,), "three"), [text])]
        def plan(body):
            data = json.loads(body)
            node = data["nodes"][0]
            action = {"act": "TYPE" if node["focused"] else "TAP",
                      "node_id": node["id"], "obs_id": data["obs_id"]}
            if node["focused"]:
                action["text"] = text
            return action
        with patch("builtins.print"):
            self.assertEqual(run(phone, plan, notes), text)
        phone._run.assert_not_called()
        self.assertEqual([c.args[2].split()[1] for c in phone.gesture.call_args_list], ["tap", "tap", "text"])

    def test_list_content_excluded_from_model(self):
        pkg = "test.notes"
        def node(label, bounds, clickable):
            return ('<node class="android.widget.Button" enabled="true" password="false" '
                    f'package="{pkg}" text={quoteattr(label)} bounds="{bounds}" clickable="{clickable}"/>')
        xml = ('<hierarchy><node class="android.view.ViewGroup" enabled="true" password="false" '
               f'package="{pkg}" bounds="[0,0][400,800]" clickable="false">'
               + node("private note content", "[0,0][400,100]", "true")
               + node("New Note", "[200,300][300,380]", "true") + "</node></hierarchy>")
        screen, labels = ui_dump(xml, pkg, "main", 2, "notes")
        body = request(screen, options(screen, labels, "notes"), "notes")
        self.assertNotIn("private", body)
        self.assertIn("Create a new note", body)
        self.assertEqual(len(json.loads(body)["nodes"]), 1)

    def test_preexisting_text_blocks_editor(self):
        blank = item(1, "", "android.widget.EditText", True)
        with self.assertRaises(PermissionError):
            options(Screen(2, "x.notes", (blank,), "edit"), ["Existing note"], "editor")
