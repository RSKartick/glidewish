"""Local outcome checks. Never return raw media metadata to the planner."""
import re
from domain import Act


def playing(report, expected_title):
    if not expected_title.strip():
        return False
    matches = 0
    for section in re.split(r"(?m)^\s*package=", report)[1:]:
        package, _, rest = section.partition("\n")
        if package.strip() != "com.google.android.youtube":
            continue
        if not re.search(r"(?m)^\s*active=true\b", rest):
            continue
        states = re.findall(r"(?m)^\s*state=PlaybackState\s*\{\s*state=([^,}]+)", rest)
        if len(states) != 1 or states[0].strip() not in {"3", "PLAYING(3)", "PLAYING (3)"}:
            continue
        descriptions = re.findall(r"(?m)^\s*metadata:.*?description=([^\n]*)", rest)
        if len(descriptions) != 1:
            return False
        title = expected_title.strip().casefold()
        description = descriptions[0].strip().casefold()
        if description != title and not description.startswith(title + ","):
            return False
        matches += 1
    return matches == 1


def outcome(session, after):
    scope = session.scope
    visible = [n for n in after.nodes if n.usable_bounds and not n.is_password]
    labels = [n.label.casefold() for n in visible]
    if after.package != scope.package:
        return False
    if scope.task_id == 1 and session.last_act == Act.SEARCH:
        if after.package == "fixture.amazon":
            return scope.expected.casefold() in labels
        if any(scope.argument.casefold() in label for label in labels):
            return session._ask("Are USB cable search results visible in Amazon?") or "unverified"
    if scope.task_id == 2 and session.last_act == Act.TAP:
        candidates = [n for n in session.before if n.clickable and not n.is_password
                      and scope.argument.casefold() in n.label.casefold()]
        if not candidates or session.last_node != candidates[0]:
            return False
        return playing(session.device.media_session(scope), candidates[0].label)
    if scope.task_id == 3 and session.last_act == Act.TAP:
        return any(n.resource_id == "alarm_status" and n.label == scope.expected for n in visible)
    if scope.task_id == 4 and session.last_act == Act.TAP:
        return any(n.resource_id == "preview" and n.label == scope.expected for n in visible) and (
            scope.argument.casefold() in labels and "start" in labels)
    if scope.task_id == 5 and session.last_act == Act.TYPE:
        return (any(n.resource_id == "draft" and n.label == scope.argument for n in visible)
                and any(n.resource_id == "status" and n.label == "Unsent" for n in visible)
                and not any(n.resource_id == "sent" for n in visible))
    return False
