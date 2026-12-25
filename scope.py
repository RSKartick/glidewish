import json
from pathlib import Path

from domain import Act, Cap, Policy, Scope

ROOT = Path(__file__).parent
NAV = Cap.NAVIGATE
# Candidate native packages are disabled until selected in tasks and local policy.
NATIVE = {
    "com.amazon.mShop.android.shopping": "fixture.amazon",
    "com.google.android.youtube": "fixture.youtube",
    "com.google.android.deskclock": "fixture.clock",
    "com.google.android.apps.maps": "fixture.maps",
}
RULES = {
    "fixture.amazon": (NAV, "Button", "focus search"),
    "fixture.youtube": (NAV | Cap.PLAYBACK, "Button", "play first matching video"),
    "fixture.clock": (NAV | Cap.ALARM, "Button", "enable 07:00 alarm"),
    "fixture.maps": (NAV, "Button", "preview directions"),
    "fixture.chat": (NAV, "EditText", "focus draft field"),
}
RULES.update({package: RULES[key] for package, key in NATIVE.items()})


def policy_for(package, config):
    if package not in RULES or package in config["blocked"]:
        return Policy.BLOCKED
    if package in config["ask"]:
        return Policy.ASK
    if package in config["allowed"]:
        return Policy.ALLOWED
    return Policy.BLOCKED


def read_json(name):
    return json.loads((ROOT / name).read_text(encoding="utf-8"))


def permitted(scope):
    # A configuration edit may revoke access, never grant it mid-task.
    if scope.policy == Policy.BLOCKED:
        return False
    return policy_for(scope.package, read_json("config.json")) == scope.policy


def resolve(goal):
    matches = [t for t in read_json("tasks.json") if t["goal"] == goal]
    if len(matches) != 1:
        raise ValueError("Choose one exact task goal from tasks.json")
    task = matches[0].copy()
    package = task["package"]
    policy = policy_for(package, read_json("config.json"))
    if policy == Policy.BLOCKED:
        raise PermissionError("Package denied")
    caps, role, effect = RULES[package]
    actions = {Act.TAP}
    if NATIVE.get(package, package) in ("fixture.amazon", "fixture.maps", "fixture.youtube"):
        actions.update((Act.SEARCH, Act.SCROLL))
        caps |= Cap.TYPE
    if package == "fixture.chat":
        actions.add(Act.TYPE)
        caps |= Cap.TYPE
    taps = task.pop("allow_taps")
    if type(taps) is not list or any(type(t) is not str or not t.strip() for t in taps):
        raise ValueError("Invalid task tap target")
    return Scope(task_id=task.pop("id"), **task, allow_taps=frozenset(taps),
                 actions=frozenset(actions), caps=caps, role=role,
                 effect=effect, policy=policy)
