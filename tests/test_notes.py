import unittest
from device import window_id
from test_m2 import WINDOW

PKG = "com.vivo.notes"
EDITOR = (WINDOW.replace("fixture.amazon", PKG).replace("/.Main}", "/com.vivo.notes.EditNote type=1}")
          .replace(".Main t1", ".EditNote t1"))
WALL = """  Window #1 Window{cc u0 Wallpaper}:
    mOwnerUid=1000 package=com.android.systemui
    mAttrs={ty=WALLPAPER}
    mHasSurface=true isOnScreen=false isVisible=false
"""


class EditorTests(unittest.TestCase):
    def test_live_proposal_required_and_content_excluded(self):
        import json
        from notes_test import run, scope
        from device import Frame, FakeDevice
        from test_m2 import xml, element
        from unittest.mock import patch
        def editor(label):
            content = element("private title", bounds="[110,0][200,100]") + element(
                label, role=scope.role, focused="true", resource=scope.target)
            return Frame(PKG, xml(content).replace("fixture.amazon", PKG))
        for text in ("other", scope.argument):
            device = FakeDevice(editor(""), editor(""), editor(scope.expected))
            def planner(body):
                self.assertNotIn("private title", body)
                self.assertNotIn(PKG, body)
                data = json.loads(body)
                return dict(act="TYPE", obs_id=data["obs_id"], node_id=data["nodes"][0]["id"], text=text)
            with patch("builtins.print"):
                if text != scope.argument:
                    with self.assertRaises(PermissionError):
                        run(device, planner)
                    self.assertFalse(device.actions)
                else:
                    run(device, planner)
                    self.assertEqual([cmd.text for cmd in device.actions], [text])

    def test_keyboard_only_background_exception(self):
        from notes_test import scope, field
        from screen import parse_fixture
        from test_m2 import xml, element
        from gate import covered, decide, parse
        from domain import Verdict
        from privacy import request_body
        for rid in ("middle_background", "unknown"):
            bg = element(role="android.widget.ImageView", clickable="false", resource=PKG+":id/"+rid)
            edit = element(role=scope.role, focused="true", resource=scope.target)
            screen = parse_fixture(xml(bg+edit).replace("fixture.amazon", PKG), PKG, 1)
            body = field(screen)
            self.assertTrue(covered(body, screen))
            cmd = parse(dict(act="TYPE", obs_id=1, node_id=body.id, text=scope.argument))
            self.assertEqual(decide(scope, screen, cmd),
                             Verdict.SAFE if rid == "middle_background" else Verdict.BLOCK)
            with self.assertRaises(PermissionError):
                request_body(scope, screen, approved=True)

    def test_only_empty_focused_body(self):
        from notes_test import field
        from screen import parse_fixture
        from test_m2 import xml, element
        for text, focus, rid in (("", "true", "line_edit_text"), ("existing", "true", "line_edit_text"),
                                 ("", "false", "line_edit_text"), ("", "true", "title_edit_text")):
            raw = xml(element(text, role="android.widget.EditText", focused=focus,
                              resource=PKG+":id/"+rid)).replace("fixture.amazon", PKG)
            screen = parse_fixture(raw, PKG, 1)
            if text or focus == "false" or rid != "line_edit_text":
                with self.assertRaises(PermissionError):
                    field(screen)
            else:
                self.assertEqual(field(screen).id, 2)

    def test_current_window(self):
        self.assertIn("EditNote", window_id(EDITOR + WALL, PKG))

    def test_wrong_activity_and_overlays(self):
        for report in (EDITOR.replace(".EditNote t1", ".Other t1"), EDITOR + EDITOR,
                       EDITOR + WALL.replace("isVisible=false", "isVisible=true"),
                       EDITOR + WALL.replace("WALLPAPER", "INPUT_METHOD"),
                       EDITOR.replace("type=1", "type=2")):
            with self.assertRaises(PermissionError):
                window_id(report, PKG)
