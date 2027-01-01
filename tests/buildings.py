"""Plan an earthwork again after the design has built on its ground.

The plans are applied to a scripted sync mod, so that the Engine knows afterwards which blocks the
design built and what stood there before.
"""

import json
from pathlib import Path
import sys
import tempfile

from fixture import OAK_LEAF, road_site, run, solved_payload, tree_families
from fixture_acceptance import accept_fixture, accept_review
from fixture_apply import apply
from fixture_capture import changed_capture, planned_changes, replaced_states, save_capture, world
from fixture_java import light_runtime
from fixture_publication import private_site
from fixture_world import assembly, local, state

AIR = {"block": "minecraft:air", "properties": {}}
GRASS = {"block": "minecraft:grass_block", "properties": {"snowy": "false"}}
DIRT = {"block": "minecraft:dirt", "properties": {}}
BRICKS = {"block": "minecraft:stone_bricks", "properties": {}}
CLAY = {"block": "minecraft:clay", "properties": {}}
PLANKS = "minecraft:dark_oak_planks"
ROOFING = "minecraft:spruce_planks"
SURFACE = 64
STRANGER = (30, 65, 30)
# A cell of the cabin's floor when it stands in a cut.
SPOT = (7, 64, 7)
CABIN_PARTS = ("floor", "north", "south", "west", "east", "roof")

GRASS_FAMILY = {
    "mod": "minecraft",
    "states": {"default": {"snowy": "false"}, "properties": {"snowy": ["false", "true"]}},
    "traits": {
        "block_entity": False,
        "sturdy": [{"faces": ["down", "up", "north", "south", "west", "east"], "when": {}}],
    },
}

LOG_FAMILY = {
    "mod": "minecraft",
    "states": {"default": {"axis": "y"}, "properties": {"axis": ["x", "y", "z"]}},
    "traits": GRASS_FAMILY["traits"],
}


def solid(block):
    return {"block": block, "properties": {}}


class Site:
    """Flat grass at Y 64 over `chunks` chunks each way, with an earthwork named grade."""

    def __init__(self, ae, target, directory, road_jar, chunks, *, mixed=False):
        self.ae = ae
        self.site = road_site(ae, target, directory, road_jar)
        edge = chunks * 16 - 1
        design = assembly(self.site) / "assembly.ae"
        design.write_text(
            design.read_text().replace("max = [15, 8, 15]", f"max = [{edge}, 95, {edge}]")
        )
        solids = (BRICKS["block"], CLAY["block"], PLANKS, ROOFING)
        extra = {GRASS["block"]: GRASS_FAMILY}
        if mixed:
            solids += ("minecraft:calcite",)
            extra["minecraft:oak_log"] = LOG_FAMILY
            extra[OAK_LEAF["block"]] = tree_families()[OAK_LEAF["block"]]
        self.registry, plain = world(
            self.site,
            "stone",
            ground_y=SURFACE,
            solids=solids,
            extra=extra,
        )
        turf = {(x, SURFACE, z): GRASS for x in range(16) for z in range(16)}
        captures = state(self.site) / "snapshots"
        grassed = changed_capture(self.site, plain, turf)
        seed = json.loads((captures / (grassed + ".json")).read_bytes())
        (chunk,) = seed["chunks"]
        seed["box"]["count_x"] = seed["box"]["count_z"] = chunks
        seed["chunks"] = [dict(chunk, chunk=[x, z]) for z in range(chunks) for x in range(chunks)]
        self.pristine = save_capture(captures, seed)

    def inputs(self, capture):
        return "--registry", self.registry, "--snapshot", capture

    def solve(self, element, solver, component, capture, expect=0):
        return run(
            self.ae, self.site, "solve", element, "--component", component, "--solver", solver,
            *self.inputs(capture), expect=expect,
        )[-1]["result"]

    def accept(self, element, solver, component, member, capture):
        result = self.solve(element, solver, component, capture)
        assert result["outcome"] == "done" and not result["report"]["stops"], result
        accept_fixture(self.site, result, element, member, component)

    def solve_grade(self, capture):
        self.accept("grade", "earthwork", "earthworks", "solved", capture)
        return (assembly(self.site) / "data/solved/grade.solved").read_bytes()

    def stop(self, capture):
        """The one stop of a solve of the earthwork."""
        result = self.solve("grade", "earthwork", "earthworks", capture, expect=1)
        assert result["outcome"] == "stopped" and not result["files"], result
        (stop,) = result["report"]["stops"]
        return stop

    def plan(self, capture):
        event = run(self.ae, self.site, "plan", *self.inputs(capture))[-1]
        assert event["event"] == "finished", event
        # An earthwork that has nothing to write is reported as such.
        assert {f["code"] for f in event["findings"]} <= {"AE5007"}, event
        return planned_changes(self.site / event["path"]), event

    def build(self, capture):
        """Plan the design, apply the plan and return its changes and the capture that shows them."""
        changes, event = self.plan(capture)
        if changes:
            apply(self.ae, self.site, self.registry, capture, event["plan_id"])
        return changes, changed_capture(self.site, capture, changes)

    def settle(self, capture):
        """`ae solve --stale`, and the acceptance of what it offers."""
        events = run(self.ae, self.site, "solve", "--stale", *self.inputs(capture))
        jobs = [event for event in events if event["event"] == "job"]
        offers = []
        for job, result in zip(jobs, events[-1]["review"], strict=True):
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            offers.append((result, local(job["element"]), "solved", job["component"]))
        accept_review(self.site, offers)

    def writes_nothing(self, capture):
        changes, _ = self.plan(capture)
        assert not changes, sorted(changes.items())[:8]


def cabin(site, base=65, roof=None, roofing=PLANKS):
    """A plank cabin of plain Engine elements: a floor at `base`, four walls and a roof."""
    top = base + 3 if roof is None else roof
    boxes = {
        "floor": ((5, base, 5), (10, base, 10), PLANKS),
        "north": ((5, base + 1, 5), (10, base + 2, 5), PLANKS),
        "south": ((5, base + 1, 10), (10, base + 2, 10), PLANKS),
        "west": ((5, base + 1, 6), (5, base + 2, 9), PLANKS),
        "east": ((10, base + 1, 6), (10, base + 2, 9), PLANKS),
        "roof": ((5, top, 5), (10, top, 10), roofing),
    }
    for name, (low, high, block) in boxes.items():
        (assembly(site) / f"{name}.ae").write_text(
            f"cells {name} {{ box = {{ min = {list(low)} max = {list(high)} }}"
            f' block = "{block}" }}\n'
        )


def yard_design(site, level=64, yard=64):
    """A pad for the cabin and a yard beside it."""
    (assembly(site) / "grade.ae").write_text(
        "earthwork grade {\n"
        "  areas = [{ box = { min = [1,48,1] max = [14,84,14] } }]\n"
        "  pads = [\n"
        f"    {{ box = {{ min = [4,48,4] max = [11,84,11] }} level = {level} }},\n"
        f"    {{ box = {{ min = [12,48,4] max = [13,84,11] }} level = {yard} }}\n"
        "  ]\n"
        "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n}\n"
    )


def check_cabin(ae, target, road_jar):
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1)
        cabin(fixture.site)
        yard_design(fixture.site)
        first = fixture.solve_grade(fixture.pristine)
        changes, built = fixture.build(fixture.pristine)
        assert changes[(5, 65, 5)] == solid(PLANKS) and changes[(5, 68, 5)] == solid(PLANKS)

        # Applying the plan leaves nothing stale.
        fixture.writes_nothing(built)
        again = fixture.solve_grade(built)
        fixture.writes_nothing(built)
        assert fixture.solve_grade(built) == again, "a third solve differs from the second"
        fixture.writes_nothing(built)
        print(f"cabin: solves again with no writes, {len(first)} then {len(again)} bytes solved")

        cabin(fixture.site, roof=69, roofing=ROOFING)
        fixture.solve_grade(built)
        changes, roofed = fixture.build(built)
        # The Engine leaves the old roof standing, so the earthwork now has blocks under it that
        # the design no longer has.
        assert {y for _, y, _ in changes} == {69}, changes
        assert changes[(5, 69, 5)] == solid(ROOFING), changes
        fixture.solve_grade(roofed)
        fixture.writes_nothing(roofed)
        print("cabin: a new roof,", len(changes), "cells, and no change to the ground")

        yard_design(fixture.site, yard=63)
        fixture.solve_grade(roofed)
        changes, lowered = fixture.build(roofed)
        assert changes and {x for x, _, _ in changes} == {12, 13}, changes
        fixture.solve_grade(lowered)
        fixture.writes_nothing(lowered)
        print("cabin: the yard beside it moved down,", len(changes), "cells")

        for level in (63, 65):
            yard_design(fixture.site, level=level, yard=63)
            stop = fixture.stop(lowered)
            assert "another element of this design" in stop["reason"], stop
            print(f"cabin: pad at {level} stops:", json.dumps(stop, sort_keys=True))


def single_pad(site, level):
    (assembly(site) / "grade.ae").write_text(
        "earthwork grade {\n"
        "  areas = [{ box = { min = [1,48,1] max = [14,84,14] } }]\n"
        f"  pads = [{{ box = {{ min = [4,48,4] max = [11,84,11] }} level = {level} }}]\n"
        "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n}\n"
    )


def check_covered_cabin(ae, target, road_jar, turned, *, fitted=False):
    """Build the pad and cabin together, then check the two plans against the captured states."""
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1)
        site = fixture.site
        single_pad(site, 66)
        cabin(site, base=67)
        if fitted:
            grade = assembly(site) / "grade.ae"
            grade.write_text(grade.read_text().replace("  cut_slope", "  fits = [lane]\n  cut_slope"))
            (assembly(site) / "lane.ae").write_text(
                "fixture_abutment lane { cells = [[4,67,5]] stations = [[4,66,5]] }\n"
            )
            publish_lane(fixture, True, fixture.pristine)

        fixture.solve_grade(fixture.pristine)
        first, event = fixture.plan(fixture.pristine)
        first_before = replaced_states(site / event["path"])
        apply(ae, site, fixture.registry, fixture.pristine, event["plan_id"])
        built = changed_capture(site, fixture.pristine, first)
        floor = [(x, 66, z) for x in range(5, 11) for z in range(5, 11)]
        assert all(first[cell] == GRASS for cell in floor)
        if fitted:
            assert first[4, 66, 5] == DIRT
        aged = changed_capture(site, built, {cell: DIRT for cell in floor[:turned]})

        if fitted:
            publish_lane(fixture, True, aged)
        fixture.solve_grade(aged)
        second, event = fixture.plan(aged)
        assert second == {cell: DIRT for cell in floor[turned:]}, second
        second_before = replaced_states(site / event["path"])
        assert second_before == {cell: GRASS for cell in second}
        if second:
            apply(ae, site, fixture.registry, aged, event["plan_id"])
        settled = changed_capture(site, aged, second)
        fixture.solve_grade(settled)
        fixture.writes_nothing(settled)

        if not turned:
            # Each undo must find the exact states that its plan wrote.
            assert changed_capture(site, settled, second) == settled
            restored = changed_capture(site, settled, second_before)
            assert changed_capture(site, restored, first) == restored
            assert changed_capture(site, restored, first_before) == fixture.pristine

        for name in CABIN_PARTS:
            (assembly(site) / f"{name}.ae").unlink()
        removed = {cell: AIR for cell, state in first.items() if state == solid(PLANKS)}
        gone = changed_capture(site, settled, removed)
        fixture.solve_grade(gone)
        changes, _ = fixture.plan(gone)
        assert changes == {cell: GRASS for cell in floor}, changes
        print(f"covered cabin: {turned} turned, fitted={fitted}, {len(second)} dirt writes")


def check_isolated_building(ae, target, road_jar, part, remove):
    """The post or floor alone must stop a raise, even after its declaration is removed."""
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1, mixed=True)
        level = 62 if part == "floor" else 64
        single_pad(fixture.site, level)
        capture = fixture.pristine
        foot = (6, level + 1, 6)
        block = "minecraft:oak_log" if part == "post" else "minecraft:stone"
        height = 3 if part == "post" else 1
        if part == "floor":
            capture = changed_capture(fixture.site, capture, {foot: solid(block)})
        fixture.solve_grade(capture)
        changes, pad = fixture.build(capture)
        if part == "floor":
            assert changes[foot] == AIR, changes
        element = assembly(fixture.site) / f"{part}.ae"
        element.write_text(
            f"cells {part} {{ box = {{ min = {list(foot)} max = [6,{level + height},6] }}"
            f' block = "{block}" }}\n'
        )
        fixture.solve_grade(pad)
        changes, built = fixture.build(pad)
        assert changes.keys() == {(6, y, 6) for y in range(level + 1, level + height + 1)}, changes
        if part == "floor":
            fixture.solve_grade(built)
            dirt, built = fixture.build(built)
            assert dirt == {(6, level, 6): DIRT}, dirt
        first = fixture.solve_grade(built)
        fixture.writes_nothing(built)
        assert fixture.solve_grade(built) == first
        fixture.writes_nothing(built)
        if remove:
            element.unlink()
        if part == "floor" and remove:
            fixture.solve_grade(built)
            fixture.writes_nothing(built)
        if part == "post" and remove:
            single_pad(fixture.site, level + 2)
            grade = assembly(fixture.site) / "grade.ae"
            grade.write_text(grade.read_text().replace("min = [4,48,4]", "min = [7,48,4]"))
            stop = fixture.stop(built)
            assert "would change the ground where" in stop["reason"], stop
        single_pad(fixture.site, level + 1)
        stop = fixture.stop(built)
        assert stop["box"] == {"min": list(foot), "max": list(foot)}, stop
        assert "would change the ground where" in stop["reason"], stop
        if part == "post":
            store = assembly(fixture.site) / "data/stores/earthworks/grade/ground.aeground"
            assert block.encode() not in store.read_bytes()
        print(f"isolated {part}: raise stops at {foot}, declaration removed={remove}")


def check_ambiguous_cut(ae, target, road_jar):
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1)
        foot = (6, 63, 6)
        stone = {foot: solid("minecraft:stone")}
        capture = changed_capture(fixture.site, fixture.pristine, stone)
        single_pad(fixture.site, 62)
        fixture.solve_grade(capture)
        changes, cut = fixture.build(capture)
        assert changes[foot] == AIR
        changed = changed_capture(fixture.site, cut, stone)
        fixture.solve_grade(changed)
        fixture.writes_nothing(changed)
        fixture.solve_grade(changed)
        fixture.writes_nothing(changed)
        grade = assembly(fixture.site) / "grade.ae"
        grade.write_text(grade.read_text().replace("min = [4,48,4]", "min = [7,48,4]"))
        stop = fixture.stop(changed)
        assert "minecraft:stone" in stop["reason"], stop
        assert stop["box"] == {"min": list(foot), "max": list(foot)}, stop


def check_unchanged_logs(ae, target, road_jar, *, with_leaf=False):
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1, mixed=True)
        single_pad(fixture.site, 64)
        log = {"block": "minecraft:oak_log", "properties": {"axis": "y"}}
        capture = changed_capture(fixture.site, fixture.pristine, {(6, y, 6): log for y in range(65, 68)})
        if with_leaf:
            capture = changed_capture(fixture.site, capture, {(6, 68, 6): OAK_LEAF})
        first = fixture.solve_grade(capture)
        fixture.writes_nothing(capture)
        for _ in range(2):
            assert fixture.solve_grade(capture) == first
            fixture.writes_nothing(capture)


def check_stone_off_pad(ae, target, road_jar):
    """An unreceipted stone off the pad changes neither the payload nor the plan."""
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1)
        single_pad(fixture.site, SURFACE)
        fixture.solve_grade(fixture.pristine)
        payload = solved_payload(fixture.site, "grade", "solved")
        store = assembly(fixture.site) / "data/stores/earthworks/grade/ground.aeground"
        fixture.writes_nothing(fixture.pristine)
        changed = changed_capture(fixture.site, fixture.pristine, {(2, 65, 2): solid("minecraft:stone")})
        changed_solution = fixture.solve_grade(changed)
        assert solved_payload(fixture.site, "grade", "solved") == payload
        # The survey records the new natural top. A fresh solve on the same capture must
        # record exactly the same ground as the repeat solve.
        ground = store.read_bytes()
        assert fixture.solve_grade(changed) == changed_solution
        assert store.read_bytes() == ground
        fixture.writes_nothing(changed)
        print("stone off pad: identical payload, stable ground and no writes")


def check_mixed_cabin(ae, target, road_jar, level, wall):
    """The posts and wall stand on the pad, the chimney on the floor. All are plain cells."""
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1, mixed=True)
        grade = assembly(fixture.site) / "grade.ae"
        single_pad(fixture.site, level)
        fixture.solve_grade(fixture.pristine)
        _, pad = fixture.build(fixture.pristine)

        base = level + 1
        boxes = {
            "floor": ((5, base, 5), (10, base, 9), PLANKS),
            "post": ((5, base, 10), (5, base + 2, 10), "minecraft:oak_log"),
            "wall": ((6, base, 10), (10, base + 2, 10), wall),
            "chimney": ((7, base + 1, 7), (7, base + 3, 7), "minecraft:stone"),
            "roof": ((5, base + 3, 10), (10, base + 3, 10), PLANKS),
        }
        for name, (low, high, block) in boxes.items():
            (assembly(fixture.site) / f"{name}.ae").write_text(
                f"cells {name} {{ box = {{ min = {list(low)} max = {list(high)} }}"
                f' block = "{block}" }}\n'
            )
        fixture.solve_grade(pad)
        changes, built = fixture.build(pad)
        assert len(changes) == 57, changes
        if level != SURFACE:
            fixture.solve_grade(built)
            dirt, built = fixture.build(built)
            assert dirt == {(x, level, z): DIRT for x in range(5, 11) for z in range(5, 11)}, dirt
        for _ in range(2):
            fixture.solve_grade(built)
            fixture.writes_nothing(built)

        roof = assembly(fixture.site) / "roof.ae"
        roof.write_text(roof.read_text().replace(PLANKS, ROOFING).replace(str(base + 3), str(base + 4)))
        fixture.solve_grade(built)
        roof_changes, roofed = fixture.build(built)
        assert roof_changes == {(x, base + 4, 10): solid(ROOFING) for x in range(5, 11)}, roof_changes
        fixture.solve_grade(roofed)
        fixture.writes_nothing(roofed)

        built_cells = changes.keys() | roof_changes.keys()
        design = grade.read_text()
        for edited, moves_ground in (
            (design.replace(f"level = {level}", f"level = {level + 1}"), True),
            (design.replace(f"level = {level}", f"level = {level - 1}"), True),
            (design.replace("max = [11,84,11]", "max = [11,84,8]"), level != SURFACE),
            (design[:design.index("  pads =")] + design[design.index("  cut_slope ="):], level != SURFACE),
        ):
            grade.write_text(edited)
            if not moves_ground:
                fixture.solve_grade(roofed)
                changes, _ = fixture.plan(roofed)
                assert not changes.keys() & built_cells, changes
            else:
                stop = fixture.stop(roofed)
                assert "another element of this design" in stop["reason"], stop
            grade.write_text(design)
            fixture.solve_grade(roofed)
        print(f"cabin: {wall} at {level}, two more solves, new roof and four pad changes")


def check_cabin_in_a_cut(ae, target, road_jar):
    """A cabin put where the earthwork dug. What the Engine says of those cells does not replace the
    ground that the earthwork saved there, so that ground still comes back once the cabin has gone.
    """
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 1)
        yard_design(fixture.site, level=63, yard=63)
        natural = changed_capture(fixture.site, fixture.pristine, {SPOT: CLAY})
        fixture.solve_grade(natural)
        changes, cut = fixture.build(natural)
        assert changes[SPOT] == AIR, changes

        cabin(fixture.site, base=SURFACE)
        fixture.solve_grade(cut)
        changes, built = fixture.build(cut)
        assert changes[SPOT] == solid(PLANKS), changes
        fixture.solve_grade(built)
        dirt, built = fixture.build(built)
        assert dirt == {(x, 63, z): DIRT for x in range(5, 11) for z in range(5, 11)}, dirt
        fixture.solve_grade(built)
        fixture.writes_nothing(built)

        yard_design(fixture.site, yard=63)
        stop = fixture.stop(built)
        assert "stands" in stop["reason"], stop

        for name in CABIN_PARTS:
            (assembly(fixture.site) / f"{name}.ae").unlink()
        gone = changed_capture(
            fixture.site, built, {cell: AIR for cell, state in changes.items()}
        )
        fixture.solve_grade(gone)
        changes, _ = fixture.build(gone)
        assert changes[SPOT] == CLAY, changes[SPOT]
        print("cabin in a cut: dirt under the floor, an empty plan, then the clay comes back")


def road_cells(deck):
    return [[x, deck, z] for x in range(16, 65) for z in range(37, 44)]


def lane(site, deck, fits):
    """A seven wide deck of stone bricks along Z 40. To be fitted it has to publish a formation,
    which the road fixture's abutment does; a pier is the same blocks without one.
    """
    cells = json.dumps(road_cells(deck))
    # A formation pins the block under the deck, as a road's does.
    pins = json.dumps(road_cells(deck - 1))
    body = f"cells = {cells} stations = {pins}" if fits else f"cells = {cells}"
    kind = "fixture_abutment" if fits else "fixture_pier"
    (assembly(site) / "lane.ae").write_text(f"{kind} lane {{ {body} }}\n")


def beside_a_pad(site, fits):
    (assembly(site) / "grade.ae").write_text(
        "earthwork grade {\n"
        "  areas = [{ box = { min = [5,48,5] max = [86,84,66] } }]\n"
        "  pads = [\n"
        "    { box = { min = [28,48,24] max = [49,84,56] } level = 64 },\n"
        "    { box = { min = [16,48,14] max = [20,84,18] } level = 65 }\n"
        "  ]\n"
        "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n"
        + ("  fits = [lane]\n" if fits else "")
        + "}\n"
    )


def publish_lane(fixture, fits, capture):
    fixture.accept("lane", "abutment" if fits else "pier", "roadfixture", "solved", capture)
    if fits:
        fixture.accept("lane", "abutment_formation", "roadfixture", "formation", capture)


def check_road(ae, target, road_jar, deck, fits):
    label = f"road at Y {deck} {'with' if fits else 'without'} fits"
    with tempfile.TemporaryDirectory() as folder:
        fixture = Site(ae, target, Path(folder), road_jar, 6)
        lane(fixture.site, deck, fits)
        beside_a_pad(fixture.site, fits)
        publish_lane(fixture, fits, fixture.pristine)
        first = fixture.solve_grade(fixture.pristine)
        changes, built = fixture.build(fixture.pristine)
        assert changes[(16, deck, 37)] == BRICKS and changes[(30, deck, 40)] == BRICKS

        if fits:
            # The abutment has two solvers, which `ae solve --stale` cannot choose between.
            publish_lane(fixture, fits, built)
            fixture.solve_grade(built)
        else:
            fixture.settle(built)
        again = (assembly(fixture.site) / "data/solved/grade.solved").read_bytes()
        fixture.writes_nothing(built)
        assert fixture.solve_grade(built) == again, "a later solve differs"
        fixture.writes_nothing(built)
        print(f"{label}: solves again with no writes, {len(first)} then {len(again)} bytes solved")

        stranger = changed_capture(fixture.site, built, {STRANGER: BRICKS})
        stop = fixture.stop(stranger)
        assert stop["box"] == {"min": list(STRANGER), "max": list(STRANGER)}, stop
        assert "built or unknown block" in stop["reason"], stop
        print(f"{label}: a stranger's block stops:", json.dumps(stop, sort_keys=True))


def main(runtime, target, road_jar):
    runtime, target, road_jar = Path(runtime), Path(target), Path(road_jar).resolve()
    with light_runtime(runtime) as light, private_site(target) as seed:
        ae = light / "ae"
        for turned in (0, 18, 36):
            check_covered_cabin(ae, seed, road_jar, turned)
        check_covered_cabin(ae, seed, road_jar, 0, fitted=True)
        check_cabin(ae, seed, road_jar)
        check_cabin_in_a_cut(ae, seed, road_jar)
        check_stone_off_pad(ae, seed, road_jar)
        check_ambiguous_cut(ae, seed, road_jar)
        check_unchanged_logs(ae, seed, road_jar)
        check_unchanged_logs(ae, seed, road_jar, with_leaf=True)
        for part in ("post", "floor", "stone_floor"):
            for remove in (False, True):
                check_isolated_building(ae, seed, road_jar, part, remove)
        for level in (66, 64, 62):
            for wall in ("minecraft:stone", "minecraft:calcite"):
                check_mixed_cabin(ae, seed, road_jar, level, wall)
        for deck, fits in ((SURFACE + 1, False), (SURFACE + 1, True), (SURFACE, False)):
            check_road(ae, seed, road_jar, deck, fits)


if __name__ == "__main__":
    main(*sys.argv[1:])
