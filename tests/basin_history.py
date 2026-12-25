"""Exercise solve, acceptance, planning and retirement using synthetic one-chunk captures."""

import json
import shutil
import sys
from pathlib import Path

from fixture_capture import (
    AIR,
    changed_capture,
    crossing_world,
    planned_changes,
    replaced_states,
    save_capture,
)
from fixture_java import light_runtime
from fixture_publication import private_site

from fixture import (
    CROSSING_COLUMNS,
    OPENING_FROM,
    OPENING_TO,
    accept_fixture,
    assert_stale_plan,
    run,
    solved_payload,
)

DIRT = {"block": "minecraft:dirt", "properties": {}}
GRASS = {"block": "minecraft:grass_block", "properties": {"snowy": "true"}}
SAND = {"block": "minecraft:sand", "properties": {}}
SOURCE = {"block": "minecraft:water", "properties": {"level": "0"}}
FLOWING = {"block": "minecraft:water", "properties": {"level": "1"}}
BRICKS = {"block": "minecraft:bricks", "properties": {}}
STONE = {"block": "minecraft:stone", "properties": {}}

CHANNEL = {(x, y, z) for x in (4, 5) for y in (-62, -61) for z in range(4, 8)}
SOLUTION = Path("data/solved/grade.solved")
GROUND = Path("data/stores/earthworks/grade/ground.aeground")


class Basin:
    """All changes here replace local capture files or edit a private design. No server is used."""

    def __init__(self, ae, site, road_jar=None, *, opening_from=OPENING_FROM):
        self.ae = ae
        self.site = site
        shutil.rmtree(site / "data")
        components = ["earthworks"] if road_jar is None else ["earthworks", "roadfixture"]
        (site / "site.ae").write_text(
            f"site basin_fixture {{ language = 1 uses = {json.dumps(components)}"
            ' dimension = "minecraft:overworld" bounds = { min = [0,-64,0] max = [15,8,15] } }\n'
        )
        _, registry_id, _, seed = crossing_world(site)
        registries = site / ".ae/registry"
        registry = json.loads((registries / (registry_id + ".json")).read_bytes())
        blocks = registry["blocks"]
        blocks["minecraft:clay"] = blocks["minecraft:dirt"]
        blocks["minecraft:bricks"] = blocks["minecraft:stone"]
        blocks["minecraft:grass_block"] = {
            **blocks["minecraft:dirt"],
            "states": {"default": {"snowy": "false"}, "properties": {"snowy": ["false", "true"]}},
        }
        self.registry = save_capture(registries, registry)
        self.seed = seed
        if road_jar is not None:
            self.accept_road(road_jar, opening_from)

    def accept_road(self, road_jar, opening_from):
        run(self.ae, self.site, "component", "add", "--file", str(road_jar))
        # The road is solved by name, so no unsolved earthwork may wait beside it.
        (self.site / "grade.ae").unlink()
        stations = [[x, -58, z] for x in range(2, 8) for z in (5, 6)]
        openings = [[x, opening_from, z] for x, z in CROSSING_COLUMNS]
        (self.site / "road.ae").write_text(
            f"fixture_road road {{ stations = {stations} openings = {openings} opening_to = {OPENING_TO} }}\n"
        )
        road = run(
            self.ae, self.site, "solve", "road", "--component", "roadfixture", "--solver", "stations",
            *self.capture({}),
        )[-1]["result"]
        assert road["outcome"] == "done", road
        accept_fixture(self.site, road, "road", "formation", "roadfixture")

    def design(self, shore=None, *, level=-61, depth=2, road=False, keep=None):
        fits = ["road"] if road else []
        water = ""
        if shore is not None:
            fits.append("basin")
            water = (
                "water_body basin { shape = channel points = [[5,0,4],[5,0,7]] width = 2"
                f' level = {level} depth = {depth} shore = "minecraft:{shore}" }}\n'
            )
        fit = f" fits = [{', '.join(fits)}]" if fits else ""
        protect = ""
        if keep is not None:
            corner = list(keep)
            protect = f" keep = [{{ box = {{ min = {corner} max = {corner} }} }}]"
        (self.site / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [1,-64,1] max = [10,-52,10] } }]"
            f" cut_slope = 3 fill_slope = 3 replant = none{fit}{protect} }}\n{water}"
        )

    def capture(self, changes):
        snapshot = changed_capture(self.site, self.seed, changes)
        return "--registry", self.registry, "--snapshot", snapshot

    def solve(self, inputs, expect=0):
        args = ("solve", "grade", "--component", "earthworks", "--solver", "earthwork")
        return run(self.ae, self.site, *args, *inputs, expect=expect)[-1]["result"]

    def accept(self, inputs):
        proposal = self.solve(inputs)
        assert proposal["outcome"] == "done", proposal
        accept_fixture(self.site, proposal, "grade", "solved", "earthworks")

    def verify_repeated_solve(self, inputs):
        repeated = self.solve(inputs)
        assert repeated["outcome"] == "done", repeated
        proposal = self.site / ".ae/jobs" / repeated["job"]
        assert (proposal / "solution").read_bytes() == (self.site / SOLUTION).read_bytes()
        assert (proposal / "store/grade/ground.aeground").read_bytes() == (
            self.site / GROUND
        ).read_bytes()

    def plan(self, inputs):
        return planned_changes(self.plan_directory(inputs))

    def plan_directory(self, inputs):
        event = run(self.ae, self.site, "plan", *inputs)[-1]
        plan = self.site / event["path"]
        assert not json.loads((plan / "manifest.json").read_bytes())["blocking"], event
        return plan


def verify_retirement(basin):
    # The original property must survive two changes of material and the removal of the channel.
    original = {(x, -61, z): GRASS for x in range(16) for z in range(16)}
    initial = basin.capture(original)
    basin.design("clay")
    basin.accept(initial)
    clay = basin.plan(initial)
    assert {at for at, state in clay.items() if state == SOURCE} == CHANNEL

    clay_capture = basin.capture(original | clay)
    basin.design("stone")
    basin.accept(clay_capture)
    basin.verify_repeated_solve(clay_capture)
    present = original | clay | basin.plan(clay_capture)
    stone_capture = basin.capture(present)

    basin.design()
    first = min(CHANNEL)
    flowing = basin.capture(present | {first: FLOWING})
    stop = basin.solve(flowing, expect=1)["report"]["stops"][0]
    assert "level=1" in stop["reason"] and stop["box"]["min"] == list(first), stop

    basin.accept(stone_capture)
    retired = basin.plan(stone_capture)
    for cell in CHANNEL:
        assert retired[cell] == (GRASS if cell[1] == -61 else DIRT), (cell, retired[cell])
    assert solved_payload(basin.site, "grade", "solved").startswith(b"AEWS\5")
    assert (basin.site / GROUND).read_bytes().startswith(b"AEGS\5")
    basin.verify_repeated_solve(stone_capture)
    assert basin.plan(stone_capture) == retired
    assert_stale_plan(basin.ae, basin.site, flowing)
    assert_stale_plan(basin.ae, basin.site, basin.capture(present | {first: DIRT}))

    restored_states = present | retired
    restored = basin.capture(restored_states)
    basin.design(keep=first)
    (stop,) = basin.solve(stone_capture, expect=1)["report"]["stops"]
    assert "Keep area" in stop["reason"] and stop["box"]["min"] == list(first), stop
    basin.accept(restored)
    assert solved_payload(basin.site, "grade", "solved").startswith(b"AEWS\3")
    assert basin.plan(restored) == {}

    basin.design()
    changed = basin.capture(restored_states | {first: {"block": "minecraft:stone", "properties": {}}})
    basin.accept(changed)
    assert basin.plan(changed) == {}
    basin.design(keep=first)
    edited = basin.capture(restored_states | {first: BRICKS})
    basin.accept(edited)
    assert basin.plan(edited) == {}


def verify_lowering_level(basin):
    basin.design("clay")
    initial = basin.capture({})
    basin.accept(initial)
    present = basin.plan(initial)
    captured = basin.capture(present)

    upper = {cell for cell in CHANNEL if cell[1] == -61}
    basin.design("clay", level=-62, depth=1)
    verify_former_source_refusal(basin, present, min(upper))
    basin.accept(captured)
    assert solved_payload(basin.site, "grade", "solved").startswith(b"AEWS\6")
    basin.verify_repeated_solve(captured)
    writes = basin.plan(captured)
    uncleared = {cell for cell in upper if writes.get(cell) != AIR}
    assert not uncleared, sorted(uncleared)
    final = present | writes
    assert {cell for cell, state in final.items() if state == SOURCE} == CHANNEL - upper

    assert_stale_plan(basin.ae, basin.site, basin.capture(present | {min(upper): FLOWING}))
    applied = basin.capture(final)
    basin.accept(applied)
    assert upper.isdisjoint(basin.plan(applied))


def verify_removing_channel_at_opening(basin):
    original = {(x, -61, z): GRASS for x in range(16) for z in range(16)}
    initial = basin.capture(original)
    basin.design("clay", road=True)
    basin.accept(initial)
    present = original | basin.plan(initial)
    assert {cell for cell, state in present.items() if state == SOURCE} == CHANNEL
    captured = basin.capture(present)

    opening = {(x, y, z) for x, z in CROSSING_COLUMNS for y in range(OPENING_FROM, OPENING_TO + 1)}
    upper = {cell for cell in CHANNEL & opening if cell[1] == -61}
    basin.design(road=True)
    verify_former_source_refusal(basin, present, min(upper))
    basin.accept(captured)
    basin.verify_repeated_solve(captured)
    writes = basin.plan(captured)
    uncleared = {cell for cell in CHANNEL & opening if writes.get(cell) != AIR}
    assert not uncleared, sorted(uncleared)
    final = present | writes
    assert not {cell for cell in opening if final.get(cell, AIR) != AIR}
    assert {cell: final[cell] for cell in CHANNEL - opening} == {
        cell: GRASS if cell[1] == -61 else DIRT for cell in CHANNEL - opening
    }

    applied = basin.capture(final)
    basin.accept(applied)
    assert opening.isdisjoint(basin.plan(applied))


def verify_former_source_refusal(basin, present, cell):
    assert present[cell] == SOURCE
    flowing = basin.capture(present | {cell: FLOWING})
    result = basin.solve(flowing, expect=1)
    assert result["outcome"] == "stopped" and not result["files"], result
    (stop,) = result["report"]["stops"]
    assert "level=1" in stop["reason"] and stop["box"]["min"] == list(cell), stop


def verify_opening_through_clay(basin):
    """An opening takes the earthwork's own clay, and only what history knows in its cell.

    Rolling back needs a server, so writing the plan's recorded states back stands in for it.
    """
    initial = basin.capture({})
    basin.design("clay")
    basin.accept(initial)
    present = basin.plan(initial)
    bed = min((x, -63, z) for x, z in CROSSING_COLUMNS)
    assert present[bed]["block"] == "minecraft:clay"

    # Stone is natural ground, but the earthwork did not put it in this cell.
    basin.design(road=True)
    result = basin.solve(basin.capture(present | {bed: STONE}), expect=1)
    assert result["outcome"] == "stopped" and not result["files"], result
    (stop,) = result["report"]["stops"]
    assert stop["reason"].startswith("This block changed since"), stop
    assert "captured minecraft:stone" in stop["reason"], stop
    assert stop["box"]["min"] == list(bed), stop

    captured = basin.capture(present)
    basin.accept(captured)
    plan = basin.plan_directory(captured)
    writes = planned_changes(plan)
    opening = {(x, y, z) for x, z in CROSSING_COLUMNS for y in range(-63, OPENING_TO + 1)}
    assert writes[bed] == AIR
    assert not {cell for cell in opening if (present | writes).get(cell, AIR) != AIR}

    snapshot = captured[-1]
    opened = changed_capture(basin.site, snapshot, writes)
    assert changed_capture(basin.site, opened, replaced_states(plan)) == snapshot


def verify_containment(basin):
    bank = (3, -61, 4)
    bank_backing = (3, -64, 4)
    bed_backing = (4, -64, 4)
    lining = {(3, y, 4): SAND for y in range(-63, -60)}
    initial = basin.capture(lining)
    basin.design("sand")
    basin.accept(initial)
    baseline = basin.plan(initial)
    assert {at for at, state in baseline.items() if state == SOURCE} == CHANNEL

    # These cells have no writes. They still have to support the water when the plan is made.
    for cell in (bank, bank_backing, bed_backing):
        assert cell not in baseline, cell
        assert_stale_plan(basin.ae, basin.site, basin.capture(lining | {cell: AIR}))

    damaged = basin.capture(lining | {bed_backing: AIR})
    with_history = basin.solve(damaged, expect=1)
    (basin.site / SOLUTION).unlink()
    (basin.site / GROUND).unlink()
    fresh = basin.solve(damaged, expect=1)
    (stop,) = fresh["report"]["stops"]
    assert stop["box"]["min"] == list(bed_backing) and "gap underneath" in stop["reason"], stop
    assert with_history["report"]["stops"] == [stop], with_history


def verify(runtime, target, road_jar):
    for check in (verify_lowering_level, verify_retirement, verify_containment):
        with private_site(target) as site:
            check(Basin(runtime / "ae", site.resolve(strict=True)))
    with private_site(target) as site:
        verify_removing_channel_at_opening(Basin(runtime / "ae", site.resolve(strict=True), road_jar))
    with private_site(target) as site:
        verify_opening_through_clay(
            Basin(runtime / "ae", site.resolve(strict=True), road_jar, opening_from=-63)
        )


if __name__ == "__main__":
    runtime, *files = map(Path, sys.argv[1:])
    with light_runtime(runtime) as light:
        verify(light, *files)
