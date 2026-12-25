from dataclasses import dataclass
from enum import IntEnum, IntFlag, auto


class Act(IntEnum):
    OPEN_APP, SEARCH, TAP, TYPE, SUBMIT, SCROLL, BACK, ASK, DONE = range(9)


class Direction(IntEnum):
    UP, DOWN = 0, 1


class Verdict(IntEnum):
    SAFE, CONFIRM, BLOCK = range(3)


class Policy(IntEnum):
    ALLOWED, ASK, BLOCKED = range(3)


class Cap(IntFlag):
    NAVIGATE = auto()
    TYPE = auto()
    ALARM = auto()
    PLAYBACK = auto()
    SEND = auto()
    PAY = auto()
    DELETE = auto()


@dataclass(frozen=True)
class Node:
    id: int
    role: str
    label: str
    bounds: tuple[int, int, int, int]
    clickable: bool
    is_password: bool
    resource_id: str = ""
    parent_id: int | None = None
    focused: bool = False

    @property
    def identity(self):
        return self.resource_id, self.role, self.label, self.bounds

    @property
    def usable_bounds(self):
        left, top, right, bottom = self.bounds
        return 0 <= left < right and 0 <= top < bottom

    @property
    def point(self):
        if not self.usable_bounds:
            raise ValueError("No usable point")
        x, y, right, bottom = self.bounds
        return (x + right) // 2, (y + bottom) // 2


@dataclass(frozen=True)
class Screen:
    obs_id: int
    package: str
    nodes: tuple[Node, ...]
    window: str = ""

    def ancestors(self, node):
        while node.parent_id is not None:
            node = self.nodes[node.parent_id - 1]
            yield node.id


@dataclass(frozen=True)
class Cmd:
    act: Act
    obs_id: int
    node_id: int | None = None
    app: str | None = None
    text: str | None = None
    dir: Direction | None = None


@dataclass(frozen=True)
class Scope:
    task_id: int
    goal: str
    package: str
    argument: str
    target: str
    label: str
    expected: str
    allow_taps: frozenset[str]
    actions: frozenset[Act]
    caps: Cap
    role: str
    effect: str
    policy: Policy
