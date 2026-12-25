"""One offline proposal per step. No SDK or ADB dependencies."""
from domain import Act, Policy, Verdict
from gate import audit, decide, parse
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
        screen = self.device._observe(scope)
        body = request_body(scope, screen, history, error, limit, approved=self._approved)
        cmd = parse(propose(body))
        if cmd.obs_id != screen.obs_id:
            return "blocked"
        if cmd.act in (Act.ASK, Act.DONE):
            return "ask" if cmd.act == Act.ASK else "unverified"

        def unchanged():
            fresh = self.device._observe(scope)
            return fresh.package == screen.package and fresh.nodes == screen.nodes

        if not unchanged():
            return "replan"
        verdict = decide(scope, screen, cmd)
        if verdict == Verdict.BLOCK:
            return "blocked"
        if verdict == Verdict.CONFIRM:
            outcome = "interrupted"
            try:
                question = (f"{scope.package} / {scope.target} at "
                            f"{screen.nodes[cmd.node_id-1].bounds}: {scope.effect}?")
                if self.confirm(question) is not True:
                    outcome = "denied"
                    return "blocked"
                outcome = "invalidated"
                if not unchanged():
                    return "replan"
                outcome = "approved"
            finally:
                audit(self.log, scope, screen.obs_id, outcome)
        self.device._perform(cmd)
        return "executed"
