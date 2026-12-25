import json
import re
import unicodedata

from domain import Policy
from scope import RULES

PATTERNS = [
    r"\S+@\S+",
    r"\b(?:otp|pin|verification code|passcode|one.time code)\b[^\d\n]{0,24}(?:\d[ -]?){3,10}",
    r"\b\d{3,8}\b\s+(?:is\s+)?(?:your\s+)?(?:otp|pin)\b",
    r"\+?(?:\d[\s().-]*){6,}\d",
]


def clean(value):
    if type(value) is not str:
        raise ValueError("Only plain text is supported")
    value = unicodedata.normalize("NFKC", value)
    value = "".join(c for c in value if unicodedata.category(c) != "Cf")
    for pattern in PATTERNS:
        value = re.sub(pattern, "[redacted]", value, flags=re.I)
    return " ".join(value.split())[:512]


def request_body(scope, screen, history=(), error="", limit=40, *, approved=False):
    if (scope.policy == Policy.BLOCKED or screen.package != scope.package
            or (scope.policy == Policy.ASK and approved is not True)
            or scope.package not in RULES):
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
