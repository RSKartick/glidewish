import json
import re
import time
import unicodedata
from pathlib import Path

from domain import Act, Cap, Cmd, Direction, Verdict
from privacy import clean
from scope import RULES, permitted

BLOCK = Verdict.BLOCK
FIELDS = {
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
    args = dict(raw, act=act)
    if "dir" in raw:
        if type(raw["dir"]) is not int:
            raise ValueError
        args["dir"] = Direction(raw["dir"])
    return Cmd(**args)


def unobstructed(node, screen):
    x, y, r, b = node.bounds
    for other in screen.nodes:
        if other is node:
            continue
        left, top, right, bottom = other.bounds
        if max(x, left) < min(r, right) and max(y, top) < min(b, bottom):
            return False
    return True


def locate(screen, original):
    matches = [n for n in screen.nodes if n.resource_id == original.resource_id
               and (original.resource_id or n.bounds == original.bounds)]
    if len(matches) != 1:
        return None
    node = matches[0]
    if (node.role != original.role or node.label != original.label
            or node.bounds != original.bounds or not node.clickable
            or node.is_password or not unobstructed(node, screen)):
        return None
    return node


def decide(scope, screen, cmd):
    if (not permitted(scope) or screen.package != scope.package
            or cmd.obs_id != screen.obs_id or cmd.act not in scope.actions):
        return BLOCK
    needed = Cap.NAVIGATE
    if cmd.act in (Act.TYPE, Act.SEARCH):
        if cmd.text != scope.argument:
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
    if node.role != scope.role or locate(screen, node) is None:
        return BLOCK
    label = " ".join(unicodedata.normalize("NFKC", node.label).casefold().split())
    resource = re.sub(r"[_./:-]+", " ", node.resource_id.casefold())
    if DENIED.search(label) or DENIED.search(resource) or (
            scope.package == "fixture.maps" and (label == "start" or "start" in resource.split())):
        return BLOCK
    if cmd.act == Act.TYPE:
        if node.resource_id != scope.target or node.label != scope.label or node.role != "EditText":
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
