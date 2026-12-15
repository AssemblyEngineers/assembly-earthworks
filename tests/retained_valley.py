"""Retire planting while retaining the valley that the planting covered."""

import argparse
from pathlib import Path

from fixture import assert_stale_plan, solved_payload
from fixture_publication import private_site
from planting_history import (
    AIR,
    BIRCH_LOG,
    GROUND,
    OAK_LOG,
    Grove,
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
        design = site / "grade.ae"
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


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    verify(args.runtime, args.fixture)
    print("retained valley: passed")
