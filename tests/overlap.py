"""Check frozen composition and the solve dependencies between neighboring work areas."""

import json
from pathlib import Path
import struct
import sys
import zlib
from fixture import (
    assert_stale_plan, bind, golden, restore_golden_design, run, selectors, write_recorded,
)
from fixture_acceptance import accept_fixture
from fixture_java import light_runtime
from fixture_publication import private_site
from fixture_runtime import sha
from fixture_world import assembly, full


def probe_old_inputs(ae, fixture):
    with private_site(fixture) as site:
        restore_golden_design(site)
        inputs = selectors(site, "bedrock")
        stored = assembly(site) / "data/solved/grade.solved"
        legacy = golden(record_defaults=False)
        write_recorded(site, stored, legacy)

        assert_stale_plan(ae, site, inputs)

        assert stored.read_bytes() == legacy


def probe_composition(ae, fixture):
    with private_site(fixture) as site:
        restore_golden_design(site)
        design = (assembly(site) / "grade.ae").read_text()
        own = design[: design.index("\nlandform")]
        (assembly(site) / "other.ae").write_text(own.replace("earthwork grade {", "earthwork other {"))
        original = (assembly(site) / "data/solved/grade.solved").read_bytes()
        other = assembly(site) / "data/solved/other.solved"

        def save_other(solution):
            other.write_bytes(solution)
            entry = {"bindings": [[full("other"), "solved"]], "file": "sha256:" + sha(solution)}
            bind(site, {"data/solved/other.solved": entry})

        save_other(original)
        args = ("plan", *selectors(site, "bedrock"))
        same = run(ae, site, *args)[-1]
        path = site / same["path"]
        assert not json.loads((path / "manifest.json").read_bytes())["blocking"], same
        rows = [c for p in (path / "cells").glob("*.json") for c in json.loads(p.read_bytes())]
        assert (
            len(rows) == 2
            and next(c for c in rows if c["kind"] == "write")["owner"]["element"] == full("grade")
        )
        offset = 13 + struct.unpack(">i", original[9:13])[0]
        payload = original[offset:-4].replace(b"\x0eminecraft:dirt", b"\x11minecraft:bedrock")
        assert payload != original[offset:-4]
        save_other(original[:offset] + payload + struct.pack(">I", zlib.crc32(payload)))
        different = run(ae, site, *args)[-1]
        assert json.loads((site / different["path"] / "manifest.json").read_bytes())["blocking"], (
            different
        )
        assert any("conflict" in json.dumps(f).lower() for f in different["findings"]), different
        print(
            json.dumps(
                {"identical": same["findings"], "different": different["findings"]}, sort_keys=True
            )
        )


def peer_design(x):
    return (
        "earthwork peer {\n"
        f"  areas = [{{ box = {{ min = [{x}, -64, 10] max = [14, -56, 12] }} }}]\n"
        "  pads = [{ box = { min = [13, -64, 11] max = [13, -56, 11] } level = -60 }]\n"
        "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n"
        "}\n"
    )


def accepted_pair(site, element):
    return (
        (assembly(site) / f"data/solved/{element}.solved").read_bytes(),
        (assembly(site) / f"data/stores/earthworks/{element}/ground.aeground").read_bytes(),
    )


def probe_moving_peer(ae, fixture):
    """An accepted neighbor can move up to the work boundary before making either solve stale."""
    with private_site(fixture) as site:
        inputs = selectors(site, "stone")
        solve = ("--component", "earthworks", "--solver", "earthwork", *inputs)
        grade = accepted_pair(site, "grade")
        neighbor = assembly(site) / "peer.ae"
        for x in (12, 11):
            neighbor.write_text(peer_design(x))
            offer = run(ae, site, "solve", "peer", *solve)[-1]["result"]
            accept_fixture(site, offer, "peer", "solved", "earthworks")
            planned = run(ae, site, "plan", *inputs)[-1]
            assert planned["event"] == "finished" and not planned["findings"], planned
            assert accepted_pair(site, "grade") == grade

        peer = accepted_pair(site, "peer")
        neighbor.write_text(peer_design(10))
        assert_stale_plan(ae, site, inputs)
        # Grade is solved by name while the peer is stale too, and its solve finds the column.
        result = run(ae, site, "solve", "grade", *solve, expect=1)[-1]["result"]
        assert_shared_column_stop(result)
        assert accepted_pair(site, "grade") == grade
        assert accepted_pair(site, "peer") == peer
        print("Accepted adjacent areas stayed current until they shared a column")


def assert_shared_column_stop(result):
    assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], result
    (stop,) = result["report"]["stops"]
    assert "peer.areas[0].box" in stop["reason"], stop
    assert stop["box"] == {"min": [10, -64, 10], "max": [10, -56, 10]}, stop


def probe_new_peer(ae, fixture):
    """An unaccepted neighbor lets the solver report the shared column directly.

    The stale set holds both earthworks and stops at the first.
    """
    with private_site(fixture) as site:
        inputs = selectors(site, "stone")
        grade = accepted_pair(site, "grade")
        (assembly(site) / "peer.ae").write_text(peer_design(10))

        assert_stale_plan(ae, site, inputs)
        result = run(ae, site, "solve", "--stale", *inputs, expect=1)[-1]["result"]

        assert_shared_column_stop(result)
        assert accepted_pair(site, "grade") == grade
        assert not (assembly(site) / "data/solved/peer.solved").exists()
        assert not (assembly(site) / "data/stores/earthworks/peer").exists()
        print("A new peer stopped the solve at its shared column")


if __name__ == "__main__":
    runtime, fixture = map(Path, sys.argv[1:])
    with light_runtime(runtime) as light:
        ae = light / "ae"
        probe_old_inputs(ae, fixture)
        probe_composition(ae, fixture)
        probe_moving_peer(ae, fixture)
        probe_new_peer(ae, fixture)
