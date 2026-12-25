import json
import re
import unicodedata

from domain import Policy
from scope import NOTE_TEST, NEW_NOTE, NUMBER_TESTS, permitted

SECRET = re.compile(
    r"(?<![a-z])(?:otp|pin|codes?|passcode|cvv|one[- ]time password|verification|verify)(?![a-z])",
    re.I,
)
DATE = r"(?<!\d)(?:\d{4}[-./]\d{1,2}[-./]\d{1,2}|\d{1,2}[-./]\d{1,2}[-./]\d{4})(?!\d)"
PRICE = r"[$€£₹¥]\s*\d[\d,]*(?:\.\d{1,2})?(?!\d)"
VALUES = re.compile(
    rf"(?P<keep>{PRICE}|{DATE})"
    r"|(?P<number>\+?\d{10,}|\+?\(?\d+(?:[ ().-]+\d+)+)"
)
SCREEN_NUMBER = re.compile(
    rf"(?P<keep>{DATE}|{PRICE}|(?<!\w)\d{{1,8}}[.,]\d{{2}}(?!\d))"
    r"|(?<!\w)\d{4,8}(?!\w)"
)


def luhn(digits):
    total = 0
    for i, digit in enumerate(reversed(digits)):
        n = int(digit) * (2 if i % 2 else 1)
        total += n - 9 if n > 9 else n
    return total % 10 == 0


def redact_number(match):
    if match["keep"]:
        return match[0]
    digits = re.sub(r"\D", "", match[0])
    if (13 <= len(digits) <= 19 and luhn(digits)) or 10 <= len(digits) <= 13:
        return "[redacted]"
    return match[0]


def normalize(value):
    if type(value) is not str:
        raise ValueError("Only plain text is supported")
    value = unicodedata.normalize("NFKC", value)
    return "".join(c for c in value if unicodedata.category(c) != "Cf")


def clean(value, *, screen_secret=False):
    value = normalize(value)
    if re.search(r"password(?:\s*[:=]|\s+is\b)", value, re.I) or (
            SECRET.search(value) and len(re.findall(r"\d", value)) >= 3):
        return "[redacted]"
    value = re.sub(r"\S+@\S+", "[redacted]", value)
    value = VALUES.sub(redact_number, value)
    if screen_secret:
        value = SCREEN_NUMBER.sub(lambda m: m["keep"] or "[redacted]", value)
    return " ".join(value.split())[:512]


class SanitizedRequest(str):
    """Marker for serialized gateway output. Do not construct in adapters."""


def new_note_request(obs_id, node=None):
    if not permitted(NEW_NOTE) or type(obs_id) is not int:
        raise PermissionError("Notes denied")
    if node is None:
        data = {"goal": NEW_NOTE.goal, "actions": ["OPEN_APP", "ASK", "DONE"],
                "available_apps": ["Notes"], "obs_id": obs_id, "nodes": []}
    else:
        if (type(node.id) is not int or node.resource_id != NEW_NOTE.target or node.label
                or not node.focused or node.is_password or node.role != NEW_NOTE.role):
            raise PermissionError("Editor is not empty")
        data = {"goal": "Compose your own original uplifting sentence about nature. "
                        "Use 7 to 14 English words, letters and spaces only, ending with a period. "
                        "Use TYPE to put it in this new blank note.",
                "actions": ["TYPE"], "obs_id": obs_id,
                "nodes": [{"id": node.id, "role": "EditText", "focused": True, "empty": True}]}
    return SanitizedRequest(json.dumps(data))


def number_request(task, screen, node):
    if (task not in NUMBER_TESTS or not permitted(task) or screen.package != task.package
            or node.resource_id != task.target or node.role != task.role or node.label != task.label
            or not node.focused or node.is_password or not node.clickable or not node.usable_bounds
            or type(node.id) is not int or type(screen.obs_id) is not int):
        raise PermissionError("Unexpected test state")
    return SanitizedRequest(json.dumps({"goal": clean(task.goal), "obs_id": screen.obs_id,
        "nodes": [{"id": node.id, "role": "EditText", "focused": True}]}))


def blank_note_request(screen, node):
    if (not permitted(NOTE_TEST) or screen.package != NOTE_TEST.package
            or node.resource_id != NOTE_TEST.target or node.role != NOTE_TEST.role
            or node.label or not node.focused or node.is_password or not node.clickable
            or not node.usable_bounds or type(node.id) is not int or type(screen.obs_id) is not int):
        raise PermissionError("Not a blank editor")
    return SanitizedRequest(json.dumps({
        "goal": clean(NOTE_TEST.goal), "obs_id": screen.obs_id,
        "nodes": [{"id": node.id, "role": "EditText", "focused": True, "empty": True}]
    }))


def request_body(scope, screen, history=(), error="", limit=40, *, approved=False):
    if (scope.package == NOTE_TEST.package or not permitted(scope) or screen.package != scope.package
            or (scope.policy == Policy.ASK and approved is not True)):
        raise PermissionError("Package denied")
    if type(history) not in (tuple, list) or limit not in (40, 80, 150):
        raise ValueError("Unsupported context")
    # Scan before filtering and ranking. The warning can be below the model's slice.
    def signals_secret(node):
        label = normalize(node.label)
        return SECRET.search(label) or re.search(r"\bpassword\b", label, re.I)

    screen_secret = any(signals_secret(n) for n in screen.nodes)
    visible = [n for n in screen.nodes if not n.is_password]
    visible.sort(key=lambda n: (n.resource_id != scope.target, not n.clickable))
    return SanitizedRequest(json.dumps({
        "goal": clean(scope.goal), "package": scope.package, "obs_id": screen.obs_id,
        "argument": clean(scope.argument), "actions": sorted(a.name for a in scope.actions),
        "history": [clean(line) for line in history], "error": clean(error),
        "nodes": [{"id": n.id, "role": clean(n.role),
                   "label": clean(n.label, screen_secret=screen_secret),
                   "clickable": n.clickable} for n in visible[:limit]],
    }, ensure_ascii=False))
