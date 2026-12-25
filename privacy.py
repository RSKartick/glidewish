import json
import re
import unicodedata

from domain import Policy
from scope import permitted

SECRET = re.compile(
    r"(?<![a-z])(?:otp|pin|codes?|passcode|cvv|one[- ]time password|verification|verify)(?![a-z])",
    re.I,
)
VALUES = re.compile(
    r"(?P<keep>[$€£₹¥]\s*\d[\d,]*(?:\.\d{1,2})?(?!\d)"
    r"|(?<!\d)(?:\d{4}[-./]\d{1,2}[-./]\d{1,2}|\d{1,2}[-./]\d{1,2}[-./]\d{4})(?!\d))"
    r"|(?P<number>\+?\d{10,}|\+?\(?\d+(?:[ ().-]+\d+)+)"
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


def clean(value):
    if type(value) is not str:
        raise ValueError("Only plain text is supported")
    value = unicodedata.normalize("NFKC", value)
    value = "".join(c for c in value if unicodedata.category(c) != "Cf")
    if re.search(r"password(?:\s*[:=]|\s+is\b)", value, re.I) or (
            SECRET.search(value) and len(re.findall(r"\d", value)) >= 3):
        return "[redacted]"
    value = re.sub(r"\S+@\S+", "[redacted]", value)
    value = VALUES.sub(redact_number, value)
    return " ".join(value.split())[:512]


def request_body(scope, screen, history=(), error="", limit=40, *, approved=False):
    if (not permitted(scope) or screen.package != scope.package
            or (scope.policy == Policy.ASK and approved is not True)):
        raise PermissionError("Package denied")
    if type(history) not in (tuple, list) or limit not in (40, 80, 150):
        raise ValueError("Unsupported context")
    visible = [n for n in screen.nodes if not n.is_password]
    visible.sort(key=lambda n: (n.resource_id != scope.target, not n.clickable))
    return json.dumps({
        "goal": clean(scope.goal), "package": scope.package, "obs_id": screen.obs_id,
        "history": [clean(line) for line in history], "error": clean(error),
        "nodes": [{"id": n.id, "role": clean(n.role), "label": clean(n.label),
                   "clickable": n.clickable} for n in visible[:limit]],
    }, ensure_ascii=False)
