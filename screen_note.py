"""Create a note using only model-selected gestures on Android accessibility nodes."""
import argparse
import json
import logging
import re
import time
import xml.etree.ElementTree as ET

from device import AdbDevice, PACKAGE_NAME, input_text, window_id
from domain import Act, Direction
from gate import parse, valid_sentence
from model import gemini, now_ms
from privacy import SanitizedRequest
from scope import read_json

GOAL = ("Open the Notes app, create a new blank note, and write an original, uplifting "
        "sentence about nature using English letters and spaces and a final period. "
        "Save it, close the editor, then reopen that same note to verify the text.")
CREATE = {"new note", "add note", "create note", "create a note", "create new note"}
DRAWER = {"all apps", "app drawer", "apps"}
BODY = {"note", "body", "content", "write a note", "start writing", "type a note", "note content"}
TITLE = {"title", "note title"}
SAVE = {"save", "save note", "done", "finish"}
CLOSE = {"back", "go back", "navigate up", "close", "close editor", "close note"}
EDITOR = "android.widget.EditText"


def empty_search(labels):
    return len(labels) == 1 and labels[0].strip().casefold() in {
        "", "search apps", "search installed apps", "search local apps"
    }


def ui_dump(xml, owner, window, obs, mode, expected=None):
    """Read geometry and export only fixed descriptions of eligible controls."""
    from screen import parse_screen
    if "<!" in xml or len(xml) > 2_000_000:
        raise PermissionError("Unsupported hierarchy")
    root = ET.fromstring(xml)
    raw_labels = []
    matches_note = set()
    previous_line = {}
    parents = {child: parent for parent in root.iter("node") for child in parent if child.tag == "node"}
    for item in root.iter("node"):
        a = item.attrib
        values = {a.get(k, "").strip().casefold() for k in ("text", "content-desc")}
        owned = a.get("package") == owner
        role = a.get("class")
        matches = set()
        if owned and mode == "launcher":
            matches = values & (DRAWER | {"notes"})
            # Some app grids dispatch taps on behalf of their focusable icon cells.
            parent = parents.get(item)
            if (matches == {"notes"} and role == "android.widget.TextView"
                    and a.get("focusable") == "true" and not len(item)
                    and parent is not None and parent.get("package") == owner
                    and parent.get("class", "").endswith((".RecyclerView", ".GridView"))):
                a["clickable"] = "true"
            if role == EDITOR:
                raw_labels.append(a.get("text", ""))
                matches = {"search installed apps"}
        elif owned and mode == "notes":
            matches = values & CREATE
        elif owned and mode == "editor" and role == EDITOR:
            # Keep existing editor text only long enough for a local exact match.
            raw_labels.append(a.get("text", ""))
            matches = values & (TITLE | BODY)
        elif owned and mode == "written":
            matches = values & (SAVE | CLOSE)
            if role == EDITOR:
                raw_labels.append(a.get("text", ""))
        elif owned and mode == "readback" and expected and a.get("text") == expected:
            raw_labels.append(expected)
        elif owned and mode == "reopen" and expected and a.get("text", "").strip():
            current = item
            while current is not None and current.get("clickable") != "true":
                current = parents.get(current)
            if current is not None and current.get("package") == owner:
                line = a["text"].strip()
                prior = previous_line.get(current, "")
                if expected in {line, prior + " " + line, prior + line}:
                    matches_note.add(current)
                previous_line[current] = line
        # All geometry is retained, including widgets whose labels are excluded.
        if not owned and mode != "launcher":
            raise PermissionError("Another app owns part of the window")
        a["package"] = owner
        a["text"] = next(iter(sorted(matches)), "")
        a["content-desc"] = ""
        a["resource-id"] = ""
    for item in matches_note:
        item.set("text", "matching test note")
    screen = parse_screen(ET.tostring(root, encoding="unicode"), owner, obs,
                          android=True, window=window)
    return screen, raw_labels


def target_kind(node, mode):
    if not node.usable_bounds or not node.clickable or node.is_password:
        return None
    if mode == "launcher":
        if node.label == "notes" and node.role in {"android.widget.TextView", "android.widget.Button",
                                                    "android.widget.ImageButton"}:
            return "Open Notes app"
        if node.label in DRAWER:
            return "Open app drawer"
        if node.role == EDITOR and node.label == "search installed apps":
            return "Search installed apps"
    if mode == "notes" and node.role in {"android.widget.Button", "android.widget.ImageButton"} and node.label in CREATE:
        return "Create a new note"
    if mode == "written" and node.label in SAVE | CLOSE:
        return f"Editor control: {node.label}"
    if mode == "reopen" and node.label == "matching test note":
        return "Open the note matching the sentence just written"
    return None


def covered(screen, target, mode=None):
    """Reject touchable overlaps. Earlier noninteractive backgrounds may underlay a control."""
    x, y = target.point
    ancestors = set(screen.ancestors(target))
    lists = {n.id for n in screen.nodes if n.role.endswith((".ListView", ".RecyclerView"))}
    for other in screen.nodes:
        if other == target or other.id in ancestors or not other.usable_bounds:
            continue
        left, top, right, bottom = other.bounds
        if not (left <= x < right and top <= y < bottom):
            continue
        # A separate floating create button is drawn after the scrolling list.
        if (mode == "notes" and target.role == "android.widget.ImageButton"
                and target.label in CREATE and other.id < target.id
                and not ancestors.intersection(lists)
                and lists.intersection(screen.ancestors(other))):
            continue
        # The launcher drawer has its own foreground subtree over the workspace.
        # Only its search field or a matching app icon may use this ordering.
        if (mode == "launcher" and target.label in {"search installed apps", "notes"}
                and other.id < target.id
                and any(n.label in DRAWER for n in screen.nodes)):
            continue
        if not other.clickable and (other.id < target.id or target.id in screen.ancestors(other)):
            continue
        return True
    return False


def options(screen, labels, mode):
    if mode != "editor":
        choices = {n.id: (n, caption) for n in screen.nodes
                   if (caption := target_kind(n, mode)) and not covered(screen, n, mode)}
        if mode == "launcher" and labels and not empty_search(labels):
            return {i: pair for i, pair in choices.items() if pair[1] == "Open Notes app"}
        return choices
    edits = [n for n in screen.nodes if n.role == EDITOR]
    if len(edits) != len(labels) or not edits or len(edits) > 2:
        raise PermissionError("Cannot identify a blank editor")
    fields = list(zip(edits, labels))
    if len(fields) == 2 and edits[0].bounds[1] >= edits[1].bounds[1]:
        raise PermissionError("Editor fields are ambiguous")
    for i, (node, label) in enumerate(fields):
        placeholders = TITLE if len(fields) == 2 and i == 0 else BODY
        if label.strip().casefold() not in (placeholders | {""}):
            raise PermissionError("A field already contains text")
    node = edits[-1]
    if not node.clickable or not node.usable_bounds or node.is_password or node.label in TITLE:
        raise PermissionError("Body unavailable")
    return {node.id: (node, "Blank note body")}


class Phone(AdbDevice):
    keyboard = None

    def current(self):
        report = self.current_window_report()
        matches = re.findall(r"mCurrentFocus=Window\{[0-9a-fA-F]+ u0 (" + PACKAGE_NAME + r")/", report)
        if len(matches) != 1 or "mShowingLockscreen=true" in report:
            raise PermissionError("Unlock the phone to continue")
        return matches[0], report

    def home_package(self):
        result = self._run(["adb", "-s", self.serial, "shell",
                            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"])
        names = re.findall(r"(?m)^(" + PACKAGE_NAME + r")/[\w.$]+$", result.strip())
        if len(names) != 1:
            raise PermissionError("Cannot identify Android home")
        return names[0]

    def checked_window(self, package, mode):
        owner, report = self.current()
        if owner != package:
            raise PermissionError("Foreground changed")
        return window_id(report, package, launcher=mode == "launcher",
                         trusted_keyboard=self.keyboard if mode in {"launcher", "editor", "written", "readback"} else None)

    def default_keyboard(self):
        result = self._run(["adb", "-s", self.serial, "shell",
                            "settings get secure default_input_method"]).strip()
        match = re.fullmatch(r"(" + PACKAGE_NAME + r")/[\w.$]+", result)
        return match[1] if match else None

    def observe(self, package, mode, expected=None):
        window = self.checked_window(package, mode)
        dump = self._dump_once()
        if self.checked_window(package, mode) != window:
            raise PermissionError("Window changed during observation")
        self._serial += 1
        return ui_dump(dump, package, window, self._serial, mode, expected)

    def gesture(self, screen, mode, command):
        if self.checked_window(screen.package, mode) != screen.window:
            raise PermissionError("Window changed before action")
        self._run(["adb", "-s", self.serial, "shell", command])
        time.sleep(0.75)


def request(screen, available, mode):
    data = {"goal": GOAL, "obs_id": screen.obs_id, "stage": mode,
            "nodes": [{"id": n.id, "role": n.role, "label": title, "focused": n.focused}
                      for n, title in available.values()]}
    if mode == "launcher":
        search = next((n for n, title in available.values() if title == "Search installed apps"), None)
        actions = ["TAP", "SCROLL", "ASK"]
        if search and search.focused:
            actions.append("TYPE")
        data.update(actions=actions, navigation=(
            "The launcher supports an upward swipe to reveal the app drawer or more apps. "
            "When the Notes icon is visible, tap it. Otherwise, tap Search installed apps if it "
            "is visible but not focused. Use TYPE with text Notes only after search is focused. "
            "SCROLL dir 0 swipes upward, 1 swipes downward. Only open Notes."))
    elif mode == "editor":
        data["actions"] = ["TYPE", "TAP", "ASK"]
        data["stage_hint"] = "The note is still blank. Compose your sentence now."
    elif mode == "written":
        data["actions"] = ["TAP", "ASK"]
        data["stage_hint"] = ("The text was verified in the editor. Pick a visible Save or Done control "
                              "when offered. Use a visible back or close control to return to the list.")
    elif mode == "reopen":
        data["actions"] = ["TAP", "ASK"]
        data["stage_hint"] = "The editor was closed. Open the visible note matching the text you wrote."
    else:
        data["actions"] = ["TAP", "ASK"]
    return SanitizedRequest(json.dumps(data))


def run(phone, planner, notes_package):
    if not re.fullmatch(PACKAGE_NAME, notes_package) or notes_package in read_json("config.json")["blocked"]:
        raise PermissionError("Notes package unavailable")
    home = phone.home_package()
    # Start at the launcher using the ordinary Android Home key, without reading the prior app.
    if phone.current()[0] != home:
        phone._run(["adb", "-s", phone.serial, "shell", "input keyevent KEYCODE_HOME"])
        time.sleep(0.75)
    draft_from = None
    for _ in range(12):
        owner, _ = phone.current()
        if owner not in {home, notes_package}:
            raise PermissionError("An unrelated app opened")
        mode = "launcher" if owner == home else ("editor" if draft_from else "notes")
        screen, labels = phone.observe(owner, mode)
        if draft_from and screen.window == draft_from:
            raise PermissionError("New editor did not open")
        available = options(screen, labels, mode)
        cmd = parse(planner(request(screen, available, mode)))
        if cmd.obs_id != screen.obs_id:
            raise PermissionError("Stale proposal")
        if cmd.act == Act.SCROLL and mode == "launcher":
            if any(title == "Search installed apps" for _, title in available.values()):
                raise PermissionError("Select the visible launcher search field")
            fresh, _ = phone.observe(owner, mode)
            if screen.window != fresh.window or screen.nodes != fresh.nodes:
                raise PermissionError("Launcher changed")
            left, top, right, bottom = fresh.nodes[0].bounds
            if not fresh.nodes[0].usable_bounds or bottom-top < 100:
                raise PermissionError("No gesture area")
            x = (left+right)//2
            start, end = top+int((bottom-top)*0.82), top+int((bottom-top)*0.29)
            if cmd.dir == Direction.DOWN:
                start, end = end, start
            print("Gemini SCROLL", cmd.dir.name, flush=True)
            phone.gesture(fresh, mode, f"input swipe {x} {start} {x} {end} 420")
            continue
        if cmd.act not in {Act.TAP, Act.TYPE} or cmd.node_id not in available:
            raise PermissionError("Gemini did not choose an eligible control")
        node, title = available[cmd.node_id]
        fresh, current_labels = phone.observe(owner, mode)
        targets = [n for n, caption in options(fresh, current_labels, mode).values()
                   if caption == title and n.identity == node.identity and n.focused == node.focused]
        if screen.window != fresh.window or len(targets) != 1:
            raise PermissionError("Target changed")
        current = targets[0]
        if cmd.act == Act.TAP:
            if covered(fresh, current, mode):
                raise PermissionError("Target covered")
            print("Gemini TAP", title, flush=True)
            phone.gesture(fresh, mode, "input tap %d %d" % current.point)
            if mode == "notes":
                draft_from = fresh.window
            continue
        if mode == "launcher" and title == "Search installed apps" and current.focused:
            if cmd.text != "Notes" or not empty_search(current_labels) or labels != current_labels:
                raise PermissionError("Only a blank app search can receive Notes")
            print("Gemini TYPE Notes in launcher search", flush=True)
            phone.gesture(fresh, mode, input_text(cmd.text))
            continue
        if mode != "editor" or not current.focused or not valid_sentence(cmd.text):
            raise PermissionError("Typing proposal denied")
        print("Gemini TYPE original sentence", flush=True)
        phone.gesture(fresh, mode, input_text(cmd.text))
        after, written = phone.observe(owner, "editor")
        if after.window != fresh.window or not written or written[-1] != cmd.text:
            raise PermissionError("Exact readback failed. Do not replay")
        print("Verified newly written text", flush=True)
        return verify_saved(phone, planner, owner, after.window, cmd.text)
    raise PermissionError("Step limit")


def verified_tap(phone, planner, owner, screen, mode, expected):
    available = options(screen, [], mode)
    if not available or (mode == "reopen" and len(available) != 1):
        raise PermissionError("Could not identify a unique saved note or a visible editor control")
    cmd = parse(planner(request(screen, available, mode)))
    if cmd.act != Act.TAP or cmd.obs_id != screen.obs_id or cmd.node_id not in available:
        raise PermissionError("Model did not select a permitted visible control")
    node, title = available[cmd.node_id]
    fresh, fields = phone.observe(owner, mode, expected)
    if mode == "written" and (not fields or fields[-1] != expected):
        raise PermissionError("Draft changed before tap")
    fresh_options = options(fresh, [], mode)
    targets = [n for n, caption in fresh_options.values() if caption == title and n.identity == node.identity]
    if (fresh.window != screen.window or len(targets) != 1
            or (mode == "reopen" and len(fresh_options) != 1)):
        raise PermissionError("Control changed")
    print("Gemini TAP", title, flush=True)
    phone.gesture(fresh, mode, "input tap %d %d" % targets[0].point)


def verify_saved(phone, planner, owner, editor_window, expected):
    for _ in range(4):
        screen, fields = phone.observe(owner, "written")
        if screen.window != editor_window and not fields:
            break
        if screen.window != editor_window or not fields or fields[-1] != expected:
            raise PermissionError("Could not verify editor state")
        verified_tap(phone, planner, owner, screen, "written", expected)
    else:
        raise PermissionError("Editor did not close")
    print("Confirmed editor closed", flush=True)
    listing, _ = phone.observe(owner, "reopen", expected)
    if listing.window != screen.window:
        raise PermissionError("Notes list changed")
    verified_tap(phone, planner, owner, listing, "reopen", expected)
    reopened, matches = phone.observe(owner, "readback", expected)
    if reopened.window == listing.window or not matches:
        raise PermissionError("Reopened text did not match")
    print("Verified saved note after reopening:", expected, flush=True)
    return expected


def execute(notes_package):
    from launcher import pinned_phone
    serial = pinned_phone()
    phone = Phone(serial=serial, authorized={serial})
    phone.keyboard = phone.default_keyboard()
    planner = gemini(read_json("config.json"))
    phone.deadline = planner.deadline = now_ms()+180000
    try:
        return run(phone, planner, notes_package)
    finally:
        print("Live calls", planner.calls, flush=True)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", required=True, help="The locally approved Notes package")
    args = parser.parse_args()
    try:
        execute(args.package)
    except PermissionError as error:
        raise SystemExit("Stopped: " + str(error))
    except Exception as error:
        raise SystemExit("Stopped: " + type(error).__name__)
