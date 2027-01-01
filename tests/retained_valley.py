"""Retire planting while retaining the valley that the planting covered."""

import argparse
from pathlib import Path

from fixture import assert_stale_plan, run_studio_preview, solved_payload
from fixture_java import light_runtime
from fixture_publication import private_site
from fixture_world import assembly
from planting_history import (
    AIR,
    BIRCH_LOG,
    GROUND,
    OAK_LEAVES,
    OAK_LOG,
    Grove,
    leaf,
    refused_solve,
    state,
    verify_refusal,
    verify_replay,
)


def verify(runtime, target):
    with private_site(target) as site:
        grove = Grove(runtime / "ae", site.resolve(strict=True), cut=True, water=False)
        grove.design(plant=True)
        initial = grove.capture({})
        grove.accept(initial)
        planted = grove.plan(initial)
        assert {cell: planted.get(cell) for cell in grove.plants} == grove.plants, planted
        verify_replay(grove, planted, grove.plants)

        store = site / GROUND
        planted_ground = store.read_bytes()
        design = assembly(site) / "grade.ae"
        design.write_text(design.read_text().replace("replant = match", "replant = none"))
        grove.log_default(OAK_LOG, "x")
        for edit in (state(OAK_LOG, axis="x"), state(BIRCH_LOG, axis="y"), AIR):
            verify_refusal(grove, planted, grove.trunk, edit)

        present = grove.capture(planted)
        grove.accept(present)
        guarded = solved_payload(site, "grade", "solved")
        assert guarded.startswith(b"AEWS\7"), guarded[:5]
        guarded_ground = store.read_bytes()
        store.write_bytes(planted_ground)
        stop = refused_solve(grove, present)
        assert "Saved ground could not be loaded with the Saved solution" in stop["reason"], stop
        store.write_bytes(guarded_ground)
        retired = grove.plan(present)
        assert retired == dict.fromkeys(grove.plants, AIR), retired

        grove.accept(present)
        assert solved_payload(site, "grade", "solved") == guarded
        assert grove.plan(present) == retired
        rotated = grove.capture(planted | {grove.trunk: state(OAK_LOG, axis="x")})
        assert_stale_plan(grove.ae, site, rotated)
        verify_refusal(grove, planted, grove.trunk, state(OAK_LOG, axis="x"))

        applied = grove.capture(planted | retired)
        grove.accept(applied)
        ordinary = solved_payload(site, "grade", "solved")
        assert ordinary.startswith(b"AEWS\3"), ordinary[:5]
        assert grove.plan(applied) == {}
        grove.accept(applied)
        assert solved_payload(site, "grade", "solved") == ordinary
        verify_refusal(grove, planted | retired, grove.trunk, state(OAK_LOG, axis="y"))


def verify_leaf_supported_by_retained_log(runtime, target):
    with private_site(target) as site:
        grove = Grove(runtime / "ae", site, cut=True, water=False)
        retained = (4, -59, 4)
        cut_leaf = (4, -59, 5)
        # Restoring this separate tree gives the guarded solve a leaf prediction of its own.
        original_tree = {
            (7, -58, 2): state(OAK_LOG, axis="z"),
            (7, -57, 2): leaf(1, waterlogged="true"),
        }
        grove.originals[grove.index(retained)] = state(OAK_LOG, axis="x")
        grove.originals[grove.index((10, -57, 9))] = AIR
        for cell, original in original_tree.items():
            grove.originals[grove.index(cell)] = original
        design = assembly(site) / "grade.ae"
        # The first keep blocks the crown of a competing planting. The second protects the
        # retained log, the only source of distance 1 at the cut leaf.
        design.write_text("""
earthwork grade {
  areas = [{ box = { min = [1,-64,1] max = [8,-52,8] } }]
  keep = [
    { box = { min = [3,-58,5] max = [3,-58,6] } },
    { box = { min = [4,-59,4] max = [4,-59,4] } }
  ]
  cut_slope = 2 fill_slope = 2
  clear = all
  fits = [crest] replant = match replant_slope = 2
  replant_from = { min = [10,-59,9] max = [12,-57,9] }
}
landform crest {
  shape = valley points = [[5,0,5],[5,0,6]] height = 2 width = 3
}
""".lstrip())
        initial = grove.capture({})
        grove.accept(initial)
        planted = grove.plan(initial)
        assert planted[cut_leaf] == leaf(1), planted
        assert retained not in planted
        cleared_tree = {cell: planted.get(cell) for cell in original_tree}
        assert cleared_tree == dict.fromkeys(original_tree, AIR), cleared_tree
        ground = site / GROUND
        assert ground.read_bytes().startswith(b"AEGS\6")
        assert_stale_plan(grove.ae, site, grove.capture({retained: AIR}))

        retirement_design = design.read_text().replace("replant = match", "replant = none")
        design.write_text(retirement_design.replace("clear = all", "clear = changed"))
        # The path via the planted trunk has length 2, so legacy replay would infer distance 2.
        verify_refusal(grove, planted, cut_leaf, leaf(2))
        present = grove.capture(planted)
        grove.accept(present)
        guarded = solved_payload(site, "grade", "solved")
        assert guarded.startswith(b"AEWS\7"), guarded[:5]
        assert ground.read_bytes().startswith(b"AEGS\6")
        retired = grove.plan(present)
        retired_planting = {
            cell: AIR for cell, block in planted.items() if block["block"] in (OAK_LOG, OAK_LEAVES)
        }
        assert retired == retired_planting | original_tree, retired
        run_studio_preview(runtime, site, site.parent, "RetainedValleyPreview", ground)

        grove.accept(present)
        assert solved_payload(site, "grade", "solved") == guarded
        assert grove.plan(present) == retired


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    with light_runtime(args.runtime) as light:
        verify(light, args.fixture)
        verify_leaf_supported_by_retained_log(light, args.fixture)
    print("retained valley: passed")
