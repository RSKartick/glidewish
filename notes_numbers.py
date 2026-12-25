"""Ten live calls, each validated against the prepared Notes sequence."""
import logging
from dataclasses import replace

from domain import Verdict
from gate import decide, parse
from launcher import pinned_phone
from model import gemini, now_ms
from notes_test import NotesDevice, field
from privacy import number_request
from scope import NUMBER_TESTS, read_json


def count(device, planner):
    steps = NUMBER_TESTS
    initial = device._observe(steps[0], approved=True)
    window = initial.window
    for task in steps:
        try:
            node = field(initial, task.label)
        except PermissionError:
            continue
        proposal = parse(planner(number_request(task, initial, node)))
        if proposal.node_id != node.id or decide(task, initial, proposal) != Verdict.SAFE:
            raise PermissionError("Model proposal blocked")
        current = device._observe(task, approved=True)
        body = field(current, task.label)
        if current.window != window or node.identity != body.identity:
            raise PermissionError("Target changed")
        cmd = replace(proposal, obs_id=current.obs_id, node_id=body.id)
        if decide(task, current, cmd) != Verdict.SAFE:
            raise PermissionError("Revalidation failed")
        device._perform(cmd)
        print("Gemini TYPE", cmd.text, "dispatched", flush=True)
        initial = device._observe(task, approved=True)
        if initial.window != window:
            raise PermissionError("Editor changed")
        field(initial, task.expected)
        print("Verified", cmd.text, "calls", planner.calls, flush=True)
    field(initial, steps[-1].expected)
    print("PASS: all ten numbers present once in order", flush=True)


if __name__ == "__main__":
    logging.disable(logging.CRITICAL)
    try:
        serial = pinned_phone()
        device = NotesDevice(authorized={serial}, serial=serial)
        planner = gemini(read_json("config.json"))
        device.deadline = planner.deadline = now_ms()+120000
        count(device, planner)
    except PermissionError as error:
        print("Stopped", error)
        raise SystemExit(1)
    except Exception as error:
        print("Stopped", type(error).__name__)
        raise SystemExit(1)
