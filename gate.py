import json
import re
import time
import unicodedata
from pathlib import Path

from domain import Act, Cap, Cmd, Direction, Policy, Verdict
from scope import RULES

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


def decide(scope, screen, cmd):
    if (scope.policy == Policy.BLOCKED or screen.package != scope.package or scope.package not in RULES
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
    targets = [n for n in screen.nodes if n.resource_id == scope.target]
    if len(targets) != 1:
        return BLOCK
    node = targets[0]
    if (node.id != cmd.node_id or node.role != scope.role or node.is_password
            or not node.clickable):
        return BLOCK
    x, y, r, b = node.bounds
    if any(other != node and other.clickable
           and other.bounds[0] <= (x+r)//2 < other.bounds[2]
           and other.bounds[1] <= (y+b)//2 < other.bounds[3] for other in screen.nodes):
        return BLOCK
    label = " ".join(unicodedata.normalize("NFKC", node.label).casefold().split())
    if DENIED.search(label) or (scope.package == "fixture.maps" and label == "start"):
        return BLOCK
    if label and node.label != scope.label:
        return BLOCK  # outside the locally defined effect
    if cmd.act == Act.TYPE:
        return Verdict.SAFE if node.role == "EditText" and label else BLOCK
    if not label:
        return Verdict.CONFIRM
    return Verdict.SAFE if node.resource_id in scope.allow_taps else Verdict.CONFIRM


def audit(path, scope, obs_id, outcome):
    event = {"time_ms": time.time_ns() // 1_000_000, "task": scope.task_id,
             "obs_id": obs_id, "target": scope.target if obs_id else scope.package,
             "action": "TAP" if obs_id else "READ", "decision": "CONFIRM",
             "outcome": outcome}
    try:
        with Path(path).open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(event) + "\n")
    except OSError:
        raise RuntimeError("Confirmation audit unavailable") from None
