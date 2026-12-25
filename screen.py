"""Parse in memory. Both formats retain the tree as immutable parent links."""
import re
import xml.etree.ElementTree as ET
from dataclasses import replace

from domain import Node, Screen


def flag(value):
    if value not in ("true", "false"):
        raise ValueError
    return value == "true"


def parse_screen(xml, package, obs_id, *, android=False, window=""):
    nodes = []

    def visit(element, parent=None, private=False, depth=0):
        if element.tag != "node" or depth > 80 or len(nodes) >= 5000:
            raise ValueError
        a = element.attrib
        if a.get("package", None if android else package) != package:
            raise ValueError
        if android:
            role = a["class"]
            match = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", a["bounds"])
            if not match:
                raise ValueError
            bounds = tuple(map(int, match.groups()))
            desc, resource = a.get("content-desc", ""), a.get("resource-id", "")
            enabled = flag(a["enabled"])
        else:
            if set(a) - {"role", "package", "bounds", "text", "desc", "resource",
                         "clickable", "password", "focused"}:
                raise ValueError
            role, bounds = a["role"], tuple(map(int, a["bounds"].split(",")))
            desc, resource, enabled = a.get("desc", ""), a.get("resource", ""), True
        if len(bounds) != 4 or max(bounds) > 65535:
            raise ValueError
        if not role.strip() or "dialog" in role.casefold():
            raise ValueError
        private = flag(a["password"]) or private
        parts = [] if private else [a.get("text", ""), desc]
        if android and any(re.search(
                r"\b(?:(?:sign|log)[ -]?in (?:to continue|required)|allow (?:.+ )?access to|"
                r"grant permission)\b", part, re.I) for part in parts):
            raise PermissionError("Authentication or permission prompt")
        node = Node(len(nodes)+1, role, "", bounds, flag(a["clickable"]) and enabled,
                    private, resource, parent, flag(a.get("focused", "false")))
        if not node.usable_bounds:
            node = replace(node, clickable=False)
        nodes.append(node)
        for child in element:
            sub = visit(child, node.id, private, depth+1)
            if not sub.clickable and not sub.is_password and (node.clickable or parent is not None):
                parts.append(sub.label)
        label = " ".join(dict.fromkeys(p.strip() for p in parts if p.strip()))
        if len(label) > 16384:
            raise ValueError
        nodes[node.id-1] = replace(node, label=label)
        return nodes[node.id-1]

    try:
        if not isinstance(xml, str) or "<!" in xml or len(xml) > 2_000_000:
            raise ValueError
        root = ET.fromstring(xml)
        if android:
            if root.tag != "hierarchy" or len(root) != 1 or set(root.attrib) - {"rotation"}:
                raise ValueError
        elif root.tag != "screen" or root.attrib != {"package": package} or not len(root):
            raise ValueError
        for item in root:
            visit(item)
        return Screen(obs_id, package, tuple(nodes), window)
    except (ValueError, KeyError, ET.ParseError, LookupError, OverflowError):
        raise PermissionError("Invalid hierarchy or uncertain window ownership") from None


def parse_fixture(xml, package, obs_id):
    return parse_screen(xml, package, obs_id, android="<hierarchy" in xml)
