#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Accept only the versioned, explicitly identified local console distribution."""
import hashlib
import io
import json
from pathlib import Path
import re
import sys
import zipfile


def unpack(archive, sha256, output):
    if archive.stat().st_size > 16 << 20:
        raise ValueError("Archive too large")
    data = archive.read_bytes()
    if not re.fullmatch(r"[0-9a-f]{64}", sha256) or hashlib.sha256(data).hexdigest() != sha256:
        raise ValueError("Embedded console SHA-256 mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as source:
        names = source.namelist()
        if len(names) > 256 or len(set(names)) != len(names) or sum(i.file_size for i in source.infolist()) > 32 << 20:
            raise ValueError("Invalid asset count or size")
        manifest = json.loads(source.read("manifest.json"))
        if (manifest.get("format") != 1 or manifest.get("base") != "/console/"
                or not re.fullmatch(r"\d+\.\d+\.\d+[-.\w]*", manifest["version"], re.ASCII)
                or set(names) != set(manifest["sha256"]) | {"manifest.json"}
                or "index.html" not in names):
            raise ValueError("Invalid console manifest")
        files = {}
        for name, digest in manifest["sha256"].items():
            if not re.fullmatch(r"index\.html|assets/[\w-]+\.(js|css)", name, re.ASCII):
                raise ValueError("Invalid asset path")
            content = source.read(name)
            if hashlib.sha256(content).hexdigest() != digest:
                raise ValueError(f"Corrupt embedded asset {name}")
            files[name] = content
        html = files["index.html"].decode("utf-8")
        entries = re.findall(r'(?:src|href)="([^"]+)"', html)
        if (not any(path.endswith(".js") for path in entries)
                or any(not path.startswith("/console/assets/") or path[9:] not in files
                       for path in entries if not path.startswith("data:"))):
            raise ValueError("Invalid console entry")
        if output is not None:
            output.mkdir(parents=True, exist_ok=False)
            (output / "assets").mkdir()
            for name, content in files.items():
                (output / name).write_bytes(content)
            (output / "manifest.json").write_bytes(source.read("manifest.json"))
        print("Embedded console", manifest["version"], sha256, len(files), "files")


if __name__ == "__main__":
    unpack(Path(sys.argv[1]), sys.argv[2], None if sys.argv[3] == "--check" else Path(sys.argv[3]))
