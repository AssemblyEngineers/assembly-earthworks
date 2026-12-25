"""Check dry excavation and stale plan evidence with local synthetic captures."""

import json
import shutil
import sys
from pathlib import Path

from fixture import accept_fixture, assert_stale_plan, run, solve_example, solved_payload
from fixture_capture import PLANE, save_capture, world
from fixture_java import light_runtime
from fixture_publication import private_site

GRADE_SOLVE = ("solve", "grade", "--component", "earthworks", "--solver", "earthwork")


def add_source(site, inputs, face):
    """Replace only the face being tested and retain the same registry and biome evidence."""
    snapshots = site / ".ae/snapshots"
    snapshot = json.loads((snapshots / (inputs[-1] + ".json")).read_bytes())
    (chunk,) = snapshot["chunks"]
    x, y, z = face
    offset = (y - snapshot["min_y"]) * PLANE + z * 16 + x
    runs = chunk["runs"]
    for index in range(0, len(runs), 2):
        block, count = runs[index : index + 2]
        if offset < count:
            break
        offset -= count
    else:
        raise AssertionError(face)

    palette = chunk["palette"]
    source = len(palette)
    palette.append({"block": "minecraft:water", "properties": {"level": "0"}})
    replacement = [(block, offset), (source, 1), (block, count - offset - 1)]
    runs[index : index + 2] = [value for run in replacement if run[1] for value in run]
    first_use = dict.fromkeys(runs[::2])
    remap = {old: new for new, old in enumerate(first_use)}
    chunk["palette"] = [palette[index] for index in first_use]
    runs[::2] = [remap[index] for index in runs[::2]]
    return (*inputs[:-1], save_capture(snapshots, snapshot))


def write_opening(ae, site, inputs, road_jar):
    run(ae, site, "component", "add", "--file", str(road_jar))
    stations = [[x, -58, 5] for x in (4, 5, 6)]
    (site / "road.ae").write_text(
        f"fixture_road road {{ stations = {stations} openings = [[5,-63,5]] opening_to = -62 }}\n"
    )
    formation = run(
        ae, site, "solve", "road", "--component", "roadfixture", "--solver", "stations", *inputs
    )[-1]["result"]
    accept_fixture(site, formation, "road", "formation", "roadfixture")


def assert_solve_stop(ae, site, inputs, cell, reason):
    event = run(ae, site, *GRADE_SOLVE, *inputs, expect=1)[-1]
    refused = event["result"]
    assert refused is not None and refused["outcome"] == "stopped", event
    assert refused["edit"] is None and not refused["files"], refused
    (stop,) = refused["report"]["stops"]
    assert stop["box"] == {"min": list(cell), "max": list(cell)}, stop
    assert reason in stop["reason"], stop


def verify_excavation(ae, site, road_jar=None):
    shutil.rmtree(site / "data")
    uses = '["earthworks", "roadfixture"]' if road_jar else '["earthworks"]'
    (site / "site.ae").write_text(
        f"site wet_contact {{ language = 1 uses = {uses}"
        ' dimension = "minecraft:overworld" bounds = { min = [0,-64,0] max = [15,8,15] } }\n'
    )
    registry, snapshot = world(site, "stone", soil_depth=2, water=True)
    dry = ("--registry", registry, "--snapshot", snapshot)
    if road_jar:
        # The road is solved by name, so no unsolved earthwork may wait beside it.
        (site / "grade.ae").unlink()
        write_opening(ae, site, dry, road_jar)
        design, excavation, face, operation = "fits = [road]", (5, -63, 5), (6, -63, 5), "opening"
    else:
        design = "pads = [{ box = { min = [5,-64,5] max = [5,-52,5] } level = -62 }]"
        excavation, face, operation = (5, -61, 5), (5, -60, 5), "cut"
    (site / "grade.ae").write_text(
        "earthwork grade { areas = [{ box = { min = [1,-64,1] max = [10,-52,10] } }]"
        f" cut_slope = 3 fill_slope = 3 shoreline = change replant = none {design} }}\n"
    )

    accept_fixture(site, solve_example(ae, site, dry), "grade", "solved", "earthworks")
    first = solved_payload(site, "grade", "solved")
    accept_fixture(site, solve_example(ae, site, dry), "grade", "solved", "earthworks")
    assert solved_payload(site, "grade", "solved") == first, "the repeated dry solve changed terrain"
    planned = run(ae, site, "plan", *dry)[-1]
    assert planned["event"] == "finished", planned
    manifest = site / planned["path"] / "manifest.json"
    assert not json.loads(manifest.read_bytes())["blocking"], planned
    changes = {
        tuple(cell["at"]): cell["kind"]
        for page in (manifest.parent / "cells").glob("*.json")
        for cell in json.loads(page.read_bytes())
        if cell["kind"] in {"write", "clear"}
    }
    assert changes.get(excavation) == "clear", changes
    assert face not in changes, changes

    wet = add_source(site, dry, face)
    assert_stale_plan(ae, site, wet)
    if not road_jar:
        # The Engine checks support before the terrain replay. A source on solid ground beside
        # the cut reaches the wet-contact check, which also protects the other five faces.
        assert_solve_stop(ae, site, wet, face, "leave minecraft:water without support")
        wet = add_source(site, dry, (6, -61, 5))
    assert_solve_stop(ae, site, wet, excavation, f"The {operation} touches water")
    print(f"{operation}: dry excavation plans, changed face needs a solve, wet solve refuses")


def verify(runtime, target, road_jar):
    for road in (None, road_jar.resolve(strict=True)):
        with private_site(target) as site:
            verify_excavation(runtime / "ae", site, road)


if __name__ == "__main__":
    runtime, *files = map(Path, sys.argv[1:])
    with light_runtime(runtime) as light:
        verify(light, *files)
