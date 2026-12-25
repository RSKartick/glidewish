"""Single Gemini proposal for an explicitly prepared blank note."""
from dataclasses import replace
from privacy import blank_note_request
from device import AdbDevice, window_id
from domain import Verdict
from gate import decide, parse
from scope import NOTE_TEST as scope, NEW_NOTE, NUMBER_TESTS, permitted
from model import now_ms


class NotesDevice(AdbDevice):
    def _window_report(self):
        # Exclude historical ANR snapshots on Vivo.
        return self.current_window_report()

    def _window(self, task):
        if not permitted(task) or (task not in (scope, NEW_NOTE) and task not in NUMBER_TESTS):
            raise PermissionError("Not an approved note task")
        window = window_id(self._window_report(), task.package, notes_keyboard=True)
        if window.split()[2] != "com.vivo.notes/com.vivo.notes.EditNote":
            raise PermissionError("Not the note editor")
        return window


def field(screen, expected=""):
    bodies = [n for n in screen.nodes if n.resource_id == scope.target]
    if (screen.package != scope.package or len(bodies) != 1 or bodies[0].role != scope.role
            or bodies[0].label != expected or any(n.is_password for n in screen.nodes)
            or [n for n in screen.nodes if n.focused] != bodies):
        raise PermissionError("Unexpected editor state")
    return bodies[0]


def run(device, planner):
    first = device._observe(scope, approved=True)
    target = field(first)
    proposal = parse(planner(blank_note_request(first, target)))
    if proposal.node_id != target.id or decide(scope, first, proposal) != Verdict.SAFE:
        raise PermissionError("Unexpected model proposal")
    print("Gemini proposed", proposal.act.name, repr(proposal.text), flush=True)
    current = device._observe(scope, approved=True)
    body = field(current)
    if first.window != current.window or target.identity != body.identity:
        raise PermissionError("Editor changed")
    cmd = replace(proposal, node_id=body.id, obs_id=current.obs_id)
    if decide(scope, current, cmd) != Verdict.SAFE:
        raise PermissionError("Gate blocked input")
    device._perform(cmd)
    print("Input dispatched once", flush=True)
    return verify(device, current.window)


def verify(device, window=None):
    try:
        after = device._observe(scope, approved=True)
        if window is not None and after.window != window:
            return "unverified"
        field(after, scope.expected)
    except (PermissionError, OSError, RuntimeError):
        return "unverified"
    return "success"


def execute(serial, planner=None):
    """A verification-only call cannot construct or dispatch a command."""
    if not serial:
        raise ValueError("A test device serial is required")
    device = NotesDevice(authorized={serial}, serial=serial)
    device.deadline = now_ms() + 60000
    if planner is None:
        return verify(device)
    planner.deadline = device.deadline
    return run(device, planner)
