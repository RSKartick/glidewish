import json
from dataclasses import replace
from pathlib import Path

from domain import Act, Cap, Policy, Scope

ROOT = Path(__file__).parent
NAV = Cap.NAVIGATE
NOTE_TEST = Scope(0, 'Write exactly "Gemini Live test" in the focused empty note body', "com.vivo.notes", "Gemini Live test",
                  "com.vivo.notes:id/line_edit_text", "", "Gemini Live test", frozenset(),
                  frozenset({Act.TYPE}), NAV | Cap.TYPE, "android.widget.EditText",
                  "Type into a blank note", Policy.ASK)
PROBLEMS = ("9 - 8", "12 / 6", "square root of 9", "2 squared", "2 + 3",
            "3 times 2", "14 divided by 2", "2 cubed", "15 minus 6", "half of 20")
NEW_NOTE = replace(NOTE_TEST, goal="Create a new note and write an original sentence of your own.",
                   argument="", expected="", actions=frozenset({Act.OPEN_APP, Act.TYPE}))


def sequence_label(start, count):
    return " ".join(filter(None, [start, *(str(i) for i in range(1, count+1))]))


NUMBER_TESTS = tuple(
    replace(NOTE_TEST, goal=f"Solve {problem}. Use TYPE on the focused editor with only the answer as decimal digits.",
            argument=str(i), label=sequence_label(NOTE_TEST.expected, i-1), expected=sequence_label(NOTE_TEST.expected, i))
    for i, problem in enumerate(PROBLEMS, 1)
)
# Candidate native packages are disabled until selected in tasks and local policy.
NATIVE = {
    "in.amazon.mShop.android.shopping": "fixture.amazon",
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
    if scope in (NOTE_TEST, NEW_NOTE) or scope in NUMBER_TESTS:
        return scope.package not in read_json("config.json")["blocked"]
    return policy_for(scope.package, read_json("config.json")) == scope.policy


def resolve(goal, *, native=None):
    matches = [t for t in read_json("tasks.json") if t["goal"] == goal]
    if len(matches) != 1:
        raise ValueError("Choose one exact task goal from tasks.json")
    task = matches[0].copy()
    if native is not None:
        if NATIVE.get(native) != task["package"]:
            raise PermissionError("Package does not match task")
        task["package"] = native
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
