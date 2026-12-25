from dataclasses import dataclass

from domain import Policy
from scope import RULES
from screen import parse_fixture


@dataclass(frozen=True)
class Frame:
    package: str
    xml: str
    trusted_window: bool = True


class FakeDevice:
    def __init__(self, *frames):
        self.frames = list(frames)
        self.actions = []
        self.reads = 0
        self._serial = 0

    def _observe(self, scope):
        if not self.frames:
            raise PermissionError("No device")
        frame = self.frames[0]
        if (scope.policy == Policy.BLOCKED or scope.package not in RULES
                or frame.package != scope.package or frame.trusted_window is not True):
            raise PermissionError("Foreground or window denied")
        if len(self.frames) > 1:
            self.frames.pop(0)
        self.reads += 1
        self._serial += 1
        return parse_fixture(frame.xml, scope.package, self._serial)

    def _perform(self, cmd):
        self.actions.append(cmd)
