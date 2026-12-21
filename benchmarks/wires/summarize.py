# SPDX-License-Identifier: EPL-2.0
"""Check complete browser trials, then calculate medians and ranges in milliseconds."""
import json
import sys
from pathlib import Path
from statistics import median


def stats(rows):
    data = {}
    for step in ("directory", "driver", "asset", "wires"):
        samples = [r[step] for r in rows]
        data[step] = {k: median(s[k] for s in samples) for k in samples[0]}
        data[step]["range"] = [min(s["ms"] for s in samples), max(s["ms"] for s in samples)]
    for name, steps in [("toAsset", ["directory", "driver", "asset"]),
                        ("all", ["directory", "driver", "asset", "wires"])]:
        totals = [sum(r[k]["ms"] for k in steps) for r in rows]
        data[name] = {"ms": median(totals), "range": [min(totals), max(totals)]}
    return data


def summarize(root):
    versions = set()
    summary = {}
    for scene, graph in [("regular", "64-48"), ("large", "320-240")]:
        pair = {}
        for variant in ("gwt", "react"):
            source = root / f"{scene}-{variant}.jsonl"
            rows = list(map(json.loads, source.read_text().splitlines()))
            if [r["n"] for r in rows] != list(range(6)):
                raise ValueError(f"expected a warm-up and five trials in {source}")
            for r in rows:
                versions.add(r["chrome"])
                if (r.get("graph") != graph or r["variant"] != variant or r["scene"] != scene
                        or r["errors"] or "failure" in r or "testError" in r):
                    raise ValueError(f"incomplete {source} trial {r['n']}")
            pair[variant] = stats(rows[1:])
        summary[scene] = pair
    if len(versions) != 1:
        raise ValueError("browser version changed")
    return dict(chrome=versions.pop(), **summary)


if __name__ == "__main__":
    print(json.dumps(summarize(Path(sys.argv[1])), indent=2))
