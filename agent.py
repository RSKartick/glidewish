"""Bounded foreground task execution with one local decision per proposal."""
from dataclasses import replace

from domain import Act, Policy, Verdict
from gate import audit, decide, locate, parse
from privacy import request_body
from scope import resolve
from model import Paused, Planner, now_ms
from outcomes import outcome


def terminal(question):
    return input(question + " [y/N] ").strip().lower() == "y"


class Session:
    def __init__(self, goal, device, confirm=terminal, log="confirmations.jsonl", *, native=None):
        self.scope = resolve(goal, native=native)
        self.device = device
        self.confirm = confirm
        self.log = log
        self._approved = False
        self.deadline = None
        self.user_wait_ms = 0
        self.confirms = 0

    def _check_time(self):
        if self.deadline is not None and now_ms() >= self.deadline:
            raise TimeoutError

    def _ask(self, question):
        self._check_time()
        start = now_ms()
        self.confirms += 1
        try:
            answer = self.confirm(question)
        finally:
            self.user_wait_ms += now_ms() - start
        self._check_time()
        return answer is True

    def run(self, propose, *, steps=20, duration_ms=120000):
        if type(steps) is not int or not 1 <= steps <= 20 or type(duration_ms) is not int or duration_ms <= 0:
            raise ValueError("Invalid task limits")
        self.deadline = now_ms() + duration_ms
        if hasattr(self.device, "deadline"):
            self.device.deadline = self.deadline
        if isinstance(propose, Planner):
            propose.deadline = self.deadline
        stagnant = 0
        try:
            for _ in range(steps):
                self._check_time()
                status = self.step(propose, limit=(40, 80, 150)[stagnant])
                if status == "replan":
                    continue
                if status != "executed":
                    return status
                self._check_time()
                after = self.device._observe(self.scope, approved=self._approved)
                self._check_time()
                result = outcome(self, after)
                if result:
                    return "success" if result is True else result
                stagnant = stagnant + 1 if self.before == after.nodes else 0
                if stagnant >= 3:
                    return "no_progress"
            return "step_limit"
        except (KeyboardInterrupt, EOFError):
            return "cancelled"
        except TimeoutError:
            return "timeout"
        except PermissionError:
            return "blocked"
        except Exception:
            return "failed"

    def step(self, propose, *, history=(), error="", limit=40):
        try:
            return self._step(propose, history, error, limit)
        except (KeyboardInterrupt, EOFError):
            return "cancelled"
        except Paused:
            return "paused"
        except TimeoutError:
            return "timeout"
        except (ValueError, TypeError, KeyError, PermissionError):
            return "blocked"
        except Exception:
            return "failed"

    def _step(self, propose, history, error, limit):
        scope = self.scope
        if scope.policy == Policy.ASK and not self._approved:
            outcome = "interrupted"
            try:
                accepted = self._ask(f"Read {scope.package} for this task?")
                outcome = "approved" if accepted else "denied"
            finally:
                audit(self.log, scope, None, outcome)
            if not accepted:
                return "blocked"
            self._approved = True
        screen = self.device._observe(scope, approved=self._approved)
        body = request_body(scope, screen, history, error, limit, approved=self._approved)
        self._check_time()
        cmd = parse(propose(body))
        self._check_time()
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
                if not self._ask(question):
                    outcome = "denied"
                    return "blocked"
                outcome = "invalidated"
                current = refresh()
                if current is None:
                    return "replan"
                outcome = "approved"
            finally:
                audit(self.log, scope, screen.obs_id, outcome, target)
        self._check_time()
        self.before = screen.nodes
        self.last_act = current.act
        self.last_node = target
        self.device._perform(current, confirmed=verdict == Verdict.CONFIRM)
        return "executed"
