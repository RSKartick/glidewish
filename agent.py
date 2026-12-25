"""One offline proposal per step. No SDK or ADB dependencies."""
from dataclasses import replace

from domain import Act, Policy, Verdict
from gate import audit, decide, locate, parse
from privacy import request_body
from scope import resolve


def terminal(question):
    return input(question + " [y/N] ").strip().lower() == "y"


class Session:
    def __init__(self, goal, device, confirm=terminal, log="confirmations.jsonl"):
        self.scope = resolve(goal)
        self.device = device
        self.confirm = confirm
        self.log = log
        self._approved = False

    def step(self, propose, *, history=(), error="", limit=40):
        try:
            return self._step(propose, history, error, limit)
        except (KeyboardInterrupt, EOFError):
            return "cancelled"
        except (ValueError, TypeError, KeyError, PermissionError):
            return "blocked"
        except Exception:
            return "failed"

    def _step(self, propose, history, error, limit):
        scope = self.scope
        if scope.policy == Policy.ASK and not self._approved:
            outcome = "interrupted"
            try:
                accepted = self.confirm(f"Read {scope.package} for this task?") is True
                outcome = "approved" if accepted else "denied"
            finally:
                audit(self.log, scope, None, outcome)
            if not accepted:
                return "blocked"
            self._approved = True
        screen = self.device._observe(scope, approved=self._approved)
        body = request_body(scope, screen, history, error, limit, approved=self._approved)
        cmd = parse(propose(body))
        if cmd.obs_id != screen.obs_id:
            return "blocked"
        if cmd.act in (Act.ASK, Act.DONE):
            return "ask" if cmd.act == Act.ASK else "unverified"

        verdict = decide(scope, screen, cmd)
        if verdict == Verdict.BLOCK:
            return "blocked"
        target = next((n for n in screen.nodes if n.id == cmd.node_id), None)

        def refresh():
            # The device rejects dialogs and untrusted windows before returning.
            fresh = self.device._observe(scope, approved=self._approved)
            if fresh.package != screen.package or fresh.window != screen.window:
                return None
            current = replace(cmd, obs_id=fresh.obs_id)
            if target:
                found = locate(fresh, target)
                if found is None:
                    return None
                current = replace(current, node_id=found.id)
            elif fresh.nodes != screen.nodes:
                return None
            return current if decide(scope, fresh, current) == verdict else None

        current = refresh()
        if current is None:
            return "replan"
        if verdict == Verdict.CONFIRM:
            outcome = "interrupted"
            try:
                question = (f"{scope.package} / {scope.goal} — tap {target.label!r} "
                            f"({target.role}, {target.resource_id!r}, {target.bounds})?")
                if self.confirm(question) is not True:
                    outcome = "denied"
                    return "blocked"
                outcome = "invalidated"
                current = refresh()
                if current is None:
                    return "replan"
                outcome = "approved"
            finally:
                audit(self.log, scope, screen.obs_id, outcome, target)
        self.device._perform(current, confirmed=verdict == Verdict.CONFIRM)
        return "executed"
