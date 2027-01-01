"""The built-since and combined sandbox cases over made-up ground, with no server.

The live gates need the sandbox's terrain and are run by hand. These checks drive the same steps
up to the earthwork's own apply, so that `planTest` notices when the Engine stops admitting one of
them. The gate modules are imported inside each check, since they import `fixture`, which imports
this module.
"""

import contextlib
import itertools
import json
import tempfile
from pathlib import Path

from fixture_capture import HEIGHT, MIN_Y, PLANE, family, save_capture, water_blocks
from fixture_world import assembly
from fixture_world import state as world_state


@contextlib.contextmanager
def gate_site(runtime, name):
    """The gate module `name`, run by `runtime` over a site of its own."""
    import hills_gate

    gate = __import__(name)
    saved = hills_gate.AE, hills_gate.SITE, gate.SITE
    with tempfile.TemporaryDirectory() as tmp:
        site = Path(tmp).resolve() / "site"
        hills_gate.AE, hills_gate.SITE, gate.SITE = runtime / "ae", site, site
        try:
            yield gate, site
        finally:
            hills_gate.AE, hills_gate.SITE, gate.SITE = saved


def terrain(site, box, column, extra):
    """Save every chunk that meets `box` and return the registry and snapshot paths.

    `column(x, z)` gives the top Y, the block there and the block of the two layers below, over
    stone. `extra` names the blocks at single positions.
    """
    plant = {"block_entity": False, "replaceable": True}
    registry = {
        "game": "1.20.1",
        "mods": {"minecraft": "1.20.1"},
        "blocks": {
            "minecraft:" + block: family(block != "air")
            for block in ("air", "stone", "dirt", "grass_block", "sandstone", "clay", "bricks")
        },
    }
    registry["blocks"]["minecraft:grass_block"]["states"] = {
        "default": {"snowy": "false"},
        "properties": {"snowy": ["false", "true"]},
    }
    registry["blocks"]["minecraft:dead_bush"] = {
        "mod": "minecraft",
        "states": {"default": {}, "properties": {}},
        "traits": plant,
    }

    x1, z1, x2, z2 = box
    chunks = []
    for cz, cx in itertools.product(range(z1 // 16, z2 // 16 + 1), range(x1 // 16, x2 // 16 + 1)):
        places = [(cx * 16 + n % 16, cz * 16 + n // 16) for n in range(PLANE)]
        columns = [column(x, z) for x, z in places]
        palette, runs = [], []
        names = (
            extra.get((x, y, z))
            or ("air" if y > top else "stone" if y <= top - 3 else surface if y == top else below)
            for y in range(MIN_Y, MIN_Y + HEIGHT)
            for (x, z), (top, surface, below) in zip(places, columns, strict=True)
        )
        for block, cells in itertools.groupby(names):
            properties = {"snowy": "false"} if block == "grass_block" else {}
            state = {"block": "minecraft:" + block, "properties": properties}
            if state not in palette:
                palette.append(state)
            runs.extend((palette.index(state), sum(1 for _ in cells)))
        chunk = {"chunk": [cx, cz], "status": "ok", "palette": palette, "runs": runs}
        water_blocks(registry, chunk)
        chunks.append(chunk)

    snapshot = {
        "dimension": "minecraft:overworld",
        "tick": 800,
        "min_y": MIN_Y,
        "height": HEIGHT,
        "box": {
            "cx": x1 // 16,
            "cz": z1 // 16,
            "count_x": x2 // 16 - x1 // 16 + 1,
            "count_z": z2 // 16 - z1 // 16 + 1,
        },
        "chunks": chunks,
    }
    registry_id = save_capture(world_state(site) / "registry", registry)
    snapshot_id = save_capture(world_state(site) / "snapshots", snapshot)
    return (
        world_state(site) / "registry" / (registry_id + ".json"),
        world_state(site) / "snapshots" / (snapshot_id + ".json"),
    )


def verify_house_in_the_way(runtime):
    """`landscape_gate`'s built-since case with a house that no receipt knows: it stops the plan and
    survives. The live case has the receipt."""
    from hills_capture import Capture
    from landscape_cases import CASES, house

    with gate_site(runtime, "landscape_gate") as (gate, site):
        case = next(case for case in CASES if case.name == "built-since")
        (assembly(site) / "data").mkdir(parents=True)
        gate.lay(case)
        x1, z1, x2, z2 = case.box
        around = (x1 - 4, z1 - 4, x2 + 4, z2 + 4)

        def ground(x, z):
            return 62 + (x // 3 + z // 3) % 3, "grass_block", "dirt"

        registry, snapshot = terrain(site, around, ground, {})
        before = Capture(snapshot)
        inputs = gate.selectors(registry.stem, before)
        assert not gate.draft(case, before)
        first = gate.solve("grade", "earthworks", "earthwork", inputs)
        assert "Independent terrain checks passed" in first["report"]["summary"], first
        gate.accept(first)
        accepted = gate.decided()
        _, path, _ = gate.plans(inputs)
        original = gate.writes(path)

        cells = house(before)
        assert set(original) & cells.keys()
        with gate.earthwork_aside():
            design, _, stamped = gate.stamp_plan("later_house", cells, inputs)
            design.unlink()
        assert stamped.keys() == cells.keys()
        standing = Capture(terrain(site, around, ground, cells)[1])
        gate.house_in_the_way(gate.selectors(registry.stem, standing), cells, lambda: standing)

        # With the house gone the same solve and plan come out.
        again = gate.solve("grade", "earthworks", "earthwork", inputs)
        assert again["report"] == first["report"], again
        gate.accept(again)
        assert gate.decided() == accepted
        _, path, _ = gate.plans(inputs)
        assert gate.writes(path) == original
        print("built since: the house stops the plan and the solve, and its removal frees both")


def verify_combined_history(runtime):
    """`history_gate`'s combined case in its offline form, over an archive made up here."""
    with gate_site(runtime, "history_gate") as (gate, site):
        x1, z1, x2, z2 = gate.HILL

        def ground(x, z):
            # A hill that rises to the east, with a shelf at the pond's level.
            top = max(62, min(76, 62 + (x + 824) // 4))
            if -810 <= x <= -802 and -923 <= z <= -915:
                top = 68
            return top, "sand", "sandstone"

        # Donors for the replanting.
        bushes = {
            (x, ground(x, z)[0] + 1, z): "dead_bush" for x in (-802, -801) for z in (-910, -909)
        }
        archive = site.parent / "archive"
        original = archive / "original-road"
        around = (x1 - 3, z1 - 3, x2 + 3, z2 + 3)
        _, snapshot = terrain(original, around, ground, bushes)
        (original / "record.json").write_text(json.dumps({"initial_snapshot": snapshot.stem}))

        saved, gate.ARCHIVE = gate.ARCHIVE, archive
        try:
            record = gate.gate("combined", True)
        finally:
            gate.ARCHIVE = saved
        print("combined history: stale after", ", ".join(sorted(record["stale_probes"])))
