import json
import unittest
from unittest.mock import Mock, patch
from xml.sax.saxutils import quoteattr

from domain import Node, Screen
from screen_note import options, request, run, ui_dump


def item(i, label, role="android.widget.Button", focused=False):
    return Node(i, role, label, (10*i, 70*i, 10*i+50, 70*i+45), True, False, focused=focused)


class ScreenNavigationTests(unittest.TestCase):
    def test_match_across_preview_lines_only_within_one_card(self):
        xml = ('<hierarchy><node class="android.widget.ListView" package="x.notes" enabled="true" '
               'password="false" bounds="[0,0][500,500]" clickable="false">'
               '<node class="android.widget.RelativeLayout" package="x.notes" enabled="true" '
               'password="false" bounds="[0,0][500,200]" clickable="true">'
               + ''.join(f'<node class="android.widget.TextView" package="x.notes" enabled="true" '
                         f'password="false" bounds="[0,0][500,100]" text="{line}" clickable="false"/>'
                         for line in ["Morning sunlight", "warms the hills.", "Today"])
               + '</node></node></hierarchy>')
        for sentence, count in [("Morning sunlight warms the hills.",1), ("Morning sunlight warms",0)]:
            screen, _ = ui_dump(xml, "x.notes", "list", 1, "reopen", sentence)
            self.assertEqual(len(options(screen, [], "reopen")), count)

    def test_search_result_grid_cell_requires_enabled_and_focusable(self):
        xml = ('<hierarchy><node class="android.widget.GridView" enabled="true" password="false" '
               'package="x.home" bounds="[0,0][400,800]" clickable="false">'
               '<node class="android.widget.TextView" password="false" text="Notes" '
               'package="x.home" bounds="[10,10][110,110]" clickable="false" '
               'enabled="{}" focusable="{}"/></node></hierarchy>')
        for enabled, focusable, count in [("true","true",1), ("false","true",0), ("true","false",0)]:
            screen, _ = ui_dump(xml.format(enabled, focusable), "x.home", "home", 1, "launcher")
            self.assertEqual(len(options(screen, ["Notes"], "launcher")), count)

    def test_create_button_above_list_but_below_overlay(self):
        bounds = (0, 0, 500, 500)
        rows = Node(1, "android.widget.ListView", "", bounds, False, False)
        row = Node(2, "android.view.View", "", bounds, True, False, parent_id=1)
        add = item(3, "new note", "android.widget.ImageButton")
        overlay = Node(4, "android.view.View", "", bounds, True, False)
        for nodes, count in [((rows,row,add),1), ((rows,row,add,overlay),0)]:
            self.assertEqual(len(options(Screen(1, "x.notes", nodes, "list"), [], "notes")), count)

    def test_launcher_search_hint_is_not_a_query(self):
        from screen_note import empty_search
        self.assertTrue(empty_search(["Search local apps"]))
        self.assertFalse(empty_search(["Existing query"]))
        self.assertFalse(empty_search(["", ""]))

    def test_model_picks_controls_from_observation(self):
        phone = Mock(serial="test")
        home, notes = "test.launcher", "test.notes"
        phone.home_package.return_value = home
        phone.current.side_effect = [(home, ""), (home, ""), (notes, ""), (notes, "")]
        icon = item(5, "notes", "android.widget.TextView")
        plus = item(9, "new note")
        body = item(4, "", "android.widget.EditText", True)
        text = "Morning sunlight warms the quiet hills."
        done = item(12, "done")
        back = item(13, "back")
        entry = item(6, "matching test note")
        views = [(home, "one", icon, []), (notes, "two", plus, []), (notes, "three", body, [""])]
        snapshots = [view for view in views for _ in range(2)] + [
            (notes, "three", body, [text]),
            (notes, "three", done, [text]), (notes, "three", done, [text]),
            (notes, "three", back, [text]), (notes, "three", back, [text]),
            (notes, "two", plus, []),
            (notes, "two", entry, []), (notes, "two", entry, []),
            (notes, "four", body, [text]),
        ]
        phone.observe.side_effect = [
            (Screen(i, pkg, (node,), win), labels)
            for i, (pkg, win, node, labels) in enumerate(snapshots, 1)
        ]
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
        self.assertEqual([c.args[2].split()[1] for c in phone.gesture.call_args_list],
                         ["tap", "tap", "text", "tap", "tap", "tap"])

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
