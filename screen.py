"""Strict synthetic fixture format. Android hierarchy support belongs to M2."""
import xml.etree.ElementTree as ET

from domain import Node, Screen


def flag(value):
    if value not in ("true", "false"):
        raise ValueError
    return value == "true"


def parse_fixture(xml, package, obs_id):
    try:
        if "<!" in xml or len(xml) > 100_000:
            raise ValueError
        root = ET.fromstring(xml)
        if root.tag != "screen" or root.attrib != {"package": package} or not len(root):
            raise ValueError
        nodes = []
        for i, child in enumerate(root, 1):
            a = child.attrib
            if child.tag != "node" or len(child) or a.get("package", package) != package:
                raise ValueError
            if set(a) - {"package", "role", "text", "desc", "bounds", "clickable",
                         "password", "resource"} or a["role"] not in ("Button", "EditText", "Text"):
                raise ValueError
            bounds = tuple(map(int, a["bounds"].split(",")))
            x, y, right, bottom = bounds
            if not (0 <= x < right and 0 <= y < bottom):
                raise ValueError
            label = " ".join(filter(None, (a.get("text"), a.get("desc")))).strip()
            nodes.append(Node(i, a["role"], label, bounds, flag(a["clickable"]),
                              flag(a["password"]), a.get("resource", "")))
        return Screen(obs_id, package, tuple(nodes))
    except (ValueError, KeyError, ET.ParseError, LookupError):
        raise PermissionError("Invalid or ambiguous fixture") from None
