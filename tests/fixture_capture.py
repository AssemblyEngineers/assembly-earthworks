"""Create deterministic one-chunk captures with a configurable surface and soil depth."""

import itertools
import json
from pathlib import Path

from fixture_runtime import sha
from fixture_world import state as world_state

MIN_Y = -64
HEIGHT = 384
PLANE = 16 * 16
AIR = {"block": "minecraft:air", "properties": {}}


def canonical(value):
    return json.dumps(value, separators=(",", ":"), sort_keys=True).encode()


def save_capture(directory: Path, value):
    data = canonical(value)
    digest = sha(data)
    directory.mkdir(parents=True, exist_ok=True)
    (directory / (digest + ".json")).write_bytes(data)
    return digest


def planned_changes(plan):
    """Return the exact post-plan state at every changed cell."""
    return {
        tuple(cell["at"]): AIR if cell["kind"] == "clear" else cell["to"]
        for page in (plan / "cells").glob("*.json")
        for cell in json.loads(page.read_bytes())
        if cell["kind"] in ("clear", "write")
    }


def replaced_states(plan):
    """Return the state that the plan records at each changed cell, which a rollback writes back."""
    return {
        tuple(cell["at"]): cell["from"]
        for page in (plan / "cells").glob("*.json")
        for cell in json.loads(page.read_bytes())
        if cell["kind"] in ("clear", "write")
    }


def changed_capture(site, snapshot, changes):
    """Replace cells in a synthetic snapshot of whole chunks and save it under its content digest."""
    captures = world_state(site) / "snapshots"
    seed = json.loads((captures / (snapshot + ".json")).read_bytes())
    by_chunk = {}
    for (x, y, z), state in changes.items():
        by_chunk.setdefault((x // 16, z // 16), {})[(x % 16, y - seed["min_y"], z % 16)] = state
    assert set(by_chunk) <= {tuple(chunk["chunk"]) for chunk in seed["chunks"]}, sorted(by_chunk)
    chunks = [
        changed_chunk(chunk, seed["height"], by_chunk.get(tuple(chunk["chunk"]), {}))
        for chunk in seed["chunks"]
    ]
    return save_capture(captures, {**seed, "chunks": chunks})


def changed_chunk(chunk, height, changes):
    """The chunk with new states at the cells given by their place in the chunk."""
    runs = chunk["runs"]
    states = [
        chunk["palette"][index]
        for index, count in zip(runs[::2], runs[1::2], strict=True)
        for _ in range(count)
    ]
    for (x, y, z), state in changes.items():
        assert 0 <= y < height
        states[y * PLANE + z * 16 + x] = state

    palette, updated_runs = [], []
    for state, cells in itertools.groupby(states):
        if state not in palette:
            palette.append(state)
        updated_runs.extend((palette.index(state), sum(1 for _ in cells)))
    return {**chunk, "palette": palette, "runs": updated_runs}


def family(sturdy):
    traits = {"block_entity": False}
    if sturdy:
        traits["sturdy"] = [{"faces": ["down", "up", "north", "south", "west", "east"], "when": {}}]
    return {
        "mod": "minecraft",
        "states": {"default": {}, "properties": {}},
        "traits": traits,
    }


def water_blocks(registry, chunk):
    blocks = registry["blocks"]
    blocks["minecraft:sand"] = family(True)
    blocks["minecraft:water"] = {
        "mod": "minecraft",
        "states": {"default": {"level": "0"}, "properties": {"level": [str(n) for n in range(16)]}},
        "traits": {"block_entity": False, "replaceable": True},
    }
    plains = {"water_color": 4159204, "grass_modifier": "none", "colormap": {"x": 128, "y": 128}}
    registry["biomes"] = {"minecraft:plains": plains}
    chunk["biomes"] = {"palette": ["minecraft:plains"], "runs": [0, HEIGHT * 4]}


def world(
    site, backing="bedrock", *, ground_y=-61, soil_depth=3, water=False, solids=(), extra=None
):
    """Return the registry and snapshot IDs. The surface is the topmost dirt block.

    The registry also knows the solid blocks in `solids` and the block families in `extra`, which
    the snapshot does not hold.
    """
    layers = ground_y - MIN_Y + 1
    if not 0 < soil_depth < layers < HEIGHT:
        raise ValueError("Expected positive layers of backing, dirt and air")
    families = {
        "minecraft:" + backing: family(True),
        "minecraft:dirt": family(True),
        "minecraft:air": family(False),
    }
    registry = {"game": "1.20.1", "mods": {"minecraft": "1.20.1"}, "blocks": families}
    chunk = {
        "chunk": [0, 0],
        "status": "ok",
        "palette": [{"block": block, "properties": {}} for block in families],
        "runs": [
            0,
            PLANE * (layers - soil_depth),
            1,
            PLANE * soil_depth,
            2,
            PLANE * (HEIGHT - layers),
        ],
    }
    if water:
        water_blocks(registry, chunk)
    registry["blocks"].update({block: family(True) for block in solids})
    registry["blocks"].update(extra or {})
    snapshot = {
        "dimension": "minecraft:overworld",
        "tick": 800,
        "min_y": MIN_Y,
        "height": HEIGHT,
        "box": {"cx": 0, "cz": 0, "count_x": 1, "count_z": 1},
        "chunks": [chunk],
    }
    return (
        save_capture(world_state(site) / "registry", registry),
        save_capture(world_state(site) / "snapshots", snapshot),
    )


def crossing_world(site):
    registry, snapshot = world(site, "stone", water=True)
    return "--registry", registry, "--snapshot", snapshot
