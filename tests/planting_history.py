"""Replay and retire an Earthworks planting using actual offline plan states."""

import argparse
import hashlib
import itertools
import json
import shutil
import tempfile
from pathlib import Path

from fixture import (
    DIRT,
    GRASS_PLANT,
    PLANT_FAMILY,
    POPPY,
    RAISED_ROAD,
    TALL_GRASS,
    TALL_PLANT_FAMILY,
    accept_fixture,
    assert_stale_plan,
    road_site,
    run,
    solved_payload,
)
from fixture_capture import (
    changed_capture,
    family,
    planned_changes,
    replaced_states,
    save_capture,
    water_blocks,
    world,
)
from fixture_java import light_runtime
from fixture_publication import private_site
from fixture_world import assembly, within
from fixture_world import state as world_state


def state(block, **properties):
    return {"block": block, "properties": properties}


def leaf(distance, **properties):
    return state(
        OAK_LEAVES,
        **({"distance": str(distance), "persistent": "false", "waterlogged": "false"} | properties),
    )


AIR = state("minecraft:air")
STONE = state("minecraft:stone")
GRASS = state("minecraft:grass_block", snowy="true")
SOURCE = state("minecraft:water", level="0")
OAK_LOG = "minecraft:oak_log"
BIRCH_LOG = "minecraft:birch_log"
OAK_LEAVES = "minecraft:oak_leaves"
TRUNK = (5, -57, 5)
ORIGINAL_SURFACE = (5, -59, 5)
DONOR_TRUNK = (12, -58, 9)
GROUND = Path(within("data/stores/earthworks/grade/ground.aeground"))
LEGACY_GROUND = Path(__file__).with_name("store") / "planting-v4.hex"
CROWN = [(5 - distance, -56, 5) for distance in range(3)]
PLANTS = {
    **{(5, -57, z): state(OAK_LOG, axis="y") for z in (5, 6)},
    **{
        (x, y, z): leaf(distance)
        for distance, (x, y, _) in enumerate(CROWN, 1)
        for z in (5, 6)
    },
}

REPLAY = {"bare": (), "log": (TRUNK,), "leaf": (CROWN[0],), "normalized": PLANTS}
SAPLING = "minecraft:oak_sapling"
# A plant on every column of the plain, and whether an earthwork replants it.
OWN_PLANTS = {
    "own-grass": (GRASS_PLANT, True),
    "own-poppy": (POPPY, True),
    "own-tall-grass": ({"block": TALL_GRASS, "properties": {"half": "lower"}}, False),
    "own-sapling": ({"block": SAPLING, "properties": {"stage": "0"}}, False),
}
CASES = (
    *REPLAY, "retirement", "edits", "cut", "changed-donor", "registry-default",
    "lost-support", "guarded", "retained-log", "restored-leaf", *OWN_PLANTS,
)


class Grove:
    """An untouched donor tree and a one-block landform in a one-chunk site."""

    def __init__(self, ae, site, *, cut, water):
        self.ae = ae
        self.site = site
        self.shape = "valley" if cut else "ridge"
        self.trunk = ORIGINAL_SURFACE if cut else TRUNK
        self.plants = {(x, y - (2 if cut else 0), z): block for (x, y, z), block in PLANTS.items()}
        shutil.rmtree(assembly(site) / "data")
        registry_id, seed = world(site, "stone", ground_y=-59)
        registries = world_state(site) / "registry"
        registry = json.loads((registries / (registry_id + ".json")).read_bytes())
        for default, sturdy, properties in (
            (state(OAK_LOG, axis="y"), True, {"axis": ["x", "y", "z"]}),
            (state(BIRCH_LOG, axis="y"), True, {"axis": ["x", "y", "z"]}),
            (
                leaf(7),
                False,
                {
                    "distance": [str(value) for value in range(1, 8)],
                    "persistent": ["false", "true"],
                    "waterlogged": ["false", "true"],
                },
            ),
            (state(GRASS["block"], snowy="false"), True, {"snowy": ["false", "true"]}),
        ):
            registry["blocks"][default["block"]] = {
                **family(sturdy),
                "states": {"default": default["properties"], "properties": properties},
            }
        self.snapshots = world_state(site) / "snapshots"
        self.seed = json.loads((self.snapshots / (seed + ".json")).read_bytes())
        (self.chunk,) = self.seed["chunks"]
        if water:
            water_blocks(registry, self.chunk)
        self.registry = save_capture(registries, registry)
        runs = self.chunk["runs"]
        self.originals = [
            self.chunk["palette"][index]
            for index, count in zip(runs[::2], runs[1::2], strict=True)
            for _ in range(count)
        ]
        self.originals[self.index(ORIGINAL_SURFACE)] = GRASS
        self.originals[self.index(DONOR_TRUNK)] = state(OAK_LOG, axis="y")
        for distance in range(1, 4):
            x = 13 - distance
            self.originals[self.index((x, -57, 9))] = leaf(distance)
            if distance > 1:
                self.originals[self.index((x, -59, 9))] = STONE

    def design(self, plant, *, channel=None, clear_all=False):
        max_x = 8 if channel is None else 13
        grade = (
            f"earthwork grade {{ areas = [{{ box = {{ min = [1,-64,1] max = [{max_x},-52,8] }} }}]"
            " cut_slope = 1 fill_slope = 1"
        )
        if clear_all:
            grade += " clear = all"
        if plant:
            fits = "crest" if channel is None else "crest, basin"
            grade += (
                f" fits = [{fits}] replant = match"
                " replant_from = { min = [10,-59,9] max = [12,-57,9] } }\n"
                f"landform crest {{ shape = {self.shape} points = [[5,0,5],[5,0,6]] height = 1 width = 1 }}\n"
            )
        else:
            grade += " replant = none }\n"
        if channel is not None:
            level, depth = channel
            grade += (
                "water_body basin { shape = channel points = [[10,0,4],[10,0,6]] width = 2"
                f' level = {level} depth = {depth} shore = "minecraft:stone" }}\n'
            )
        (assembly(self.site) / "grade.ae").write_text(grade)

    def index(self, at):
        x, y, z = at
        elevation = y - self.seed["min_y"]
        assert 0 <= x < 16 and 0 <= z < 16 and 0 <= elevation < self.seed["height"]
        return elevation * 256 + z * 16 + x

    def capture(self, changes):
        states = self.originals.copy()
        for cell, replacement in changes.items():
            states[self.index(cell)] = replacement
        palette, runs = [], []
        for block, cells in itertools.groupby(states):
            if block not in palette:
                palette.append(block)
            runs.extend((palette.index(block), sum(1 for _ in cells)))
        chunk = {**self.chunk, "palette": palette, "runs": runs}
        snapshot = save_capture(self.snapshots, {**self.seed, "chunks": [chunk]})
        return "--registry", self.registry, "--snapshot", snapshot

    def log_default(self, block, axis):
        directory = world_state(self.site) / "registry"
        registry = json.loads((directory / (self.registry + ".json")).read_bytes())
        registry["blocks"][block]["states"]["default"]["axis"] = axis
        self.registry = save_capture(directory, registry)

    def solve(self, capture, expect=0):
        args = ("solve", "grade", "--component", "earthworks", "--solver", "earthwork")
        return run(self.ae, self.site, *args, *capture, expect=expect)[-1]["result"]

    def accept(self, capture):
        accept_fixture(self.site, self.solve(capture), "grade", "solved", "earthworks")

    def plan(self, capture):
        event = run(self.ae, self.site, "plan", *capture)[-1]
        plan = self.site / event["path"]
        assert not json.loads((plan / "manifest.json").read_bytes())["blocking"], event
        return planned_changes(plan)


def verify_replay(grove, plan, normalized_cells):
    bare = {
        cell: state(plan[cell]["block"])
        for cell in grove.plants
        if cell not in normalized_cells
    }
    inputs = grove.capture(plan | bare)
    accepted = solved_payload(grove.site, "grade", "solved")
    grove.accept(inputs)
    assert solved_payload(grove.site, "grade", "solved") == accepted
    if not bare:
        assert grove.plan(inputs) == {}, "re-solving should leave the planted tree in place"


def verify_legacy_replay(grove, plan, normalized_cells):
    """The ridge's bare v4 targets come from a solve that predates registry lookups."""
    legacy = bytes.fromhex(LEGACY_GROUND.read_text())
    payload = solved_payload(grove.site, "grade", "solved")
    assert legacy.startswith(b"AEGS\4") and legacy[5:37] == hashlib.sha256(payload).digest()
    (grove.site / GROUND).write_bytes(legacy)
    grove.log_default(OAK_LOG, "x")
    verify_refusal(grove, plan, TRUNK, state(OAK_LOG, axis="x"))
    grove.log_default(OAK_LOG, "y")
    verify_replay(grove, plan, normalized_cells)


def verify_retirement(grove, plan):
    grove.design(plant=False)
    capture = grove.capture(plan)
    grove.accept(capture)
    assert solved_payload(grove.site, "grade", "solved")[4] == 5
    retired = grove.plan(capture)
    assert retired == {cell: grove.originals[grove.index(cell)] for cell in plan}, retired
    assert retired[ORIGINAL_SURFACE] == GRASS, retired
    assert retired[grove.trunk] == (GRASS if grove.trunk == ORIGINAL_SURFACE else AIR), retired
    restored = grove.capture(plan | retired)
    grove.accept(restored)
    assert grove.plan(restored) == {}, "completed restoration should emit no writes"


def verify_independent_edits(grove, plan):
    for plant in (True, False):
        grove.design(plant)
        for cell, replacement in (
            (TRUNK, state(OAK_LOG, axis="x")),
            (CROWN[0], leaf(1, persistent="true")),
            (CROWN[0], leaf(1, waterlogged="true")),
            (CROWN[-1], leaf(2)),
            (CROWN[0], leaf(7)),
        ):
            verify_refusal(grove, plan, cell, replacement)


def verify_refusal(grove, plan, cell, replacement):
    stop = refused_solve(grove, grove.capture(plan | {cell: replacement}))
    assert "changed since accepted earthwork" in stop["reason"], stop
    assert stop["box"]["min"] == stop["box"]["max"] == list(cell), stop


def refused_solve(grove, inputs):
    saved = (
        assembly(grove.site) / "data/solved/grade.solved",
        grove.site / GROUND,
    )
    accepted = [path.read_bytes() for path in saved]
    result = grove.solve(inputs, expect=1)
    assert result["outcome"] == "stopped", result
    assert not result["edit"] and not result["files"], result
    (stop,) = result["report"]["stops"]
    assert [path.read_bytes() for path in saved] == accepted
    return stop


def verify_changed_donor(grove, plan, *, default_axis="y"):
    """Both replacement trunks support the existing crowns throughout the transition."""
    verify_replay(grove, plan, grove.plants)
    grove.log_default(BIRCH_LOG, default_axis)
    donor = {DONOR_TRUNK: state(BIRCH_LOG, axis="y")}
    inputs = grove.capture(plan | donor)

    grove.accept(inputs)
    accepted = solved_payload(grove.site, "grade", "solved")
    expected = dict.fromkeys(((5, -59, 5), (5, -59, 6)), state(BIRCH_LOG, axis=default_axis))
    replacements = grove.plan(inputs)
    assert replacements == expected, replacements
    grove.accept(inputs)
    assert solved_payload(grove.site, "grade", "solved") == accepted
    assert grove.plan(inputs) == replacements

    applied_states = plan | donor | replacements
    applied = grove.capture(applied_states)
    grove.accept(applied)
    assert solved_payload(grove.site, "grade", "solved") == accepted
    assert grove.plan(applied) == {}
    assert (grove.site / GROUND).read_bytes().startswith(b"AEGS\6")
    grove.log_default(BIRCH_LOG, "z")
    verify_refusal(grove, applied_states, grove.trunk, state(BIRCH_LOG, axis="z"))


def verify_lost_support(grove, plan):
    """Retiring both trunks would strand leaves added beyond the saved planting."""
    extensions = {(x, -58, 5): leaf(6 - x) for x in range(3)}
    grove.design(plant=False)

    stop = refused_solve(grove, grove.capture(plan | extensions))

    assert "Engine stranded minecraft:oak_leaves" in stop["reason"], stop
    first_leaf = list(min(extensions))
    assert stop["box"] == {"min": first_leaf, "max": first_leaf}, stop


def verify_guarded_replay(grove, plan):
    """After lowering the channel, re-solve the accepted v6 while its former sources remain."""
    upper = {(x, -59, z) for x in (9, 10) for z in range(4, 7)}
    assert {cell: plan.get(cell) for cell in upper} == dict.fromkeys(upper, SOURCE)
    grove.design(plant=True, channel=(-60, 1))
    present = grove.capture(plan)
    grove.accept(present)
    accepted = solved_payload(grove.site, "grade", "solved")
    assert accepted.startswith(b"AEWS\6")

    grove.accept(present)
    assert solved_payload(grove.site, "grade", "solved") == accepted
    lowered = grove.plan(present)
    assert lowered == dict.fromkeys(upper, AIR), lowered

    applied = grove.capture(plan | lowered)
    grove.accept(applied)
    assert solved_payload(grove.site, "grade", "solved").startswith(b"AEWS\3")
    assert grove.plan(applied) == {}


def verify_stable_replay(grove, states):
    inputs = grove.capture(states)
    grove.accept(inputs)
    payload = solved_payload(grove.site, "grade", "solved")
    history = (grove.site / GROUND).read_bytes()
    assert history.startswith(b"AEGS\6")
    assert grove.plan(inputs) == {}

    grove.accept(inputs)
    assert solved_payload(grove.site, "grade", "solved") == payload
    assert (grove.site / GROUND).read_bytes() == history


def verify_retained_log(grove):
    outer = CROWN[-1]
    opposite = (outer[0], outer[1], 6)
    retained = (2, -56, 5)
    grove.originals[grove.index(retained)] = state(OAK_LOG, axis="x")
    grove.design(plant=True)
    initial = grove.capture({})
    grove.accept(initial)
    assert solved_payload(grove.site, "grade", "solved").startswith(b"AEWS\3")
    assert (grove.site / GROUND).read_bytes().startswith(b"AEGS\6")
    plan = grove.plan(initial)
    plants = PLANTS | {outer: leaf(1), opposite: leaf(2)}
    assert {cell: plan.get(cell) for cell in plants} == plants, plan
    assert retained not in plan
    assert_stale_plan(grove.ae, grove.site, grove.capture({retained: AIR}))
    verify_refusal(grove, plan, outer, leaf(3))
    verify_stable_replay(grove, plan)

    # The accepted distance remains admissible after the log changes. The planner masks a
    # distance-only difference when a leaf is already in place, so no new distance is applied.
    changed = plan | {retained: AIR}
    verify_refusal(grove, changed, outer, leaf(3))
    verify_stable_replay(grove, changed)
    verify_refusal(grove, changed, outer, leaf(3))


def verify_restored_leaf(grove):
    outer = (5, -57, 4)
    old_tree = {
        (5, -58, 2): state(OAK_LOG, axis="y"),
        (5, -57, 2): state(OAK_LOG, axis="z"),
        (5, -57, 3): leaf(1),
        outer: leaf(2),
    }
    for cell, block in old_tree.items():
        grove.originals[grove.index(cell)] = block
    grove.design(plant=False, clear_all=True)
    initial = grove.capture({})
    grove.accept(initial)
    removed = grove.plan(initial)
    assert removed == dict.fromkeys(old_tree, AIR), removed
    assert (grove.site / GROUND).read_bytes().startswith(b"AEGS\4")

    cleared = grove.capture(removed)
    grove.design(plant=False)
    grove.accept(cleared)
    exact = grove.plan(cleared)
    assert exact == old_tree, exact
    grove.accept(grove.capture(removed | exact))
    assert grove.plan(initial) == {}

    grove.design(plant=False, clear_all=True)
    grove.accept(initial)
    assert grove.plan(initial) == removed
    grove.design(plant=True)
    grove.accept(cleared)
    assert solved_payload(grove.site, "grade", "solved").startswith(b"AEWS\5")
    plan = grove.plan(cleared)
    restored = old_tree | {outer: leaf(1)}
    assert {cell: plan.get(cell) for cell in old_tree} == restored, plan
    assert {cell: plan.get(cell) for cell in PLANTS} == PLANTS, plan
    for replacement in (leaf(3), leaf(1, persistent="true"), leaf(1, waterlogged="true")):
        verify_refusal(grove, plan, outer, replacement)
    verify_stable_replay(grove, plan)

    grove.design(plant=False)
    planted = grove.capture(plan)
    grove.accept(planted)
    retired = grove.plan(planted)
    expected = {cell: grove.originals[grove.index(cell)] for cell in plan if cell not in old_tree}
    assert retired == expected, retired
    verify_stable_replay(grove, plan | retired)
    verify_refusal(grove, plan | retired, outer, leaf(3))

    # A capture of the exact original releases the retired cell; the masked plan did not write it.
    completed = grove.capture(plan | retired | {outer: old_tree[outer]})
    grove.accept(completed)
    assert grove.plan(completed) == {}
    assert (grove.site / GROUND).read_bytes().startswith(b"AEGS\4")


class Meadow:
    """A plain with one plant on every column, shaped by a pad that replants what it cuts."""

    # The top dirt of the plain, and a column on the slope beside the pad that a road takes too.
    SURFACE = -55
    SLOPE = (6, 7)

    def __init__(self, ae, target, directory, road_jar, plant):
        self.ae = ae
        self.site = road_site(ae, target, directory, road_jar)
        self.plant = plant
        sapling = {
            **PLANT_FAMILY,
            "states": {"default": {"stage": "0"}, "properties": {"stage": ["0", "1"]}},
        }
        self.registry, untouched = world(
            self.site,
            "stone",
            ground_y=self.SURFACE,
            extra={
                GRASS_PLANT["block"]: PLANT_FAMILY,
                POPPY["block"]: PLANT_FAMILY,
                TALL_GRASS: TALL_PLANT_FAMILY,
                SAPLING: sapling,
            },
        )
        cover = {(x, self.SURFACE + 1, z): plant for x in range(16) for z in range(16)}
        if plant["block"] == TALL_GRASS:
            upper = {**plant, "properties": {"half": "upper"}}
            cover |= {(x, self.SURFACE + 2, z): upper for x, _, z in list(cover)}
        self.pristine = changed_capture(self.site, untouched, cover)

    def design(self, *, depth=None, replant="match", fitted=False):
        """A pad `depth` below the surface, or the road, or neither."""
        lines = ["  areas = [{ box = { min = [0,-64,0] max = [15,-44,15] } }]"]
        if depth is not None:
            level = self.SURFACE - depth
            lines.append(f"  pads = [{{ box = {{ min = [3,-64,6] max = [5,-44,8] }} level = {level} }}]")
        if fitted:
            lines.append("  fits = [road]")
        lines += ["  cut_slope = 1", "  fill_slope = 1", f"  replant = {replant}"]
        (assembly(self.site) / "grade.ae").write_text("earthwork grade {\n" + "\n".join(lines) + "\n}\n")

    def accept(self, capture, element, solver, component, member):
        inputs = "--registry", self.registry, "--snapshot", capture
        args = ("solve", element, "--component", component, "--solver", solver)
        result = run(self.ae, self.site, *args, *inputs)[-1]["result"]
        assert result["outcome"] == "done" and not result["report"]["stops"], result
        accept_fixture(self.site, result, element, member, component)

    def fit_road(self, capture):
        """Fits a road three blocks up, with an opening where the pad's slope was, and no pad."""
        stations = [[x, self.SURFACE + 3, z] for x, z in RAISED_ROAD]
        openings = [[self.SLOPE[0], self.SURFACE - 1, self.SLOPE[1]]]
        (assembly(self.site) / "road.ae").write_text(
            f"fixture_road road {{ stations = {stations} openings = {openings}"
            f" opening_to = {self.SURFACE + 1} }}\n"
        )
        # The road can be solved while the earthwork's solution is stale only once it is fitted.
        self.design(fitted=True)
        self.accept(capture, "road", "stations", "roadfixture", "formation")

    def apply(self, capture):
        """Solves and plans, returning the changes, the capture with them and what they replaced."""
        self.accept(capture, "grade", "earthwork", "earthworks", "solved")
        inputs = "--registry", self.registry, "--snapshot", capture
        event = run(self.ae, self.site, "plan", *inputs)[-1]
        plan = self.site / event["path"]
        assert not json.loads((plan / "manifest.json").read_bytes())["blocking"], event
        changes = planned_changes(plan)
        return changes, changed_capture(self.site, capture, changes), replaced_states(plan)


def verify_own_plants(runtime, target, road_jar, case):
    """A later design removes what the earthwork replanted, and each plan rolls back."""
    plant, replanted = OWN_PLANTS[case]
    for later in ("lowered", "not replanted", "opened"):
        with tempfile.TemporaryDirectory() as folder:
            meadow = Meadow(runtime / "ae", target, Path(folder), road_jar, plant)
            meadow.design(depth=2)
            changes, planted, under_first = meadow.apply(meadow.pristine)
            # Only a plant of one block is replanted, on the excavation.
            own = {
                cell for cell, block in changes.items()
                if cell[1] <= meadow.SURFACE and block == plant
            }
            assert bool(own) == replanted, (case, changes)
            slope = (meadow.SLOPE[0], meadow.SURFACE, meadow.SLOPE[1])
            assert (slope in own) == replanted, (case, sorted(own))

            if later == "lowered":
                meadow.design(depth=3)
                removed = own
            elif later == "not replanted":
                meadow.design(depth=2, replant="none")
                removed = own
            else:
                meadow.fit_road(planted)
                removed = {slope} if replanted else set()
            changes, applied, under_second = meadow.apply(planted)
            for cell in removed:
                assert changes[cell] in (AIR, DIRT) and changes[cell] != plant, (later, cell)

            # Rolling back needs a server, so writing the recorded states back stands in for it.
            assert changed_capture(meadow.site, applied, under_second) == planted, later
            assert changed_capture(meadow.site, planted, under_first) == meadow.pristine, later


def verify_case(runtime, target, case):
    with private_site(target) as site:
        guarded = case == "guarded"
        grove = Grove(
            runtime / "ae",
            site.resolve(strict=True),
            cut=case in ("cut", "changed-donor", "registry-default", "lost-support", "guarded"),
            water=guarded,
        )
        if case == "retained-log":
            verify_retained_log(grove)
            return
        if case == "restored-leaf":
            verify_restored_leaf(grove)
            return
        grove.design(plant=True, channel=(-59, 2) if guarded else None)
        initial = grove.capture({})
        grove.accept(initial)
        assert solved_payload(grove.site, "grade", "solved")[4] == 3
        plan = grove.plan(initial)
        assert {cell: plan.get(cell) for cell in grove.plants} == grove.plants, plan

        if guarded:
            verify_guarded_replay(grove, plan)
        elif case == "cut":
            verify_refusal(grove, plan, grove.trunk, state(OAK_LOG, axis="x"))
            verify_replay(grove, plan, grove.plants)
            verify_retirement(grove, plan)
        elif case == "changed-donor":
            verify_changed_donor(grove, plan)
        elif case == "registry-default":
            verify_changed_donor(grove, plan, default_axis="x")
        elif case == "lost-support":
            verify_lost_support(grove, plan)
        elif case == "retirement":
            verify_retirement(grove, plan)
        elif case == "edits":
            verify_independent_edits(grove, plan)
        elif case == "normalized":
            verify_replay(grove, plan, REPLAY[case])
            verify_retirement(grove, plan)
        else:
            verify_legacy_replay(grove, plan, REPLAY[case])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("road_jar", type=Path)
    parser.add_argument("--case", default="all", choices=("all", *CASES))
    args = parser.parse_args()
    with light_runtime(args.runtime) as light:
        for case in CASES if args.case == "all" else (args.case,):
            if case in OWN_PLANTS:
                verify_own_plants(light, args.fixture, args.road_jar, case)
            else:
                verify_case(light, args.fixture, case)
            print(f"{case}: passed", flush=True)
