"""Check exact natural terrain restoration against two synthetic registry schemas."""

import json
import shutil
import sys
from pathlib import Path

from fixture import accept_fixture, assert_stale_plan, run, solve_example
from fixture_capture import AIR, changed_capture, family, planned_changes, save_capture, world
from fixture_java import light_runtime
from fixture_publication import private_site
from fixture_world import assembly, state, within


CELL = (5, -61, 5)
NATURAL = {"block": "minecraft:end_stone", "properties": {}}
SOLUTION = Path(within("data/solved/grade.solved"))
GROUND = Path(within("data/stores/earthworks/grade/ground.aeground"))


def plan(ae, site, inputs):
    event = run(ae, site, "plan", *inputs)[-1]
    assert event["event"] == "finished", event
    directory = site / event["path"]
    assert not json.loads((directory / "manifest.json").read_bytes())["blocking"], event
    return planned_changes(directory)


def cut_natural_block(ae, site):
    """Accept a cut and recapture its single clear, then retire the pad."""
    shutil.rmtree(assembly(site) / "data")
    registry_id, seed = world(site, "stone", soil_depth=2)
    registries = state(site) / "registry"
    registry = json.loads((registries / (registry_id + ".json")).read_bytes())
    registry["blocks"][NATURAL["block"]] = family(True)
    original_registry = save_capture(registries, registry)

    design = assembly(site) / "grade.ae"
    settings = f'settings earthworks {{ extra_natural = [{{ block = "{NATURAL["block"]}" }}] }}\n'
    area = (
        "earthwork grade { areas = [{ box = { min = [1,-64,1] max = [10,-52,10] } }]"
        " cut_slope = 3 fill_slope = 3 replant = none"
    )
    pad = "pads = [{ box = { min = [5,-64,5] max = [5,-52,5] } level = -62 }]"
    design.write_text(f"{settings}{area} {pad} }}\n")
    # The pad already has the soil depth it needs after the clear.
    dirt = {"block": "minecraft:dirt", "properties": {}}
    original = changed_capture(site, seed, {CELL: NATURAL, (5, -63, 5): dirt})
    inputs = "--registry", original_registry, "--snapshot", original
    accept_fixture(site, solve_example(ae, site, inputs), "grade", "solved", "earthworks")
    changes = plan(ae, site, inputs)
    assert changes == {CELL: AIR}, changes
    cut = changed_capture(site, original, changes)
    design.write_text(f"{settings}{area} }}\n")

    registry["blocks"][NATURAL["block"]]["states"] = {
        "default": {"variant": "plain"},
        "properties": {"variant": ["plain", "rough"]},
    }
    changed_registry = save_capture(registries, registry)
    return original_registry, changed_registry, cut


def verify(ae, site):
    original_registry, changed_registry, cut = cut_natural_block(ae, site)
    saved = [(site / path).read_bytes() for path in (SOLUTION, GROUND)]
    incompatible = "--registry", changed_registry, "--snapshot", cut
    result = run(
        ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork",
        *incompatible, expect=1,
    )[-1]["result"]
    assert result["outcome"] == "stopped" and result["edit"] is None and not result["files"], result
    (stop,) = result["report"]["stops"]
    assert stop["box"] == {"min": list(CELL), "max": list(CELL)}, stop
    assert "The Engine could not check support" in stop["reason"], stop
    assert "Invalid exact replacement state" in stop["reason"], stop
    assert NATURAL["block"] in stop["reason"], stop
    assert [(site / path).read_bytes() for path in (SOLUTION, GROUND)] == saved

    compatible = "--registry", original_registry, "--snapshot", cut
    accept_fixture(site, solve_example(ae, site, compatible), "grade", "solved", "earthworks")
    assert_stale_plan(ae, site, incompatible)
    restored = plan(ae, site, compatible)
    assert restored == {CELL: NATURAL}, restored
    readback = changed_capture(site, cut, restored)
    completed = "--registry", original_registry, "--snapshot", readback
    accept_fixture(site, solve_example(ae, site, completed), "grade", "solved", "earthworks")
    assert plan(ae, site, completed) == {}, "completed restoration should emit no writes"


if __name__ == "__main__":
    runtime, target = map(Path, sys.argv[1:])
    with light_runtime(runtime) as light, private_site(target) as site:
        verify(light / "ae", site)
    print("The original schema restores exactly. The incompatible schema stops before acceptance.")
