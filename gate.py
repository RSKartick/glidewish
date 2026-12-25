import json
import re
import time
import unicodedata
from pathlib import Path

from domain import Act, Cap, Cmd, Direction, Verdict
from privacy import clean
from scope import NATIVE, NEW_NOTE, NOTE_TEST, RULES, permitted

BLOCK = Verdict.BLOCK
FIELDS = {
    Act.OPEN_APP: {"app"},
    Act.TAP: {"node_id"}, Act.TYPE: {"node_id", "text"},
    Act.SEARCH: {"text"}, Act.SCROLL: {"dir"},
    Act.ASK: set(), Act.DONE: set(),
}
DENIED = re.compile(
    r"\b(buy|pay|order|add\s+to\s+cart|send|delete|purchase|payment|checkout|"
    r"remove|erase|reset|account|sign\s*in|sign\s*out|subscribe|transfer)\b"
)


def parse(raw):
    if type(raw) is not dict or type(raw.get("act")) is not str:
        raise ValueError
    act = Act[raw["act"]]
    if set(raw) != {"act", "obs_id"} | FIELDS[act]:
        raise ValueError
    for key in ("obs_id", "node_id"):
        if key in raw and (type(raw[key]) is not int or raw[key] <= 0):
            raise ValueError
    if "text" in raw and (type(raw["text"]) is not str or not raw["text"].isprintable()):
        raise ValueError
    if "app" in raw and raw["app"] != "Notes":
        raise ValueError
    args = dict(raw, act=act)
    if "dir" in raw:
        if type(raw["dir"]) is not int:
            raise ValueError
        args["dir"] = Direction(raw["dir"])
    return Cmd(**args)


def covered(node, screen, *, note_typing=False):
    x, y = node.point
    ancestors = set(screen.ancestors(node))
    for other in screen.nodes:
        if other.id == node.id or other.id in ancestors or not other.usable_bounds:
            continue
        left, top, right, bottom = other.bounds
        if left <= x < right and top <= y < bottom:
            # Vivo draws these two decorative views before its editor. Only
            # keyboard input to the focused empty body has no tap point.
            if (note_typing and node.focused and other.id < node.id and not other.clickable
                    and not other.label and (other.role, other.resource_id) in {
                        ("android.widget.LinearLayout", "com.vivo.notes:id/whole_background_layout"),
                        ("android.widget.ImageView", "com.vivo.notes:id/middle_background")}):
                continue
            if other.clickable or node.id not in screen.ancestors(other):
                return True
    return False


def locate(screen, original, *, note_typing=False):
    matches = [n for n in screen.nodes if n.identity == original.identity]
    if len(matches) != 1:
        return None
    node = matches[0]
    if (not node.usable_bounds or not node.clickable or node.is_password
            or covered(node, screen, note_typing=note_typing)):
        return None
    return node


def allow_new_note(cmd, observation):
    return (permitted(NEW_NOTE) and cmd.act == Act.OPEN_APP and cmd.app == "Notes"
            and cmd.obs_id == observation)


def valid_sentence(text):
    return (type(text) is str and 12 <= len(text) <= 110
            and re.fullmatch(r"[A-Za-z]+(?:,? [A-Za-z]+){2,24}[.!?]?", text) is not None
            and not DENIED.search(text.casefold()) and clean(text) == text)


def decide(scope, screen, cmd):
    if (not permitted(scope) or screen.package != scope.package
            or cmd.obs_id != screen.obs_id or cmd.act not in scope.actions):
        return BLOCK
    needed = Cap.NAVIGATE
    if cmd.act in (Act.TYPE, Act.SEARCH):
        if scope == NEW_NOTE:
            if not valid_sentence(cmd.text):
                return BLOCK
        elif cmd.text != scope.argument:
            return BLOCK
        needed |= Cap.TYPE
    if cmd.act == Act.TAP:
        needed |= RULES[scope.package][0]
    if scope.caps & needed != needed:
        return BLOCK
    if cmd.act in (Act.SEARCH, Act.SCROLL):
        return Verdict.SAFE
    if cmd.act not in (Act.TAP, Act.TYPE):
        return BLOCK
    matches = [n for n in screen.nodes if n.id == cmd.node_id]
    if len(matches) != 1:
        return BLOCK
    node = matches[0]
    if scope.package == NOTE_TEST.package and not node.focused:
        return BLOCK
    if locate(screen, node, note_typing=scope.package == NOTE_TEST.package and cmd.act == Act.TYPE) is None:
        return BLOCK
    label = " ".join(unicodedata.normalize("NFKC", node.label).casefold().split())
    resource = re.sub(r"[_./:-]+", " ", node.resource_id.casefold())
    if DENIED.search(label) or DENIED.search(resource) or (
            NATIVE.get(scope.package, scope.package) == "fixture.maps"
            and ("start" in label.split() or "start" in resource.split())):
        return BLOCK
    if cmd.act == Act.TYPE:
        if (node.resource_id != scope.target or node.label != scope.label
                or node.role not in ("EditText", "android.widget.EditText")):
            return BLOCK
        return Verdict.SAFE
    return Verdict.SAFE if node.resource_id in scope.allow_taps else Verdict.CONFIRM


def audit(path, scope, obs_id, outcome, node=None):
    event = {"time_ms": time.time_ns() // 1_000_000, "task": scope.task_id,
             "obs_id": obs_id, "target": clean(node.resource_id) if node else scope.package,
             "action": "TAP" if obs_id else "READ", "decision": "CONFIRM",
             "outcome": outcome}
    if node:
        event["bounds"] = node.bounds
    try:
        with Path(path).open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(event) + "\n")
    except OSError:
        raise RuntimeError("Confirmation audit unavailable") from None
