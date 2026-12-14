"""Exercise solve, acceptance, planning and retirement using synthetic one-chunk captures."""

import itertools
import json
import shutil
import sys
from pathlib import Path

from fixture_publication import private_site

from fixture import (
    accept_fixture,
    assert_stale_plan,
    canonical,
    crossing_world,
    run,
    sha,
    solved_payload,
)

AIR = {"block": "minecraft:air", "properties": {}}
DIRT = {"block": "minecraft:dirt", "properties": {}}
GRASS = {"block": "minecraft:grass_block", "properties": {"snowy": "true"}}
SAND = {"block": "minecraft:sand", "properties": {}}
SOURCE = {"block": "minecraft:water", "properties": {"level": "0"}}
FLOWING = {"block": "minecraft:water", "properties": {"level": "1"}}

CHANNEL = {(x, y, z) for x in (4, 5) for y in (-62, -61) for z in range(4, 8)}
SOLUTION = Path("data/solved/grade.solved")
GROUND = Path("data/stores/earthworks/grade/ground.aeground")


def save_capture(directory, value):
    encoded = canonical(value)
    digest = sha(encoded)
    (directory / (digest + ".json")).write_bytes(encoded)
    return digest


class Basin:
    """All changes here replace local capture files or edit a private design. No server is used."""

    def __init__(self, ae, site):
        self.ae = ae
        self.site = site
        shutil.rmtree(site / "data")
        (site / "site.ae").write_text(
            'site basin_fixture { language = 1 uses = ["earthworks"]'
            ' dimension = "minecraft:overworld" bounds = { min = [0,-64,0] max = [15,8,15] } }\n'
        )
        _, registry_id, _, seed = crossing_world(site)
        registries = site / ".ae/registry"
        registry = json.loads((registries / (registry_id + ".json")).read_bytes())
        blocks = registry["blocks"]
        blocks["minecraft:clay"] = blocks["minecraft:dirt"]
        blocks["minecraft:grass_block"] = {
            **blocks["minecraft:dirt"],
            "states": {"default": {"snowy": "false"}, "properties": {"snowy": ["false", "true"]}},
        }
        self.registry = save_capture(registries, registry)
        self.snapshots = site / ".ae/snapshots"
        self.seed = json.loads((self.snapshots / (seed + ".json")).read_bytes())
        (self.chunk,) = self.seed["chunks"]
        runs = self.chunk["runs"]
        self.originals = [
            self.chunk["palette"][index]
            for index, count in zip(runs[::2], runs[1::2], strict=True)
            for _ in range(count)
        ]

    def design(self, shore=None):
        fit = ""
        water = ""
        if shore is not None:
            fit = " fits = [basin]"
            water = (
                "water_body basin { shape = channel points = [[5,0,4],[5,0,7]] width = 2"
                f' level = -61 depth = 2 shore = "minecraft:{shore}" }}\n'
            )
        (self.site / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [1,-64,1] max = [10,-52,10] } }]"
            f" cut_slope = 3 fill_slope = 3 replant = none{fit} }}\n{water}"
        )

    def capture(self, changes):
        """Model a later survey by replacing the specified states in a copy of the seed chunk."""
        states = self.originals.copy()
        for (x, y, z), state in changes.items():
            height = y - self.seed["min_y"]
            assert 0 <= x < 16 and 0 <= z < 16 and 0 <= height < self.seed["height"]
            states[height * 256 + z * 16 + x] = state

        palette, runs = [], []
        for state, cells in itertools.groupby(states):
            if state not in palette:
                palette.append(state)
            runs.extend((palette.index(state), sum(1 for _ in cells)))
        chunk = {**self.chunk, "palette": palette, "runs": runs}
        snapshot = save_capture(self.snapshots, {**self.seed, "chunks": [chunk]})
        return "--registry", self.registry, "--snapshot", snapshot

    def solve(self, inputs, expect=0):
        args = ("solve", "grade", "--component", "earthworks", "--solver", "earthwork")
        return run(self.ae, self.site, *args, *inputs, expect=expect)[-1]["result"]

    def accept(self, inputs):
        accept_fixture(self.site, self.solve(inputs), "grade", "solved", "earthworks")

    def verify_repeated_solve(self, inputs):
        repeated = self.solve(inputs)
        assert repeated["outcome"] == "done", repeated
        proposal = self.site / ".ae/jobs" / repeated["job"]
        assert (proposal / "solution").read_bytes() == (self.site / SOLUTION).read_bytes()
        assert (proposal / "store/grade/ground.aeground").read_bytes() == (
            self.site / GROUND
        ).read_bytes()

    def plan(self, inputs):
        event = run(self.ae, self.site, "plan", *inputs)[-1]
        plan = self.site / event["path"]
        assert not json.loads((plan / "manifest.json").read_bytes())["blocking"], event
        return {
            tuple(cell["at"]): cell["to"]
            for page in (plan / "cells").glob("*.json")
            for cell in json.loads(page.read_bytes())
            if cell["kind"] == "write"
        }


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

    restored = basin.capture(present | retired)
    basin.accept(restored)
    assert solved_payload(basin.site, "grade", "solved").startswith(b"AEWS\3")
    assert basin.plan(restored) == {}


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


def verify(runtime, target):
    for check in (verify_retirement, verify_containment):
        with private_site(target) as site:
            check(Basin(runtime / "ae", site.resolve(strict=True)))


if __name__ == "__main__":
    verify(*map(Path, sys.argv[1:]))
