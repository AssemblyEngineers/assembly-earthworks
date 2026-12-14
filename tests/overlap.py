"""Check cell composition of frozen solutions independently of solve-time area ownership."""

import json
from pathlib import Path
import struct
import sys
import zlib
from fixture import restore_golden_design, run, selectors
from fixture_publication import private_site


def probe(runtime, fixture):
    with private_site(fixture) as site:
        restore_golden_design(site)
        design = (site / "grade.ae").read_text()
        own = design[: design.index("\nlandform")]
        (site / "other.ae").write_text(own.replace("earthwork grade {", "earthwork other {"))
        original = (site / "data/solved/grade.solved").read_bytes()
        other = site / "data/solved/other.solved"
        other.write_bytes(original)
        args = ("plan", *selectors(site, "bedrock"))
        same = run(runtime / "ae", site, *args)[-1]
        path = site / same["path"]
        assert not json.loads((path / "manifest.json").read_bytes())["blocking"], same
        rows = [c for p in (path / "cells").glob("*.json") for c in json.loads(p.read_bytes())]
        assert (
            len(rows) == 2
            and next(c for c in rows if c["kind"] == "write")["owner"]["element"] == "grade"
        )
        offset = 13 + struct.unpack(">i", original[9:13])[0]
        payload = original[offset:-4].replace(b"\x0eminecraft:dirt", b"\x11minecraft:bedrock")
        assert payload != original[offset:-4]
        other.write_bytes(original[:offset] + payload + struct.pack(">I", zlib.crc32(payload)))
        different = run(runtime / "ae", site, *args)[-1]
        assert json.loads((site / different["path"] / "manifest.json").read_bytes())["blocking"], (
            different
        )
        assert any("conflict" in json.dumps(f).lower() for f in different["findings"]), different
        print(
            json.dumps(
                {"identical": same["findings"], "different": different["findings"]}, sort_keys=True
            )
        )


if __name__ == "__main__":
    probe(*map(Path, sys.argv[1:]))
