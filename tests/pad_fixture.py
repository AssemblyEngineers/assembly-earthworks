"""Compare the pad picker with the offline solver in one JUnit-owned test site."""

import json
import shutil
import sys
from pathlib import Path

from fixture_acceptance import accept_fixture
from fixture_capture import AIR, changed_capture, save_capture, world
from fixture_publication import private_site
from fixture_runtime import ROOT
from fixture_session import presentation_replies

from fixture import run


def prepare(site, terrain="flat"):
    with private_site(ROOT / "build/fixture") as seed:
        shutil.copyfile(seed / "ae.lock", site / "ae.lock")
        shutil.copytree(seed / ".ae/components", site / ".ae/components")
    edge, top = (111, 24) if terrain == "wide_step" else (15, 12)
    (site / "site.ae").write_text(
        'site pad_fixture { language = 1 uses = ["earthworks"]'
        ' dimension = "minecraft:overworld" bounds = { min = [0,-64,0]'
        f' max = [{edge},{top},{edge}] }} }}\n'
    )


def settings(ae, site):
    replies, group = presentation_replies(ae, site, [("grade.ae", 0)])
    members = {field["name"]: field for field in replies["earthwork"]["members"]}
    for name in ("cut_slope", "fill_slope", "bench_every", "bench_width"):
        field = members[name]
        value = field.get("value")
        print(f"{name}={field['inheritedValue'] if value is None else value}")
    for field in group["members"]:
        if field["name"] in ("shore_hold", "shore_blend"):
            print(f"{field['name']}={field['effectiveValue']}")


def ground(site, terrain):
    if terrain in ("flat", "bare_stone"):
        registry, snapshot = world(site, "stone", ground_y=5, soil_depth=2)
        if terrain == "bare_stone":
            stone = {"block": "minecraft:stone", "properties": {}}
            soil = {(x, y, z): stone for x in range(16) for z in range(16) for y in (4, 5)}
            snapshot = changed_capture(site, snapshot, soil)
        return registry, snapshot
    registry, snapshot = world(site, "stone", ground_y=6, soil_depth=2)
    if terrain == "wide_step":
        return registry, tile_wide_survey(site, snapshot)
    removed = {(5, 6, 5): AIR}
    if terrain == "recess":
        removed[(5, 5, 5)] = AIR
    elif terrain != "step":
        raise ValueError(f"Unknown terrain {terrain}")
    return registry, changed_capture(site, snapshot, removed)


def tile_wide_survey(site, snapshot):
    """Cover the 100-by-100 work area with a step at X49, Z50."""
    directory = site / ".ae/snapshots"
    stepped = changed_capture(site, snapshot, {(1, 6, 2): AIR})
    flat = json.loads((directory / f"{snapshot}.json").read_bytes())
    regular_chunk, = flat["chunks"]
    stepped_chunk, = json.loads((directory / f"{stepped}.json").read_bytes())["chunks"]
    flat["box"]["count_x"] = flat["box"]["count_z"] = 7
    flat["chunks"] = [
        dict(stepped_chunk if (cx, cz) == (3, 3) else regular_chunk, chunk=[cx, cz])
        for cz in range(7)
        for cx in range(7)
    ]
    return save_capture(directory, flat)


def solve(ae, site, operation, terrain):
    if operation == "accept":
        prepare(site, terrain)
    registry, snapshot = ground(site, terrain)
    args = (
        "solve",
        "grade",
        "--component",
        "earthworks",
        "--solver",
        "earthwork",
        "--registry",
        registry,
        "--snapshot",
        snapshot,
    )
    result = run(ae, site, *args, expect=1 if operation == "stopped" else 0)[-1]["result"]
    if operation == "accept":
        accept_fixture(site, result, "grade", "solved", "earthworks")
    elif result["outcome"] != operation:
        raise AssertionError(result)
    elif operation == "stopped":
        for stop in result["report"]["stops"]:
            print(stop["reason"])


def main(operation, ae, terrain="flat"):
    site = Path.cwd()
    if site.parent != (ROOT / "build").resolve() or not site.name.startswith("pad-picker-"):
        raise ValueError("Expected the disposable pad picker test directory")
    if operation == "settings":
        settings(ae, site)
    elif operation in ("accept", "done", "stopped"):
        solve(ae, site, operation, terrain)
    else:
        raise ValueError(f"Unknown operation {operation}")


if __name__ == "__main__":
    main(*sys.argv[1:])
