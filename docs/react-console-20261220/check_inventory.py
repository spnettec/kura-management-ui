#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Fail if a Web2 servlet/resource name, mount, or multiplicity falls out of the migration table."""
from collections import Counter
from pathlib import Path
import re

HERE = Path(__file__).resolve().parent
SOURCE = (HERE.parents[1] / "bundles/org.eclipse.kura.web2/src/main/java/org/eclipse/kura/web/Console.java")
TEXT = SOURCE.read_text(encoding="utf-8")
CONSTANTS = dict(re.findall(r"\bstatic final String (\w+) = ([^;\n]+);", TEXT))


def literal(expression):
    def part(value):
        if re.fullmatch(r'"[^"]*"', value):
            return value[1:-1]
        if value not in CONSTANTS:
            raise ValueError("Review new Web2 path expression " + value)
        return literal(CONSTANTS[value])
    return "".join(part(s.strip()) for s in expression.split("+"))


def inventory():
    for url, folder in re.findall(r'\bregisterResources\(\s*([^,]+),\s*"([^"]+)"', TEXT):
        yield folder, literal(url)
    for name, url in re.findall(r'\bregisterServlet\(\s*"([^"]+)",\s*([^,]+),', TEXT):
        yield name, literal(url)


if __name__ == "__main__":
    reference = (HERE / "compatibility.md").read_text(encoding="utf-8")
    documented = Counter(re.findall(r"^\| \x60([^\x60]+)\x60 \| \x60([^\x60]+)\x60 \|", reference, re.M))
    actual = Counter(inventory())
    if actual != documented or not actual:
        raise SystemExit(f"Missing {actual - documented}, stale {documented - actual}")
    states = Counter(re.findall(r"^\| `[^`]+` \| `[^`]+` \| ([^|]+?) \| [^|]+ \|$", reference, re.M))
    if sum(states.values()) != sum(actual.values()) or not states.keys() <= {"本机", "共享", "兼容入口", "保留", "部分"}:
        raise SystemExit(f"Review coverage and explanation for each registration: {states}")
    print(f"{sum(actual.values())} Web2 registrations match the documented identifiers and paths.")
    print("Coverage by registration", dict(states))
