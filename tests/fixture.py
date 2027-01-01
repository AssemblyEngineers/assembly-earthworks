"""Independent golden payload, a one-chunk offline site, and real ae plan assertions."""

import functools
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile, ZipInfo

from fixture_acceptance import accept_fixture, accept_review
from fixture_capture import (
    canonical,
    changed_capture,
    crossing_world,
    planned_changes,
    replaced_states,
    world,
    save_capture,
)
from fixture_java import light_runtime
from fixture_parallel import on_private_site, run_checks
from fixture_publication import private_site, staging_site
from fixture_runtime import (
    PACK_DIGEST,
    ROOT,
    physics_pack,
    sha,
    validate_runtime,
)
from fixture_session import presentation_replies
from fixture_world import (
    LOCK,
    assembly,
    binding_table,
    command,
    declaration,
    declaration_files,
    declare,
    full,
    state,
    within,
)
from gate_offline import verify_combined_history, verify_house_in_the_way

FIXTURE = ROOT / "fixture"


def word(n):
    return struct.pack(">i", n)


def golden(*, record_defaults=True):
    # The deliberately small file is hand specified, not output of a terrain solver or SolvedWriter.
    areas = "  areas = [\n    { box = { min = [4, -64, 4] max = [10, -56, 10] } }\n  ]\n"

    def members(values):
        return {key: f"  {key} = {value}\n" for key, value in values.items()}

    own = dict(members({"fits": "[berm]", "edges": "[line]"}), areas=areas)
    berm = members({"height": "1", "shape": "hill", "points": "[[4, 0, 4], [8, 0, 4], [7, 0, 8]]"})
    line = members({"points": "[[4, 0, 4], [8, 0, 4]]", "level": "-61"})
    payload = b"AEWS\1" + hashlib.sha256(canonical({"members": own})).digest()
    for target in (berm, line):
        payload += (
            word(1) + hashlib.sha256(canonical({"members": target, "data_files": {}})).digest()
        )
    payload += word(1) + b"\x0eminecraft:dirt" + word(0)
    columns = [(5, 5, -61, -60, 0), (9, 9, -61, -62, 0)]
    payload += (
        word(len(columns))
        + b"".join(struct.pack(">iiiii", *col) for col in columns)
        + word(0)
        + word(0)
    )
    payload += struct.pack(">I", zlib.crc32(payload))
    settings = [
        [k, "INTEGER", "OPTIONAL", [], [], ["absent"]]
        for k in ["bench_every", "bench_width", "edge_smooth", "shore_blend", "shore_hold"]
    ]
    settings += [[k, "NUMBER", "OPTIONAL", [], [], ["absent"]] for k in ["cut_slope", "fill_slope"]]
    settings += [
        [k, "CHOICE", "OPTIONAL", v, [], ["absent"]]
        for k, v in [("clear", ["changed", "all"]), ("replant", ["match", "none"])]
    ]
    settings += [
        [
            "extra_natural",
            "RECORDS",
            "OPTIONAL",
            [],
            [["block", "RESOURCE_ID", "REQUIRED", [], []]],
            ["absent"],
        ]
    ]
    constraints = {
        "bounds": [[0, -64, 0], [15, 8, 15]],
        "protections": [],
        "member": "solved",
        "groups": [["earthworks", "earthworks", True, sorted(settings)]],
    }
    # These hand-specified cells use no defaults and inherit no settings. A missing list would
    # leave the Engine unable to tell which were used, making the solution stale.
    if record_defaults:
        constraints["settingDefaults"] = []
    constraints["inheritance"] = []
    context = canonical(constraints)
    return b"AEJOBDAT\1" + word(len(context)) + context + payload


# Ends a command that hangs. The checks run side by side, on GitHub with four cores between them, so
# this is far more than one takes when nothing else runs.
TIMEOUT = 600


def run(ae, site, *args, expect=0):
    result = subprocess.run(
        [str(ae), "--json", *command(args)],
        cwd=site,
        capture_output=True,
        text=True,
        timeout=TIMEOUT,
        check=False,
    )
    if result.returncode != expect:
        raise AssertionError(
            f"{args}: wanted {expect}, got {result.returncode}\n{result.stdout}\n{result.stderr}"
        )
    return [json.loads(line) for line in result.stdout.splitlines()]


def waits_for(event, *names):
    """Whether a plan was refused only for the first solves of the named elements."""
    found = [(f["code"], f["cause"], f["name"]) for f in event.get("findings", [])]
    return (
        event["event"] == "refused"
        and event["reason"] == "needs_solve"
        and found == [("AE3005", "absent", full(name)) for name in names]
    )


def selectors(site, backing):
    registry, snapshot = world(site, backing)
    return ("--registry", registry, "--snapshot", snapshot)


def seed_example(ae, site):
    """Accept the real worker's solution and the ground it captured as one pair."""
    inputs = selectors(site, "stone")
    solved = solve_example(ae, site, inputs)
    accept_fixture(site, solved, "grade", "solved", "earthworks")
    plan = run(ae, site, "plan", *inputs)[-1]
    assert plan["event"] == "finished" and not plan["findings"], plan
    shutil.rmtree(site / plan["path"])
    shutil.rmtree(state(site) / "jobs" / solved["job"])


def solve_example(ae, site, inputs):
    result = run(
        ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork", *inputs
    )[-1]["result"]
    assert result["outcome"] == "done" and result["edit"] and not result["report"]["stops"], result
    return result


def verify_pad_stop(ae, site):
    """A pad at the area boundary stops with a builder sentence and exact heights."""
    design = assembly(site) / "grade.ae"
    original = design.read_bytes()
    edited = original.replace(b"min = [6, -64, 6]", b"min = [4, -64, 6]")
    assert edited != original
    design.write_bytes(edited)
    try:
        result = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *selectors(site, "stone"),
            expect=1,
        )[-1]["result"]
        assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], result
        (stop,) = result["report"]["stops"]
        assert stop["reason"] == (
            "Pad 1's level -60 would move ground at the edge of Area 1, which must stay at Y -61."
        ), stop
        assert stop["box"] == {"min": [4, -60, 6], "max": [4, -60, 6]}, stop
        assert stop["subject"] == {
            "element": full("grade"),
            "member": "pads",
            "row": 0,
            "field": "level",
        }, stop
        print("Pad stop:", json.dumps(stop, sort_keys=True))
    finally:
        design.write_bytes(original)


def verify_area_floor_stop(ae, site):
    """A write below the area's floor names its box and the heights involved."""
    design = assembly(site) / "grade.ae"
    original = design.read_bytes()
    edited = original.replace(b"min = [4, -64, 4]", b"min = [4, -61, 4]")
    assert edited != original
    design.write_bytes(edited)
    try:
        event = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *selectors(site, "stone"),
            expect=1,
        )[-1]
        result = event["result"]
        assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], result
        (stop,) = result["report"]["stops"]
        assert (
            stop["reason"] == "The terrain change at Y -63 is below Area 1, which starts at Y -61."
        ), stop
        assert stop["box"] == {"min": [5, -63, 5], "max": [5, -63, 5]}, stop
        assert stop["subject"] == {
            "element": full("grade"),
            "member": "areas",
            "row": 0,
            "field": "box",
        }, stop
        print("Area floor stop:", json.dumps(event, sort_keys=True))
    finally:
        design.write_bytes(original)


def verify_retired_write_floor_stop(ae, site):
    """An Area floor can block a pending restoration, but intact ground needs no restoration."""
    design = assembly(site) / "grade.ae"
    original = design.read_bytes()
    repaired = (
        original.replace(b"min = [6, -64, 6]", b"min = [4, -64, 6]").replace(
            b"level = -60", b"level = -61"
        )
    ) + b"\nsettings earthworks { bench_every = 4 }\n"
    assert repaired != original
    inputs = selectors(site, "stone")
    plan = run(ae, site, "plan", *inputs)[-1]
    assert plan["event"] == "finished" and not plan["findings"], plan
    applied = changed_capture(site, inputs[-1], planned_changes(site / plan["path"]))
    applied_inputs = (*inputs[:-1], applied)
    try:
        design.write_bytes(repaired)
        solve_example(ae, site, applied_inputs)
        design.write_bytes(repaired.replace(b"min = [4, -64, 4]", b"min = [4, -61, 4]"))
        solve_example(ae, site, inputs)
        event = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *applied_inputs,
            expect=1,
        )[-1]
        result = event["result"]
        assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], result
        (stop,) = result["report"]["stops"]
        assert stop["reason"] == (
            "The terrain change at Y -63 is below Area 1, which starts at Y -61."
            " Details: history write outside areas or inside keep/protection."
        ), stop
        assert stop["box"] == {"min": [5, -63, 5], "max": [5, -63, 5]}, stop
        assert stop["subject"] == {
            "element": full("grade"),
            "member": "areas",
            "row": 0,
            "field": "box",
        }, stop
        print("Retired write floor stop:", json.dumps(event, sort_keys=True))
    finally:
        design.write_bytes(original)


def verify_legacy_ground_recovery(ae, source):
    """Archive real v1-shaped history on an isolated site that never applied its solve."""
    with tempfile.TemporaryDirectory() as tmp:
        site = Path(tmp) / "site"
        shutil.copytree(source, site)
        ground = assembly(site) / "data/stores/earthworks/grade/ground.aeground"
        solution = assembly(site) / "data/solved/grade.solved"
        saved_ground = ground.read_bytes()
        saved_solution = solution.read_bytes()
        assert saved_ground.startswith(b"AEGS\4")
        body = b"AEGS\1\5grade" + saved_ground[5:-4]
        old_ground = body + struct.pack(">I", zlib.crc32(body))

        # `ae` looks for ground of the old format in the assembly, beside the designs that use it.
        legacy = assembly(site) / ".ae/stores/earthworks/grade.aeground"
        legacy.parent.mkdir(parents=True)
        legacy.write_bytes(old_ground)
        ground.unlink()
        ground.parent.rmdir()
        ground.parent.parent.rmdir()
        solution.unlink()

        inputs = selectors(site, "stone")
        refused = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *inputs,
            expect=1,
        )[-1]
        assert refused["event"] == "refused" and refused["result"] is None, refused
        assert any(finding["code"] == "AE8027" for finding in refused["findings"]), refused
        archive = assembly(site) / ".ae/earthworks-saved-ground-archive"
        command = (
            "test ! -e .ae/earthworks-saved-ground-archive && "
            "test ! -L .ae/earthworks-saved-ground-archive && "
            "mv .ae/stores/earthworks .ae/earthworks-saved-ground-archive"
        )
        archive.mkdir()
        folder = assembly(site)
        assert subprocess.run(["sh", "-c", command], cwd=folder, check=False).returncode != 0
        assert legacy.read_bytes() == old_ground
        archive.rmdir()
        subprocess.run(["sh", "-c", command], cwd=folder, check=True)
        assert (archive / legacy.name).read_bytes() == old_ground and not legacy.exists()

        result = solve_example(ae, site, inputs)
        accept_fixture(site, result, "grade", "solved", "earthworks")
        assert ground.read_bytes() == saved_ground and solution.read_bytes() == saved_solution
        print(
            "Legacy saved ground: v1 archive retained; first solve regenerated the same current pair"
        )


def survey(store):
    """The saved ground's survey, read independently of the writer: column to intact top."""
    assert store.startswith(b"AEGS\4"), store[:5]
    assert zlib.crc32(store[:-4]) == struct.unpack(">I", store[-4:])[0]
    (count,) = struct.unpack(">i", store[45:49])
    rows = [struct.unpack_from(">iiiiB", store, 49 + 17 * i) for i in range(count)]
    assert rows == sorted(rows), rows
    assert all(flags in range(4) for _, _, _, _, flags in rows), rows
    return {(x, z): y for x, z, y, _, _ in rows}


def verify_survey(ae, source):
    """The saved ground records every column of every area, also those no write touches."""
    seeded = survey((assembly(source) / "data/stores/earthworks/grade/ground.aeground").read_bytes())
    assert seeded == {(x, z): -61 for x in range(4, 11) for z in range(4, 11)}, seeded
    with tempfile.TemporaryDirectory() as tmp:
        site = Path(tmp) / "site"
        shutil.copytree(source, site)
        design = assembly(site) / "grade.ae"
        edited = (
            design.read_text()
            .replace(
                "[10, -56, 10] } }\n  ]\n",
                "[10, -56, 10] } },\n    { box = { min = [11, -64, 11] max = [12, -52, 12] } }\n  ]\n",
            )
            .replace(
                "level = -60 }\n  ]",
                "level = -60 },\n    { box = { min = [11, -64, 11] max = [11, -56, 12] } level = -61 }\n  ]",
            )
        )
        assert edited.count("[11, -64, 11]") == 2, edited
        design.write_text(edited)
        result = solve_example(ae, site, selectors(site, "stone"))
        accept_fixture(site, result, "grade", "solved", "earthworks")
        surveyed = survey((assembly(site) / "data/stores/earthworks/grade/ground.aeground").read_bytes())
        area_two = {column: y for column, y in surveyed.items() if column[0] >= 11}
        assert area_two == {(11, 11): -61, (11, 12): -61, (12, 11): -61, (12, 12): -61}, surveyed
        assert len(surveyed) == 49 + 4, surveyed
        print("Saved ground survey: Area 2 recorded although its pad keeps the ground")


def assert_stale_plan(ae, site, inputs):
    plans = state(site) / "plans"
    before = set(plans.glob("p-*"))
    event = run(ae, site, "plan", *inputs, expect=1)[-1]
    assert event["event"] == "refused" and event["reason"] == "needs_solve", event
    assert any(
        f["code"] == "AE3005"
        and f["cause"] == "stale"
        and f["name"] == full("grade")
        and f["standing"] == "pending"
        for f in event["findings"]
    ), event
    assert "path" not in event and set(plans.glob("p-*")) == before, event


def verify_example(ae, site):
    assert (assembly(site) / "data/stores/earthworks/grade/ground.aeground").is_file()
    design = assembly(site) / "grade.ae"
    original = design.read_text()
    edited = original.replace("max = [10, -56, 10]", "max = [10, -56, 12]")
    assert edited != original
    design.write_text(edited)
    inputs = selectors(site, "stone")
    assert_stale_plan(ae, site, inputs)
    solve_example(ae, site, inputs)


def with_extra_byte(solution):
    """A solved file whose payload breaks its format under a checksum that is right."""
    start = 13 + struct.unpack_from(">I", solution, 9)[0]
    payload = solution[start:-4] + b"\0"
    return solution[:start] + payload + struct.pack(">I", zlib.crc32(payload))


def damaged_solution(solution, damage):
    """A solved file with its payload damaged, after the job data prefix that the Engine wrote."""
    start = 13 + struct.unpack_from(">I", solution, 9)[0]
    payload = bytearray(solution[start:])
    assert payload.startswith(b"AEWS"), payload[:5]
    if damage == "later version":
        payload[4] = 10
        payload[-4:] = struct.pack(">I", zlib.crc32(payload[:-4]))
    else:
        payload[len(payload) // 2] ^= 1
    return solution[:start] + bytes(payload)


def saved_for(ground, solution):
    """Saved ground with the digest of a solved file, as the version that wrote that file saves it."""
    start = 13 + struct.unpack_from(">I", solution, 9)[0]
    body = ground[:5] + hashlib.sha256(solution[start:]).digest() + ground[37:-4]
    return body + struct.pack(">I", zlib.crc32(body))


def supersede(site, solution, store):
    """Leaves the pair that a later version would, as after a downgrade."""
    later = damaged_solution(solution.read_bytes(), "later version")
    store.write_bytes(saved_for(store.read_bytes(), later))
    write_recorded(site, solution, later)


def verify_unreadable_solution(ae, source):
    """A solved file that cannot be read is stale, so a solve replaces it and no file is deleted.

    A file of a later version is whole, so beside the ground of another solve it stops. A second
    earthwork solves once the damaged one has, and the plan comes out as it did before the
    damage. When both files are unreadable, as after a downgrade, the stale review set solves
    both. The ground saved with a file is still read, and stops the solve when it is damaged too.
    """
    with tempfile.TemporaryDirectory() as tmp:
        site = Path(tmp) / "site"
        shutil.copytree(source, site)
        (assembly(site) / "yard.ae").write_text(
            "earthwork yard {\n"
            "  areas = [{ box = { min = [11, -64, 11] max = [15, -56, 15] } }]\n"
            "  pads = [{ box = { min = [13, -64, 13] max = [13, -56, 13] } level = -60 }]\n"
            "  replant = none\n}\n"
        )
        inputs = selectors(site, "stone")
        solution = assembly(site) / "data/solved/grade.solved"
        store = assembly(site) / "data/stores/earthworks/grade/ground.aeground"

        def solve(element, capture, expect=0):
            return run(
                ae, site, "solve", element, "--component", "earthworks", "--solver", "earthwork",
                *inputs[:-1], capture, expect=expect,
            )[-1]["result"]

        def solve_and_accept(element, capture):
            result = solve(element, capture)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(site, result, element, "solved", "earthworks")

        def solve_stale(capture):
            """Solve what is out of date as one review set, and accept each proposal."""
            event = run(ae, site, "solve", "--stale", *inputs[:-1], capture)[-1]
            assert event["event"] == "finished", event
            offers = []
            for result in event["review"]:
                name = Path(result["edit"]["documentChanges"][0]["newUri"]).stem
                assert not result["report"]["stops"], result
                offers.append((result, name, "solved", "earthworks"))
            accept_review(site, offers)
            return sorted(name for _, name, _, _ in offers)

        def planned(capture):
            event = run(ae, site, "plan", *inputs[:-1], capture)[-1]
            assert event["event"] == "finished", event
            findings = sorted((f["code"], f["name"]) for f in event["findings"])
            return planned_changes(site / event["path"]), findings

        solve_and_accept("yard", inputs[-1])
        solve_and_accept("grade", inputs[-1])

        first = store.read_bytes()
        design = assembly(site) / "grade.ae"
        text = design.read_text()
        design.write_text(
            text.replace(
                "level = -60 }\n",
                "level = -60 },\n    { box = { min = [9, -64, 9] max = [9, -56, 9] } level = -60 }\n",
            )
        )
        assert design.read_text() != text, text
        solve_and_accept("grade", inputs[-1])
        later = damaged_solution(solution.read_bytes(), "later version")
        write_recorded(site, solution, later)
        store.write_bytes(first)
        assert_stale_plan(ae, site, inputs)
        stopped = solve("grade", inputs[-1], expect=1)
        assert stopped["outcome"] == "stopped" and not stopped["edit"], stopped
        (stop,) = stopped["report"]["stops"]
        assert stop["reason"].startswith(
            "Restore the Saved solution and Saved ground accepted for the last applied plan."
        ), stop
        assert "could not be loaded with the Saved solution." in stop["reason"], stop
        print("unreadable solution: a later version beside the ground of an earlier solve stops")
        design.write_text(text)
        solution.unlink()
        store.unlink()
        solve_and_accept("grade", inputs[-1])

        changes, _ = planned(inputs[-1])
        assert changes, "the example must have a plan to compare"
        applied = changed_capture(site, inputs[-1], changes)

        for capture, when in ((inputs[-1], "before the plan"), (applied, "over the applied plan")):
            # What an intact solve of this design on this capture plans. On a changed capture both
            # solutions are stale already.
            solve_stale(capture)
            expected = planned(capture)
            for damage in ("later version", "changed byte"):
                if damage == "later version":
                    supersede(site, solution, store)
                else:
                    damaged = damaged_solution(solution.read_bytes(), damage)
                    write_recorded(site, solution, damaged)
                assert_stale_plan(ae, site, (*inputs[:-1], capture))
                solve_and_accept("grade", capture)
                solve_and_accept("yard", capture)
                assert planned(capture) == expected, damage
                print(
                    f"unreadable solution: a {damage} {when} solves again to the same"
                    f" {len(expected[0])} changes, findings {expected[1]}"
                )

            supersede(site, solution, store)
            supersede(
                site,
                assembly(site) / "data/solved/yard.solved",
                assembly(site) / "data/stores/earthworks/yard/ground.aeground",
            )
            assert solve_stale(capture) == ["grade", "yard"]
            assert planned(capture) == expected
            print(f"unreadable solution: two of a later version {when} solve as the stale set")

        supersede(site, solution, store)
        ground = store.read_bytes()
        store.write_bytes(ground[:-1] + bytes([ground[-1] ^ 1]))
        stopped = solve("grade", applied, expect=1)
        assert stopped["outcome"] == "stopped" and not stopped["edit"], stopped
        (stop,) = stopped["report"]["stops"]
        assert stop["reason"].startswith(
            "Restore the Saved solution and Saved ground accepted for the last applied plan."
        ), stop
        assert "The Saved ground is damaged." in stop["reason"], stop
        store.unlink()
        solution.unlink()
        solve_and_accept("grade", applied)
        print("damaged saved ground: stops until both files are restored or deleted")


def bind(site, entries):
    """Record which element each solved file is for, as accepting a solve does."""
    table = binding_table(site)
    table.write_bytes(canonical({**json.loads(table.read_bytes()), **entries}))


def write_recorded(site, path, content):
    """Write a solved file with its digest in the table, as if accepting a solve had written it.

    A world calls a file stale on any bytes that the table does not record, before anything reads
    them. Recording them leaves the judgment of the content to what reads it.
    """
    path.write_bytes(content)
    name = path.relative_to(assembly(site)).as_posix()
    entry = json.loads(binding_table(site).read_bytes())[name]
    bind(site, {name: {**entry, "file": "sha256:" + sha(content)}})


def restore_golden_design(site):
    """The old hand-written payload is for lowerer tests, never a saved interactive solve."""
    shutil.copyfile(assembly(FIXTURE) / "grade.ae", assembly(site) / "grade.ae")
    golden_solution = assembly(FIXTURE) / "data/solved/grade.solved"
    shutil.copyfile(golden_solution, assembly(site) / "data/solved/grade.solved")
    shutil.rmtree(assembly(site) / "data/stores")
    bind(site, json.loads(binding_table(FIXTURE).read_bytes()))


def studio_part(component):
    """Check that the published Studio entry names a class in the jar Studio will load."""
    with ZipFile(BytesIO(component)) as archive:
        entry = json.loads(archive.read("component.json")).get("studio", {}).get("entry")
        if not isinstance(entry, str) or not entry:
            raise ValueError("The Earthworks component is missing studio.entry")
        nested = archive.read("META-INF/assembly/studio.jar")
    with ZipFile(BytesIO(nested)) as module:
        if entry.replace(".", "/") + ".class" not in module.namelist():
            raise ValueError(f"Studio entry {entry} is absent from the nested Studio jar")
    return nested


def install(runtime, jar, target):
    """Validate the local component and its solve before publishing the offline site."""
    validate_runtime(runtime)
    if golden() != (assembly(FIXTURE) / "data/solved/grade.solved").read_bytes():
        raise ValueError("The hand-written golden fixture changed")
    component = jar.read_bytes()
    digest = sha(component)
    pack = physics_pack(runtime)
    declared = declaration(FIXTURE)
    with staging_site(target, ROOT / "build/fixture", declared) as staging:
        for source in (*declaration_files(FIXTURE), state(FIXTURE) / "format.json"):
            copy = staging / source.relative_to(FIXTURE)
            copy.parent.mkdir(exist_ok=True)
            shutil.copyfile(source, copy)
        shutil.copyfile(FIXTURE / "example/grade.ae", assembly(staging) / "grade.ae")
        run(runtime / "ae", staging, "component", "add", "--file", str(pack), "--file", str(jar))
        expected = {
            "earthworks": "sha256:" + digest,
            "vanilla_1_20_1": "sha256:" + PACK_DIGEST,
        }
        if json.loads((staging / LOCK).read_text()).get("components") != expected:
            raise ValueError("The component lock does not match the requested jars")
        for name, fingerprint in expected.items():
            expected_hash = fingerprint.removeprefix("sha256:")
            installed = state(staging) / "components" / (expected_hash + ".jar")
            if sha(installed.read_bytes()) != expected_hash:
                raise ValueError(f"The installed {name} component differs from the requested jar")
        studio_part(component)
        seed_example(runtime / "ae", staging)
    print("component", digest, "fixture", target)


def hashes(directory):
    return {
        str(p.relative_to(directory)): sha(p.read_bytes())
        for p in sorted(directory.rglob("*"))
        if p.is_file()
    }


CROSSING_COLUMNS = [(4, 5), (5, 5), (4, 6), (5, 6)]
OPENING_FROM, OPENING_TO = -62, -60
CROSSING_INTACT_TOP = -61


def solved_payload(site, element, member):
    """The payload of an accepted solution, after the job data prefix."""
    encoded = (assembly(site) / "data/solved" / (element + "." + member)).read_bytes()
    assert encoded.startswith(b"AEJOBDAT\1"), encoded[:9]
    return encoded[13 + struct.unpack_from(">I", encoded, 9)[0] :]


def build_formation_example(
    javac, site, scratch, extension_api, authoring_api, earthworks_authoring
):
    """Compile the sample with separate classpaths and package its descriptor verbatim.

    The sample compiles against the published Earthworks authoring jar, as a dependent does, so
    that jar has to be the one the installed component ships.
    """
    sample = ROOT / "fixtures/grade-markers"
    descriptor = (sample / "component.json").read_bytes()
    kind_source = sample / "engine/src/main/java/markers/MarkerKind.java"
    author_source = sample / "authoring/src/main/java/markers/authoring/MarkerAuthor.java"

    lock = json.loads((site / LOCK).read_text())
    digest = lock["components"]["earthworks"].removeprefix("sha256:")
    with ZipFile(state(site) / "components" / (digest + ".jar")) as component:
        shipped = component.read("META-INF/assembly/authoring.jar")
    if earthworks_authoring.read_bytes() != shipped:
        raise ValueError(
            "The published Earthworks authoring jar differs from the installed component's"
        )

    for source, dependencies in (
        (kind_source, (extension_api,)),
        (author_source, (extension_api, authoring_api, earthworks_authoring)),
    ):
        classpath = os.pathsep.join(map(str, dependencies))
        subprocess.run(
            [
                javac, "--release", "25", "-encoding", "UTF-8", "-Xlint:all", "-Werror",
                "-cp", classpath, "-d", scratch, source,
            ],
            check=True,
            timeout=TIMEOUT,
        )

    authoring = BytesIO()
    author_class = "markers/authoring/MarkerAuthor.class"
    with ZipFile(authoring, "w") as jar:
        jar.writestr(ZipInfo(author_class), (scratch / author_class).read_bytes())
    component = scratch / "grade_markers.jar"
    kind_class = "markers/MarkerKind.class"
    with ZipFile(component, "w") as jar:
        jar.writestr(ZipInfo("component.json"), descriptor)
        jar.writestr(ZipInfo(kind_class), (scratch / kind_class).read_bytes())
        jar.writestr(ZipInfo("META-INF/assembly/authoring.jar"), authoring.getvalue())
    return component


def verify_formation_example(
    runtime, target, extension_api, authoring_api, earthworks_authoring
):
    """Fit only accepted marker heights and plan the station at the documented elevation."""
    with private_site(target) as site:
        scratch = site.parent
        shutil.rmtree(assembly(site) / "data")
        config = site / "world.ae"
        config.write_text(
            config.read_text().replace('["earthworks"]', '["earthworks", "grade_markers"]')
        )
        ae = runtime / "ae"
        component = build_formation_example(
            runtime / "jdk/bin/javac",
            site,
            scratch,
            extension_api,
            authoring_api,
            earthworks_authoring,
        )
        digest = sha(component.read_bytes())
        run(ae, site, "component", "add", "--file", str(component))
        lock = json.loads((site / LOCK).read_bytes())
        assert lock["components"]["grade_markers"] == f"sha256:{digest}", lock
        installed = state(site) / "components" / f"{digest}.jar"
        assert sha(installed.read_bytes()) == digest, installed
        marker = assembly(site) / "marker.ae"
        marker_design = "grade_marker marker { stations = [[7, -60, 7]] }\n"
        marker.write_text(marker_design)
        (assembly(site) / "grade.ae").write_text(
            "earthwork grade {\n"
            "  areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]\n"
            "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  fits = [marker]\n}\n"
        )
        inputs = selectors(site, "stone")
        offer = run(
            ae, site, "solve", "marker", "--component", "grade_markers", "--solver", "publish", *inputs
        )[-1]["result"]
        assert offer["outcome"] == "done" and offer["refused"] is None, offer
        assert not (assembly(site) / "data/solved/marker.formation").exists(), offer

        verify_formation_stop(ae, site, inputs, "accept the proposal")
        assert not (assembly(site) / "data").exists()

        accept_fixture(site, offer, "marker", "formation", "grade_markers")
        assert marker.read_text() == marker_design
        payload = solved_payload(site, "marker", "formation")
        assert payload.startswith(b"AEFM\1"), payload[:5]

        grade = solve_example(ae, site, inputs)
        assert not (assembly(site) / "data/solved/grade.solved").exists(), grade
        accept_fixture(site, grade, "grade", "solved", "earthworks")
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished" and not event["findings"], event
        cells = [
            cell
            for path in sorted((site / event["path"] / "cells").glob("*.json"))
            for cell in json.loads(path.read_bytes())
            if cell["kind"] == "write"
        ]
        raises = [cell["at"] for cell in cells if cell["from"]["block"] == "minecraft:air"]
        assert raises == [[7, -60, 7]], cells
        assert {(cell["at"][0], cell["at"][2]) for cell in cells} == {(7, 7)}, cells
        print("Accepted formation planned:", raises[0])

        # Preserve the host's file header so only the formation decoder sees the corruption.
        accepted_grade = assembly(site) / "data/solved/grade.solved"
        accepted_ground = assembly(site) / "data/stores/earthworks/grade/ground.aeground"
        grade_before, ground_before = accepted_grade.read_bytes(), accepted_ground.read_bytes()
        accepted_marker = assembly(site) / "data/solved/marker.formation"
        accepted_marker.write_bytes(accepted_marker.read_bytes()[:-len(payload)] + b"corrupt")
        verify_formation_stop(ae, site, inputs, "cannot be read")
        assert accepted_grade.read_bytes() == grade_before
        assert accepted_ground.read_bytes() == ground_before


def verify_formation_stop(ae, site, inputs, reason):
    result = run(
        ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork",
        *inputs, expect=1,
    )[-1]["result"]
    assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], result
    (stop,) = result["report"]["stops"]
    print("Formation stop:", json.dumps(stop, sort_keys=True))
    assert stop["subject"] == {"element": full("grade"), "member": "fits", "row": 0}, stop
    assert "marker" in stop["reason"] and reason in stop["reason"], stop


def run_studio_preview(runtime, site, scratch, probe, *arguments):
    """Run a preview probe against the Studio part shipped in the site's locked component."""
    lock = json.loads((site / LOCK).read_text())
    digest = lock["components"]["earthworks"].removeprefix("sha256:")
    studio_jar = scratch / "studio.jar"
    component = state(site) / "components" / (digest + ".jar")
    studio_jar.write_bytes(studio_part(component.read_bytes()))
    jdk = runtime / "jdk/bin"
    subprocess.run(
        [jdk / "javac", "-cp", studio_jar, "-d", scratch, ROOT / "tests" / f"{probe}.java"],
        check=True,
        timeout=TIMEOUT,
    )
    classpath = os.pathsep.join((str(scratch), str(studio_jar)))
    solved = assembly(site) / "data/solved/grade.solved"
    return subprocess.check_output(
        [jdk / "java", "-cp", classpath, f"earthworks.studio.{probe}", solved, *arguments],
        text=True,
        timeout=TIMEOUT,
    )


def road_site(ae, target, directory, road_jar):
    """An empty copy of the fixture site that also uses the installed road fixture."""
    site = directory / "site"
    shutil.copytree(target, site)
    for stale in ("grade.ae", "data"):
        path = assembly(site) / stale
        shutil.rmtree(path) if path.is_dir() else path.unlink()
    declare(site, "earthworks_gate", ["earthworks", "roadfixture"])
    run(ae, site, "component", "add", "--file", str(road_jar))
    return site


def declared_at(component, target, api, authoring_api):
    """Copy a component jar, changing only the API levels that its descriptor declares."""
    with ZipFile(component) as source, ZipFile(target, "w") as copy:
        for entry in source.infolist():
            data = source.read(entry)
            if entry.filename == "component.json":
                descriptor = json.loads(data)
                descriptor["api"] = api
                descriptor["authoring"]["api"] = authoring_api
                data = canonical(descriptor)
            copy.writestr(entry, data)
    return target


def verify_older_levels(runtime, target, road_jar):
    """The pinned Engine loads a component that declares earlier patches of both APIs.

    The road fixture's engine part lowers in the plan and its authoring part solves, so both
    declarations are accepted.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        older = declared_at(road_jar, Path(tmp) / "older.jar", "0.5.11", "0.2.0")
        site = road_site(ae, target, Path(tmp), older)
        locked = json.loads((site / LOCK).read_text())["components"]["roadfixture"]
        installed = state(site) / "components" / (locked.removeprefix("sha256:") + ".jar")
        with ZipFile(installed) as jar:
            descriptor = json.loads(jar.read("component.json"))
        levels = (descriptor["api"], descriptor["authoring"]["api"])
        assert levels == ("0.5.11", "0.2.0"), levels
        inputs = selectors(site, "stone")
        (assembly(site) / "road.ae").write_text("fixture_road road { stations = [[7, -60, 7]] }\n")
        result = run(
            ae, site, "solve", "road", "--component", "roadfixture", "--solver", "stations", *inputs
        )[-1]["result"]
        assert result["outcome"] == "done", result
        accept_fixture(site, result, "road", "formation", "roadfixture")

        # The fixture road lowers no forms, so its only finding is that it wrote nothing.
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished", event
        assert [(f["code"], f["name"]) for f in event["findings"]] == [("AE5007", full("road"))], event
        print("older API levels: solved and planned at extension {} and authoring {}".format(*levels))


def verify_dependent_exports(runtime, target, road_jar):
    """Another component's solver reads Earthworks' settings and stops as Earthworks does.

    The road fixture's structure reads the site's vegetation policy for an element of its own kind,
    checks its corner radii and raises a located refusal, all through the installed Earthworks jar.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        inputs = selectors(site, "stone")

        def solve(members, settings="", expect=0):
            (assembly(site) / "gate.ae").write_text(f"fixture_structure gate {{ {members} }}\n{settings}")
            return run(
                ae, site, "solve", "gate", "--component", "roadfixture", "--solver", "structure",
                *inputs, expect=expect,
            )[-1]["result"]

        turn = "points = [[2, -61, 2], [8, -61, 2], [8, -61, 8]]"
        for settings, policy in (
            ("", "clear = changed and replant = match"),
            ("settings earthworks { clear = all replant = none }\n", "clear = all and replant = none"),
        ):
            result = solve(f"{turn} radius = [3]", settings)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            assert result["report"]["summary"] == f"Structure laid with {policy}.", result
            print("dependent solve:", result["report"]["summary"])

        crossing = "points = [[2, -61, 4], [10, -61, 4], [10, -61, 9], [6, -61, 9], [6, -61, 1]]"
        for members, reason, box, subject in (
            (
                f"{turn} radius = [-3]",
                "Corner radius 1 for gate is -3 blocks. Use 0 for a sharp corner or a positive"
                " radius.",
                {"min": [0, -64, 0], "max": [15, 8, 15]},
                {"element": full("gate"), "member": "radius", "row": 0},
            ),
            (
                crossing,
                "The structure's line crosses itself.",
                {"min": [6, -61, 4], "max": [6, -61, 4]},
                {"element": full("gate"), "member": "points"},
            ),
        ):
            result = solve(members, expect=1)
            assert result["outcome"] == "stopped" and not result["edit"] and not result["files"], (
                result
            )
            (stop,) = result["report"]["stops"]
            assert stop == {"reason": reason, "box": box, "subject": subject}, stop
            print("dependent stop:", json.dumps(stop, sort_keys=True))


def verify_opening_crossing(runtime, target, road_jar):
    """A channel crosses a road through a hand-written opening, solved, accepted and planned for real.

    The road's formation file is version 2 with four openings. The grade solution that fits it must
    be version 4, and the runtime must plan it: the loader allow-list, the layered rows with an
    opening and the order of the exact removals and water sources all run in the real runtime.
    The fill count must agree in the solve report, Studio preview and actual plan writes.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        inputs = crossing_world(site)

        stations = [[x, -58, z] for x in range(2, 8) for z in (5, 6)]
        openings = [[x, OPENING_FROM, z] for x, z in CROSSING_COLUMNS]
        (assembly(site) / "road.ae").write_text(
            f"fixture_road road {{ stations = {stations} openings = {openings} opening_to = {OPENING_TO} }}\n"
        )
        road = run(
            ae, site, "solve", "road", "--component", "roadfixture", "--solver", "stations", *inputs
        )[-1]["result"]
        assert road["outcome"] == "done", road
        accept_fixture(site, road, "road", "formation", "roadfixture")
        formation = solved_payload(site, "road", "formation")
        assert formation[:5] == b"AEFM\2", formation[:5]

        (assembly(site) / "grade.ae").write_text(
            "earthwork grade {\n"
            "  areas = [{ box = { min = [1, -64, 1] max = [9, -52, 10] } }]\n"
            "  cut_slope = 3\n  fill_slope = 3\n  replant = none\n  fits = [road, canal]\n}\n"
            # The channel walks south, so its second column is on the right of the walk, to the
            # west: it covers x 4 to 5 and z 4 to 7, as the crossing columns expect.
            "water_body canal { shape = channel points = [[5, 0, 4], [5, 0, 7]] width = 2"
            ' level = -61 depth = 2 shore = "minecraft:sand" }\n'
        )
        grade = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *inputs,
        )[-1]["result"]
        assert grade["outcome"] == "done" and not grade["report"]["stops"], grade
        accept_fixture(site, grade, "grade", "solved", "earthworks")
        payload = solved_payload(site, "grade", "solved")
        assert payload.startswith(b"AEWS\4"), payload[:5]

        event = run(ae, site, "plan", *inputs)[-1]
        # The fixture road lowers no forms, so its only finding is that it wrote nothing.
        assert event["event"] == "finished", event
        assert [(f["code"], f["name"]) for f in event["findings"]] == [("AE5007", full("road"))], event
        manifest = json.loads((site / event["path"] / "manifest.json").read_text())
        assert not manifest["blocking"], manifest
        cells = [
            cell
            for p in sorted((site / event["path"] / "cells").glob("*.json"))
            for cell in json.loads(p.read_bytes())
        ]
        # Under the road each crossing column keeps the opening: the bed is lined, the natural dirt in
        # the band becomes water, the cell above the water is left alone and the roof is filled.
        for x, z in CROSSING_COLUMNS:
            column = {
                cell["at"][1]: cell["to"]["block"]
                for cell in cells
                if cell["kind"] == "write" and cell["at"][0] == x and cell["at"][2] == z
            }
            assert column == {
                -63: "minecraft:sand",
                -62: "minecraft:water",
                -61: "minecraft:water",
                -59: "minecraft:dirt",
                -58: "minecraft:dirt",
            }, (x, z, column)

        # The snapshot is flat. Water and exact clears are at or below the intact ground,
        # so writes above that height count only added terrain.
        planned_fill = sum(
            cell["kind"] == "write" and cell["at"][1] > CROSSING_INTACT_TOP for cell in cells
        )
        summary = re.search(r"\bfill (\d+),", grade["report"]["summary"])
        assert summary, grade["report"]
        authoring_fill = int(summary[1])
        studio_fill = int(run_studio_preview(runtime, site, Path(tmp), "OpeningPreview"))
        assert authoring_fill == studio_fill == planned_fill, (
            f"opening fill: authoring {authoring_fill}, Studio {studio_fill}, plan {planned_fill}"
        )
        print(
            "opening crossing: version 4 solved file planned,",
            len(cells),
            "cell records,",
            planned_fill,
            "fill cells in authoring, Studio and the plan",
        )


PIER_CELLS = [(x, y, 6) for x in (5, 6) for y in range(-62, -58)]
BRICKS = {"block": "minecraft:stone_bricks", "properties": {}}
PLANKS = {"block": "minecraft:oak_planks", "properties": {}}
# The fixture world's dirt reaches Y -61 and everything above it is air.
PIER_ORIGINALS = {
    (x, y, z): {"block": "minecraft:dirt" if y <= -61 else "minecraft:air", "properties": {}}
    for x, y, z in [(x, y, 6) for x in range(5, 9) for y in range(-62, -58)]
}


def moved_pier(east):
    return [(x + east, y, z) for x, y, z in PIER_CELLS]


def verify_dependent_history(runtime, target, road_jar):
    """A dependent's structure keeps the ground it covers and gives it back when it moves.

    The road fixture's pier is solved, accepted and planned, then moved one cell east and solved
    again over its own applied blocks. That plan restores the vacated column to the recorded
    originals. Moved again into a built block it did not write, its solve stops at that cell.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        registry, snapshot = world(
            site, "stone", solids=(BRICKS["block"], PLANKS["block"])
        )

        def inputs(capture):
            return "--registry", registry, "--snapshot", capture

        def solve(east, capture, expect=0):
            cells = json.dumps([list(cell) for cell in moved_pier(east)])
            (assembly(site) / "pier.ae").write_text(f"fixture_pier pier {{ cells = {cells} }}\n")
            return run(
                ae, site, "solve", "pier", "--component", "roadfixture", "--solver", "pier",
                *inputs(capture), expect=expect,
            )[-1]["result"]

        def apply(result, capture):
            accept_fixture(site, result, "pier", "solved", "roadfixture")
            event = run(ae, site, "plan", *inputs(capture))[-1]
            assert event["event"] == "finished" and not event["findings"], event
            return planned_changes(site / event["path"])

        first = solve(0, snapshot)
        assert first["outcome"] == "done", first
        assert first["report"]["summary"] == "Pier of 8 cells; restores 0.", first
        built = apply(first, snapshot)
        assert built == {cell: BRICKS for cell in moved_pier(0)}, built
        store = assembly(site) / "data/stores/roadfixture/pier/ground.aeground"
        assert store.read_bytes().startswith(b"AEGS"), store
        applied = changed_capture(site, snapshot, built)

        second = solve(1, applied)
        assert second["outcome"] == "done", second
        assert second["report"]["summary"] == "Pier of 8 cells; restores 4.", second
        vacated = sorted(set(moved_pier(0)) - set(moved_pier(1)))
        added = sorted(set(moved_pier(1)) - set(moved_pier(0)))
        changes = apply(second, applied)
        expected = {cell: PIER_ORIGINALS[cell] for cell in vacated}
        expected.update({cell: BRICKS for cell in added})
        assert changes == expected, changes
        moved = changed_capture(site, applied, changes)
        print("dependent restoration:", len(vacated), "vacated cells back to their originals")

        blocked = (8, -60, 6)
        obstructed = changed_capture(site, moved, {blocked: PLANKS})
        saved = hashes(assembly(site) / "data")
        stopped = solve(2, obstructed, expect=1)
        assert stopped["outcome"] == "stopped" and not stopped["edit"] and not stopped["files"], (
            stopped
        )
        (stop,) = stopped["report"]["stops"]
        assert stop == {
            "reason": "The planned change cannot replace minecraft:oak_planks with"
            " minecraft:stone_bricks.",
            "box": {"min": list(blocked), "max": list(blocked)},
            "subject": {"element": full("pier"), "member": "solved"},
        }, stop
        assert hashes(assembly(site) / "data") == saved, "a stopped solve changed the accepted pair"
        print("dependent history stop:", json.dumps(stop, sort_keys=True))


def verify_staged_pier(runtime, target, road_jar):
    """A pier is lowered and only the first stage of its plan lands, which holds every write.

    The cells that the plan would have cleared still hold the pier's blocks, so the next solve gives
    them back again. Removing the pier then leaves the ground as it was.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        registry, pristine = world(site, "stone", solids=(BRICKS["block"],))

        def plan(bottom, capture, *arguments):
            """Solves and accepts a pier whose lowest cell is at bottom, then plans it."""
            cells = [] if bottom is None else [[7, y, 6] for y in range(bottom, bottom + 4)]
            (assembly(site) / "pier.ae").write_text(f"fixture_pier pier {{ cells = {json.dumps(cells)} }}\n")
            inputs = "--registry", registry, "--snapshot", capture
            result = run(
                ae, site, "solve", "pier", "--component", "roadfixture", "--solver", "pier", *inputs
            )[-1]["result"]
            accept_fixture(site, result, "pier", "solved", "roadfixture")
            event = run(ae, site, "plan", *inputs, *arguments)[-1]
            assert event["event"] == "finished" and not event["findings"], event
            return site / event["path"]

        def land(directory, capture):
            return changed_capture(site, capture, planned_changes(directory))

        built = land(plan(-60, pristine), pristine)
        staged = plan(-62, built, "--stage", "2")
        units = json.loads((staged / "order.json").read_bytes())["units"]
        stages = json.loads((staged / "stages.json").read_bytes())["stages"]
        assert stages == [2, 2], stages
        first = [tuple(cell) for unit in units[: stages[0]] for cell in unit]
        changes = planned_changes(staged)
        assert [changes[cell] for cell in first] == [BRICKS, BRICKS], (units, changes)
        part = changed_capture(site, built, {cell: changes[cell] for cell in first})

        lowered = land(plan(-62, part), part)
        assert lowered == changed_capture(
            site, pristine, {(7, y, 6): BRICKS for y in range(-62, -58)}
        ), lowered
        removed = land(plan(None, lowered), lowered)
        assert removed == pristine, removed
        print("staged plan: the cells that the second stage would have cleared are given back")


DIRT = {"block": "minecraft:dirt", "properties": {}}
SAND = {"block": "minecraft:sand", "properties": {}}
GRASS_PLANT = {"block": "minecraft:grass", "properties": {}}
# A plant stands on the block below it, and nothing stands on a plant.
PLANT_FAMILY = {
    "mod": "minecraft",
    "states": {"default": {}, "properties": {}},
    "traits": {
        "block_entity": False,
        "replaceable": True,
        "support": [{"direction": "down", "when": {}}],
    },
}
AIR = {"block": "minecraft:air", "properties": {}}
# The abutment's platform holds two blocks of fill over the intact top at Y -61.
ABUTMENT_TOP = -59
ABUTMENT_STATIONS = [[x, ABUTMENT_TOP, z] for x in range(5, 11) for z in range(5, 8)]


def abutment_cells(z):
    """A column from the ground to above the platform, and the lining of an opening beside it."""
    return [(5, y, z) for y in range(-62, -56)] + [(7, y, z) for y in (-62, -61)]


# A plan over blocks that already stand writes nothing. The Earthwork's guarded fill also skips the
# structure's block at a held cell.
STANDING = [("AE5007", full("abutment")), ("AE5007", full("grade")), ("AE5008", full("grade"))]


def answer(payload):
    """A payload with one fit, without that fit's digest and the checksum.

    The Engine digests a fitted element with its solved files, and each file records what its solve
    observed. Solving the structure again over its own blocks changes those observations, so the
    digest changes while everything Earthworks decided stays.
    """
    fits_at = 4 + 1 + 32
    assert struct.unpack_from(">I", payload, fits_at)[0] == 1, payload[:80]
    digest_at = fits_at + 4
    return payload[:digest_at] + payload[digest_at + 32 : -4]


class AbutmentSite:
    """A road fixture site whose earthwork fits an abutment that another component builds."""

    def __init__(self, ae, target, directory, road_jar, families=None):
        self.ae = ae
        self.site = road_site(ae, target, directory, road_jar)
        self.registry, self.pristine = world(
            self.site,
            "stone",
            solids=(BRICKS["block"], PLANKS["block"], SAND["block"]),
            extra={GRASS_PLANT["block"]: PLANT_FAMILY, **(families or {})},
        )
        self.grade()

    def grade(self, fits="[abutment]"):
        (assembly(self.site) / "grade.ae").write_text(
            "earthwork grade {\n"
            "  areas = [{ box = { min = [2,-64,2] max = [13,-52,10] } }]\n"
            f"  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  fits = {fits}\n}}\n"
        )

    def design(self, cells, opening=None, stations=ABUTMENT_STATIONS, emptied=(), clears=()):
        opened = (
            f" openings = {json.dumps([opening])} opening_to = {opening[1] + 1}" if opening else ""
        )
        if emptied:
            opened += f" open = {json.dumps([list(c) for c in emptied])}"
        if clears:
            opened += f" clears = {json.dumps([list(c) for c in clears])}"
        (assembly(self.site) / "abutment.ae").write_text(
            f"fixture_abutment abutment {{ cells = {json.dumps([list(c) for c in cells])}"
            f" stations = {stations}{opened} }}\n"
        )

    def inputs(self, capture):
        return "--registry", self.registry, "--snapshot", capture

    def solve(self, element, solver, component, capture, expect=0):
        return run(
            self.ae, self.site, "solve", element, "--component", component, "--solver", solver,
            *self.inputs(capture), expect=expect,
        )[-1]["result"]

    def publish(self, capture):
        """Solve and accept the abutment's blocks and then its formation."""
        for solver, member in (("abutment", "solved"), ("abutment_formation", "formation")):
            result = self.solve("abutment", solver, "roadfixture", capture)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(self.site, result, "abutment", member, "roadfixture")

    def solve_both(self, capture):
        """Publish the abutment, then solve and accept the earthwork and return its payload."""
        self.publish(capture)
        return self.solve_earthwork(capture)

    def solve_earthwork(self, capture):
        grade = self.solve("grade", "earthwork", "earthworks", capture)
        assert grade["outcome"] == "done" and not grade["report"]["stops"], grade
        accept_fixture(self.site, grade, "grade", "solved", "earthworks")
        return solved_payload(self.site, "grade", "solved")

    def plan(self, capture, findings=()):
        """The cells that the plan changes, and the capture that shows them changed."""
        event = run(self.ae, self.site, "plan", *self.inputs(capture))[-1]
        assert event["event"] == "finished", event
        found = [(f["code"], f["name"]) for f in event["findings"]]
        assert found == list(findings), event
        changes = planned_changes(self.site / event["path"])
        return changes, changed_capture(self.site, capture, changes)


def verify_support_left_to_the_plan(runtime, target, road_jar):
    """Blocks that only the structure's own will support do not stop the earthwork.

    A plant in a held cell above a cut and sand fill over a held cell both lack support until the
    structure's block stands there. The solve succeeds before and after it does.
    """
    # A deck over a shallow cut, with both ends resting on uncut ground. The ground is raised three
    # blocks here, so that the cut has rock below it.
    stone = {"block": "minecraft:stone", "properties": {}}
    raised = {
        (x, y, z): stone if y < -60 else DIRT
        for x in range(16)
        for y in range(-63, -57)
        for z in range(16)
    }
    raised[7, -57, 6] = GRASS_PLANT
    deck = [(x, -57, 6) for x in range(3, 13)]
    cut = [[x, -59, z] for x in range(5, 11) for z in range(5, 8)]
    # A footing in the sand and in the air above it, under the platform's fill.
    footing = [(7, y, 6) for y in (-61, -60)]
    sand = {(x, y, z): SAND for x in range(16) for y in range(-63, -60) for z in range(16)}
    # Where the earthwork writes nothing into the structure's cells, no write of it is skipped.
    nothing_to_write = STANDING[:2]
    cases = (
        ("a plant above a cut", raised, deck, cut, nothing_to_write),
        ("sand fill", sand, footing, ABUTMENT_STATIONS, STANDING),
    )
    for label, ground, cells, stations, findings in cases:
        with tempfile.TemporaryDirectory() as tmp:
            fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar)
            capture = changed_capture(fixture.site, fixture.pristine, ground)
            fixture.design(cells, stations=stations)

            before = fixture.solve_both(capture)
            changes, built = fixture.plan(capture)
            assert {cell: changes[cell] for cell in cells} == {c: BRICKS for c in cells}, changes

            after = fixture.solve_both(built)
            assert answer(after) == answer(before), "the earthwork's answer changed"
            again, unchanged = fixture.plan(built, findings=findings)
            assert unchanged == built, again
            print(f"claimed cells: {label} solves before and after the abutment is built")


def verify_plant_owed_past_cut_ground(runtime, target, road_jar):
    """A plant whose ground an earthwork cut away is not put back into the air.

    A deck three wide lies at Y -58 beside ground two higher, with a kerb at that height along each
    edge. Without its kerbs the structure gives back the grass blocks and the plants on them, and
    the earthwork cuts both away in the same plan. Solved again, the structure gives nothing back.
    Once it writes nothing at all, everything comes back.
    """
    xs = range(3, 12)
    deck = [(x, -58, z) for x in xs for z in range(5, 8)]
    kerbs = [(x, -56, z) for x in xs for z in (4, 8)]
    room = [(x, y, z) for x, _, z in deck for y in (-57, -56, -55)]
    plants = [(6, -55, 4), (6, -55, 8)]
    stone = {"block": "minecraft:stone", "properties": {}}
    ground = {
        (x, y, z): stone if y < -58 else DIRT
        for x in range(16)
        for y in range(-60, -57)
        for z in range(16)
    }
    # A rim one above the surface and a patch two above it, so that no slope is too steep.
    ground.update({(x, -57, z): DIRT for x in xs for z in range(3, 10)})
    ground.update({(x, -56, z): grass_block("false") for x in range(4, 11) for z in range(4, 9)})
    ground.update(dict.fromkeys(plants, GRASS_PLANT))
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(
            runtime / "ae", target, Path(tmp), road_jar,
            {"minecraft:grass_block": GRASS_BLOCK_FAMILY},
        )
        start = changed_capture(fixture.site, fixture.pristine, ground)
        stations = [list(cell) for cell in deck]
        over_kerbs = [(x, -55, z) for x, _, z in kerbs]
        fixture.design(deck + kerbs, stations=stations, emptied=room + over_kerbs)
        fixture.solve_both(start)
        _, built = fixture.plan(start)

        fixture.design(deck, stations=stations, emptied=room)
        fixture.solve_both(built)
        changes, cut = fixture.plan(built)
        assert changes == {cell: AIR for cell in kerbs}, changes

        again = fixture.solve("abutment", "abutment", "roadfixture", cut)
        assert again["report"]["summary"].endswith("restores 0."), again["report"]
        fixture.solve_both(cut)
        fixture.plan(cut, findings=[("AE5007", full("abutment")), ("AE5007", full("grade"))])

        fixture.design([], stations=[])
        fixture.solve_both(cut)
        _, restored = fixture.plan(cut)
        assert restored == start, "the first ground and its plants did not come back"
    print("claimed cells: a plant stays owed while the ground under it is cut away")


def running(level):
    """Water that runs, at this level."""
    return {"block": "minecraft:water", "properties": {"level": str(level)}}


class SpillSite(AbutmentSite):
    """A road fixture site with water, whose abutment marks spills beside a pool.

    The ground's top dirt block is at Y -58. The pool runs from X 2 to 4 with its water at Y -59
    and -58, and the abutment's column at X 5 marks the cells that were air before it was built.
    All of them are over Z 6 to 8.
    """

    def __init__(self, ae, target, directory, road_jar):
        self.ae = ae
        self.site = road_site(ae, target, directory, road_jar)
        self.registry, plain = world(
            self.site, "stone", ground_y=-58, water=True, solids=(BRICKS["block"],)
        )
        self.plain = plain

    def lay(self, *, cells=(), stations=(), spills, lower=False):
        """Writes the design, and returns the capture with the spill cells open."""
        bodies = [("upper", 2, 4, -58)] + ([("lower", 6, 9, -60)] if lower else [])
        self.fits = ["abutment"] + [name for name, *_ in bodies]
        (assembly(self.site) / "water.ae").write_text(
            "settings earthworks { shore_hold = 0 shore_blend = 0 }\n"
            + "".join(
                f"water_body {name} {{ shape = channel points = [[{west},0,7],[{east},0,7]]"
                f' width = 3 level = {level} depth = 2 shore = "minecraft:sand" }}\n'
                for name, west, east, level in bodies
            )
        )
        self.dig(cells, stations, spills)
        return changed_capture(self.site, self.plain, {tuple(at): AIR for at in spills})

    def dig(self, cells, stations, spills):
        (assembly(self.site) / "grade.ae").write_text(
            "earthwork grade {\n"
            "  areas = [{ box = { min = [1,-63,4] max = [11,-52,10] } }]\n"
            f"  cut_slope = 12\n  fill_slope = 12\n  replant = none\n"
            f"  fits = [{', '.join(self.fits)}]\n}}\n"
        )
        sealed = f" seals = {json.dumps(cells)}" if cells else ""
        (assembly(self.site) / "abutment.ae").write_text(
            f"fixture_abutment abutment {{ cells = {json.dumps(list(cells))}"
            f" stations = {json.dumps(list(stations))} spills = {json.dumps(spills)}{sealed} }}\n"
        )


def verify_running_water(runtime, target, road_jar):
    """An earthwork solves again while water from a spill runs through the cells that it dug.

    The lock's gate stands open into a chamber that the earthwork dug. The weir spills over its
    crest onto a lower pool, past the cells that the earthwork dug over that pool. The cut leaves
    air in both, so the next solve of the same design writes nothing over the water.
    """
    rows = (6, 7, 8)
    gate = [[5, y, z] for y in (-59, -58) for z in rows]
    chamber = [[x, -60, z] for x in range(6, 10) for z in rows]
    crest = [[5, -58, z] for z in rows]
    wall = [[5, y, z] for y in (-61, -60, -59) for z in rows]
    in_lock = {(x, y, z): running(x - 4) for x in range(5, 10) for y in (-59, -58) for z in rows}
    over_weir = {
        at: running(level)
        for z in rows
        for at, level in (((5, -58, z), 1), ((6, -58, z), 2), ((6, -59, z), 8))
    }
    cases = (
        ("lock", {"stations": chamber, "spills": gate}, in_lock),
        ("weir", {"cells": wall, "spills": crest, "lower": True}, over_weir),
    )
    for label, design, water in cases:
        with tempfile.TemporaryDirectory() as tmp:
            fixture = SpillSite(runtime / "ae", target, Path(tmp), road_jar)
            dug = fixture.lay(**design)

            fixture.solve_both(dug)
            _, built = fixture.plan(dug, findings=[] if label == "weir" else STANDING[:1])
            dry = fixture.solve_both(built)
            again, unchanged = fixture.plan(built, findings=STANDING)
            assert unchanged == built, again

            wet = changed_capture(fixture.site, built, water)
            assert fixture.solve_both(wet) == dry, "running water changed the earthwork's answer"
            again, unchanged = fixture.plan(wet, findings=STANDING)
            assert unchanged == wet, again
            print(f"running water: {label} solves again while its water runs, and writes nothing")
            if label == "lock":
                verify_changed_lock(fixture, wet, chamber, gate, water)


def verify_changed_lock(fixture, wet, chamber, gate, water):
    """A dropped chamber gives its ground back over the water, applied or not.

    The chamber's cells were dirt, and the plan puts the dirt back over the water that runs there.
    Until that plan is applied, the accepted record of each of those cells is dirt to be written
    over the air that the solve read. The water in them is still the spill's, so the design solves
    again as it stands and with the chamber put back. A source in one of them stops as before.
    """
    source = changed_capture(fixture.site, wet, {(7, -59, 7): running(0)})

    def refuses_source():
        refused = fixture.solve("grade", "earthwork", "earthworks", source, expect=1)
        stop = refused["report"]["stops"][0]["reason"]
        assert stop.startswith("This block changed since"), stop

    refuses_source()
    fixture.dig((), (), gate)
    cells = [at for at in water if list(at) not in gate]
    for _ in range(2):
        fixture.solve_both(wet)
        changes, _ = fixture.plan(wet, findings=[STANDING[0], STANDING[2]])
        assert {at: changes.get(at) for at in cells} == {at: DIRT for at in cells}, changes
        assert not [at for at in changes if list(at) in gate], changes
    refuses_source()
    print("running water: dropping the chamber puts the first ground back over the water")

    fixture.dig((), chamber, gate)
    fixture.solve_both(wet)
    changes, unchanged = fixture.plan(wet, findings=STANDING)
    assert unchanged == wet, changes
    print("running water: the chamber comes back before its removal was applied")


# A platform three blocks over the plain at Y -61, so that under it the profile lays stone from Y -61
# down where the plain has dirt.
HIGH_STATIONS = [[x, -58, z] for x, _, z in ABUTMENT_STATIONS]


def verify_cleared_plant_bears_nothing(runtime, target, road_jar):
    """A structure clears both cells of a tall plant under a raised road, and the earthwork fills
    them. The ground below takes the profile at once, and stays so when the structure has gone.
    """
    lower, upper = (7, -60, 6), (7, -59, 6)
    under = [(7, -63, 6), (7, -62, 6)]
    plant = {
        lower: {"block": TALL_GRASS, "properties": {"half": "lower"}},
        upper: {"block": TALL_GRASS, "properties": {"half": "upper"}},
    }
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(
            runtime / "ae", target, Path(tmp), road_jar, {TALL_GRASS: TALL_PLANT_FAMILY}
        )
        start = changed_capture(fixture.site, fixture.pristine, plant)
        (assembly(fixture.site) / "road.ae").write_text(
            f"fixture_road road {{ stations = {HIGH_STATIONS} }}\n"
        )
        fixture.design([], stations=[], clears=[lower, upper])
        fixture.grade(fits="[road, abutment]")
        road = fixture.solve("road", "stations", "roadfixture", start)
        accept_fixture(fixture.site, road, "road", "formation", "roadfixture")
        fixture.solve_both(start)
        formation = solved_payload(fixture.site, "abutment", "formation")
        assert formation[:5] == b"AEFM\4", formation[:5]
        changes, built = fixture.plan(start, findings=[("AE5007", full("road"))])
        assert changes[lower] == DIRT and changes[upper] == DIRT, changes
        assert {cell: changes.get(cell) for cell in under} == {c: STONE for c in under}, changes

        for path in list(fixture.site.rglob("abutment*")):
            shutil.rmtree(path) if path.is_dir() else path.unlink(missing_ok=True)
        fixture.grade(fits="[road]")
        fixture.solve_earthwork(built)
        changes, unchanged = fixture.plan(built, findings=[("AE5007", full("grade")), ("AE5007", full("road"))])
        assert unchanged == built, changes
    print("claimed cells: a cleared plant leaves the ground under it to the profile")


def verify_floor_lowered_and_raised(runtime, target, road_jar):
    """A structure that reaches two blocks down and comes up again gets its first ground back under
    the block that it still holds, where the world still shows what it had written there.
    """
    floor = (7, -61, 6)
    deep = [(7, -63, 6), (7, -62, 6)]
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar)
        fixture.design([floor], stations=HIGH_STATIONS)
        fixture.solve_both(fixture.pristine)
        changes, built = fixture.plan(fixture.pristine)
        assert not [cell for cell in deep if cell in changes], changes

        fixture.design([*deep, floor], stations=HIGH_STATIONS)
        fixture.solve_both(built)
        changes, lowered = fixture.plan(built, findings=[("AE5008", full("grade"))])
        assert {cell: changes[cell] for cell in deep} == {c: BRICKS for c in deep}, changes

        fixture.design([floor], stations=HIGH_STATIONS)
        fixture.solve_both(lowered)
        changes, raised = fixture.plan(lowered, findings=[("AE5008", full("grade"))])
        assert raised == built, changes
        solve_again_without_changes(fixture, raised, findings=STANDING)
    print("claimed cells: a floor lowered and raised again has its first ground under it")


def verify_covered_fill(runtime, target, road_jar):
    """The plan writes dirt beneath the deck itself, so covered grass that dies changes no write."""
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(
            runtime / "ae", target, Path(tmp), road_jar,
            {"minecraft:grass_block": GRASS_BLOCK_FAMILY},
        )
        surface = {(x, -61, z): grass_block("false") for x in range(16) for z in range(16)}
        start = changed_capture(fixture.site, fixture.pristine, surface)
        deck = [(x, ABUTMENT_TOP + 1, z) for x, _, z in ABUTMENT_STATIONS]
        fixture.design(deck)
        fixture.solve_both(start)
        changes, built = fixture.plan(start)

        # The original chunk is air above its surface. Only the plan can place solids there.
        standing = {**surface, **changes}
        aged = {
            (x, y, z): DIRT
            for (x, y, z), state in standing.items()
            if state["block"] == "minecraft:grass_block"
            and standing.get((x, y + 1, z), AIR) != AIR
        }
        after = changed_capture(fixture.site, built, aged)
        # Replacing the written cells with their planned states must change nothing.
        assert changed_capture(fixture.site, after, changes) == after, aged
        assert all(changes[(x, y - 1, z)] == DIRT for x, y, z in deck), changes


def verify_built_and_moved_abutment(runtime, target, road_jar):
    """The abutment is built, moved, moved back and removed, and solves again after each plan."""
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar)
        standing, opening = abutment_cells(6), [7, -62, 6]
        fixture.design(standing, opening)

        before = fixture.solve_both(fixture.pristine)
        assert before.startswith(b"AEWS\4"), before[:5]
        formation = solved_payload(fixture.site, "abutment", "formation")
        assert formation[:5] == b"AEFM\3", formation[:5]
        changes, built = fixture.plan(fixture.pristine)
        assert {cell: changes[cell] for cell in standing} == {c: BRICKS for c in standing}, changes

        after = fixture.solve_both(built)
        assert solved_payload(fixture.site, "abutment", "formation") == formation
        assert answer(after) == answer(before), "the earthwork's answer changed"
        again, unchanged = fixture.plan(built, findings=STANDING)
        assert unchanged == built, again
        print("claimed cells: the same", len(answer(after)), "byte answer after building")

        blocked = (9, -58, 6)
        obstructed = changed_capture(fixture.site, built, {blocked: PLANKS})
        stopped = fixture.solve("grade", "earthwork", "earthworks", obstructed, expect=1)
        assert stopped["outcome"] == "stopped" and not stopped["edit"], stopped
        (stop,) = stopped["report"]["stops"]
        assert stop == {
            "reason": "The survey found a built or unknown block in Area 1: minecraft:oak_planks.",
            "box": {"min": list(blocked), "max": list(blocked)},
            "subject": {"element": full("grade"), "member": "areas", "row": 0, "field": "box"},
        }, stop
        print("unclaimed block stop:", json.dumps(stop, sort_keys=True))

        moved = abutment_cells(7)
        fixture.design(moved, [7, -62, 7])
        payload = fixture.solve_both(built)
        assert payload.startswith(b"AEWS\10"), payload[:5]
        changes, relocated = fixture.plan(built)
        # The earthwork's ground stands where the abutment did, as if the abutment had never
        # been there.
        ground = earthwork_alone(runtime, Path(tmp) / "alone", target, road_jar)
        assert all(changes[cell] != BRICKS for cell in standing), changes
        wanted = {**ground, **{cell: BRICKS for cell in moved}}
        assert relocated == changed_capture(fixture.site, fixture.pristine, wanted), changes
        print("claimed cells: a moved abutment leaves", len(standing), "cells of earthwork ground")

        solve_again_without_changes(fixture, relocated, findings=STANDING)
        # A player's block at a cell of the moved abutment stops it, whether the design still
        # writes that cell or has moved off it.
        verify_changed_cell_stops(fixture, relocated, (5, -59, 7), (moved, [7, -62, 7]))
        verify_changed_cell_stops(fixture, relocated, (5, -59, 7), (standing, opening))

        fixture.design(standing, opening)
        fixture.solve_both(relocated)
        changes, returned = fixture.plan(relocated)
        # The earthwork laid its own soil where the abutment had stood while it was away. The
        # abutment comes back onto that soil and bears on it, so it stays.
        stone = {"block": "minecraft:stone", "properties": {}}
        under = {(x, -63, 6): stone for x in (5, 7)}
        assert returned == changed_capture(fixture.site, built, under), changes
        solve_again_without_changes(fixture, returned, findings=STANDING)
        print("claimed cells: a moved abutment solves again and moves back")

        fixture.design([])
        fixture.solve_both(returned)
        changes, removed = fixture.plan(returned)
        assert removed == changed_capture(fixture.site, fixture.pristine, ground), changes
        solve_again_without_changes(fixture, removed, findings=STANDING[:2])
        print("claimed cells: a moved and removed abutment leaves the ground as never built")


STONE = {"block": "minecraft:stone", "properties": {}}
GRAVEL = {"block": "minecraft:gravel", "properties": {}}
# The test road's footprint in Z, and its stations' X unless a check moves it.
ROAD_X, ROAD_Z = range(5, 10), range(4, 8)


def passage(*heights, z=(5, 6), x=range(2, 14)):
    """The cells of a stand-in tunnel's passage, which crosses the whole Area under the road."""
    return [(column, y, row) for column in x for y in heights for row in z]


class Soil:
    """Ground for a tunnel under the road: stone under dirt, and the dirt that a gully lacks."""

    def __init__(
        self,
        label,
        ground_y,
        soil_depth,
        level,
        heights,
        gully=(),
        fill_slope=1,
        cut_slope=1,
        area=((2, 2), (13, 10)),
        road_z=ROAD_Z,
        chunks=1,
    ):
        self.label, self.ground_y, self.soil_depth = label, ground_y, soil_depth
        self.level, self.heights, self.fill_slope = level, heights, fill_slope
        self.cut_slope, self.area, self.road_z, self.chunks = cut_slope, area, road_z, chunks
        self.gully = {(x, y, z): AIR for x in ROAD_X for y in gully for z in range(3, 9)}


SOILS = (
    Soil("raised by 1 over 5 blocks of soil", -57, 5, -56, (-61, -60)),
    Soil("raised by 2 over 6 blocks of soil", -56, 6, -54, (-61, -60)),
    # The gully's walls are upright, which only a steep fill slope lets the ground alone keep.
    Soil("filling a gully", -57, 5, -57, (-60, -59), gully=range(-60, -56), fill_slope=4),
)


def square_of_chunks(site, snapshot, side):
    """The one-chunk capture repeated over `side` chunks each way, with the assembly's bounds around it."""
    design = assembly(site) / "assembly.ae"
    last = side * 16 - 1
    design.write_text(design.read_text().replace("max = [15, 8, 15]", f"max = [{last}, 8, {last}]"))
    captures = state(site) / "snapshots"
    seed = json.loads((captures / (snapshot + ".json")).read_bytes())
    (chunk,) = seed["chunks"]
    seed["box"]["count_x"] = seed["box"]["count_z"] = side
    seed["chunks"] = [dict(chunk, chunk=[x, z]) for z in range(side) for x in range(side)]
    return save_capture(captures, seed)


class TunnelSite:
    """A road fixture site whose earthwork fits the test road and stand-in tunnels.

    A design is the road's station level and X, or no road, and the passage and other members of
    each tunnel. A tunnel with an empty passage gives its cells back.
    """

    def __init__(self, ae, target, directory, road_jar, soil, *, water=False):
        self.ae = ae
        self.soil = soil
        self.site = road_site(ae, target, directory, road_jar)
        self.registry, plain = world(
            self.site,
            "stone",
            ground_y=soil.ground_y,
            soil_depth=soil.soil_depth,
            water=water,
            solids=(BRICKS["block"], GRAVEL["block"]),
        )
        if soil.chunks > 1:
            plain = square_of_chunks(self.site, plain, soil.chunks)
        self.pristine = changed_capture(self.site, plain, soil.gully)
        self.water = []

    def design(self, road, tunnels, xs=ROAD_X):
        fits = list(self.water)
        if road is None:
            # A road that is taken out takes its published formation with it.
            (assembly(self.site) / "road.ae").unlink(missing_ok=True)
            (assembly(self.site) / "data/solved/road.formation").unlink(missing_ok=True)
        else:
            stations = [[x, road, z] for x in xs for z in self.soil.road_z]
            (assembly(self.site) / "road.ae").write_text(f"fixture_road road {{ stations = {stations} }}\n")
            fits.append("road")
        for name, members in tunnels.items():
            text = " ".join(f"{m} = {[list(c) for c in cells]}" for m, cells in members.items())
            (assembly(self.site) / f"{name}.ae").write_text(f"fixture_tunnel {name} {{ {text} }}\n")
            fits.append(name)
        (west, north), (east, south) = self.soil.area
        (assembly(self.site) / "grade.ae").write_text(
            "earthwork grade {\n"
            f"  areas = [{{ box = {{ min = [{west},-64,{north}] max = [{east},-50,{south}] }} }}]\n"
            f"  cut_slope = {self.soil.cut_slope}\n  fill_slope = {self.soil.fill_slope}\n"
            "  replant = none\n"
            f"  fits = [{', '.join(fits)}]\n}}\n"
        )
        self.roads, self.tunnels = road is not None, list(tunnels)

    def solve(self, element, solver, component, capture, expect=0):
        return run(
            self.ae, self.site, "solve", element, "--component", component, "--solver", solver,
            "--registry", self.registry, "--snapshot", capture, expect=expect,
        )[-1]["result"]

    def publish(self, capture):
        """Solve and accept what the road and each tunnel publish."""
        solvers = [("road", "stations", "formation")] if self.roads else []
        for name in self.tunnels:
            solvers += [(name, "tunnel", "solved"), (name, "tunnel_formation", "formation")]
        for element, solver, member in solvers:
            result = self.solve(element, solver, "roadfixture", capture)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(self.site, result, element, member, "roadfixture")

    def solve_all(self, capture):
        """Publish the structures, then solve and accept the earthwork and return its payload."""
        self.publish(capture)
        return self.solve_earthwork(capture)

    def solve_earthwork(self, capture):
        grade = self.solve("grade", "earthwork", "earthworks", capture)
        assert grade["outcome"] == "done" and not grade["report"]["stops"], grade
        accept_fixture(self.site, grade, "grade", "solved", "earthworks")
        return solved_payload(self.site, "grade", "solved")

    def plan(self, capture):
        event = run(
            self.ae, self.site, "plan", "--registry", self.registry, "--snapshot", capture
        )[-1]
        assert event["event"] == "finished", event
        changes = planned_changes(self.site / event["path"])
        return changes, changed_capture(self.site, capture, changes)

    def build(self, capture):
        """The capture that shows the design solved and planned over `capture`."""
        self.solve_all(capture)
        return self.plan(capture)[1]

    def settle(self, built):
        """A second solve and plan change nothing, and a third solve of the earthwork over the same
        published structures says what the second did.
        """
        second = self.solve_all(built)
        changes, unchanged = self.plan(built)
        assert unchanged == built, changes
        assert self.solve_earthwork(built) == second, "the third solve differs from the second"


def dug(site, capture, *passages):
    """The capture with air in every cell of the passages."""
    return changed_capture(site, capture, {c: AIR for cells in passages for c in cells})


def road_alone(runtime, directory, target, road_jar, soil, xs=ROAD_X):
    """The cells that the road's earthwork changes with no tunnel under it."""
    directory.mkdir()
    fixture = TunnelSite(runtime / "ae", target, directory, road_jar, soil)
    fixture.design(soil.level, {}, xs)
    fixture.solve_all(fixture.pristine)
    return fixture.plan(fixture.pristine)[0]


def verify_passage_under_road(number, runtime, target, road_jar):
    """The road comes first, the tunnel comes first, or both come at once: the same ground, with
    no block in the passage.
    """
    soil = SOILS[number]
    cells = passage(*soil.heights)
    tunnel = {"tunnel": {"cells": cells}}
    with tempfile.TemporaryDirectory() as tmp:
        filled = road_alone(runtime, Path(tmp) / "alone", target, road_jar, soil)
        in_the_way = sum(1 for c in cells if filled.get(c, AIR) != AIR)
        assert in_the_way, "the road alone puts nothing in the passage"
        orders = (
            ("road first", [(soil.level, {}), (soil.level, tunnel)]),
            ("tunnel first", [(None, tunnel), (soil.level, tunnel)]),
            ("together", [(soil.level, tunnel)]),
        )
        for label, steps in orders:
            directory = Path(tmp) / label.replace(" ", "-")
            directory.mkdir()
            fixture = TunnelSite(runtime / "ae", target, directory, road_jar, soil)
            alone = changed_capture(fixture.site, fixture.pristine, filled)
            built = fixture.pristine
            for road, tunnels in steps:
                fixture.design(road, tunnels)
                built = fixture.build(built)
            assert built == dug(fixture.site, alone, cells), label
            fixture.settle(built)
        print(
            f"kept open: {soil.label} leaves the passage empty in either order, where the road"
            f" alone puts {in_the_way} blocks in it"
        )


def verify_two_passages(runtime, target, road_jar):
    """Two tunnels at two depths under one road, both in the fits."""
    soil = SOILS[0]
    upper, lower = passage(-59), passage(-61)
    with tempfile.TemporaryDirectory() as tmp:
        filled = road_alone(runtime, Path(tmp) / "alone", target, road_jar, soil)
        fixture = TunnelSite(runtime / "ae", target, Path(tmp), road_jar, soil)
        alone = changed_capture(fixture.site, fixture.pristine, filled)
        fixture.design(soil.level, {"upper": {"cells": upper}, "lower": {"cells": lower}})
        built = fixture.build(fixture.pristine)
        assert built == dug(fixture.site, alone, upper, lower)
        fixture.settle(built)
        print("kept open: two tunnels at two depths under one road both stay empty")


def verify_moved_passage(runtime, target, road_jar):
    """The tunnel or the road moves, or either goes: the first ground comes back, and once."""
    soil = SOILS[0]
    cells, moved = passage(*soil.heights), passage(*soil.heights, z=(4, 5))
    east = range(6, 11)
    with tempfile.TemporaryDirectory() as tmp:
        filled = road_alone(runtime, Path(tmp) / "alone", target, road_jar, soil)
        filled_east = road_alone(runtime, Path(tmp) / "east", target, road_jar, soil, east)
        fixture = TunnelSite(runtime / "ae", target, Path(tmp), road_jar, soil)
        start = fixture.pristine
        alone = changed_capture(fixture.site, start, filled)
        alone_east = changed_capture(fixture.site, start, filled_east)

        def step(capture, road, passage_cells, wanted, xs=ROAD_X):
            fixture.design(road, {"tunnel": {"cells": passage_cells}}, xs)
            built = fixture.build(capture)
            assert built == wanted, (road, passage_cells[:1], xs)
            fixture.settle(built)
            return built

        built = step(start, soil.level, cells, dug(fixture.site, alone, cells))
        built = step(built, soil.level, moved, dug(fixture.site, alone, moved))
        print("kept open: a moved tunnel leaves the road's ground behind it")
        built = step(built, soil.level, moved, dug(fixture.site, alone_east, moved), east)
        print("kept open: a moved road leaves the first ground behind it")
        built = step(built, soil.level, [], alone_east, east)
        step(built, None, [], start)
        print("kept open: the tunnel and then the road taken out bring the first ground back")

        built = step(start, soil.level, cells, dug(fixture.site, alone, cells))
        built = step(built, None, cells, dug(fixture.site, start, cells))
        step(built, None, [], start)
        print("kept open: the road and then the tunnel taken out bring the first ground back")


def verify_lined_passage(runtime, target, road_jar):
    """A lined tunnel states the ground that it found above it, and that height gives way."""
    soil = SOILS[0]
    cells = passage(-62, -61)
    lining = passage(-60)
    rows = passage(soil.ground_y)
    with tempfile.TemporaryDirectory() as tmp:
        filled = road_alone(runtime, Path(tmp) / "alone", target, road_jar, soil)
        fixture = TunnelSite(runtime / "ae", target, Path(tmp), road_jar, soil)
        alone = changed_capture(fixture.site, fixture.pristine, filled)
        fixture.design(soil.level, {"tunnel": {"cells": cells, "lining": lining, "rows": rows}})
        built = fixture.build(fixture.pristine)
        lined = dug(fixture.site, alone, cells)
        assert built == changed_capture(fixture.site, lined, {c: BRICKS for c in lining})
        fixture.settle(built)
        print("kept open: a lined tunnel's height gives way under the road beside its passage")


def verify_cut_over_bore(runtime, target, road_jar):
    """A road cut 3 deep over a bore with 5 blocks of natural cover, where soil is 5 deep: none of
    the soil that the earthwork lays under the deck and the slope gets into the bore.
    """
    # A cut 3 deep with a slope of 1/3 reaches 9 blocks to each side, which takes four chunks.
    soil = Soil(
        "a road cut 3 deep",
        -52,
        5,
        -55,
        (-58, -57),
        cut_slope="1/3",
        area=((2, 2), (29, 29)),
        road_z=range(14, 18),
        chunks=2,
    )
    xs = range(14, 19)
    bore = passage(*soil.heights, z=(15, 16), x=range(2, 30))
    with tempfile.TemporaryDirectory() as tmp:
        filled = road_alone(runtime, Path(tmp) / "alone", target, road_jar, soil, xs)
        in_the_way = [c for c in bore if filled.get(c) == DIRT]
        assert any(x not in xs for x, _, _ in in_the_way), "no soil of the slope reaches the bore"
        fixture = TunnelSite(runtime / "ae", target, Path(tmp), road_jar, soil)
        alone = changed_capture(fixture.site, fixture.pristine, filled)
        fixture.design(soil.level, {}, xs)
        built = fixture.build(fixture.pristine)
        fixture.design(soil.level, {"tunnel": {"cells": bore}}, xs)
        built = fixture.build(built)
        assert built == dug(fixture.site, alone, bore)
        fixture.settle(built)
        print(f"kept open: a bore under a road cut stays empty, where {len(in_the_way)} soil went")


def verify_passage_stops(runtime, target, road_jar):
    """The surface in the passage, ground that would fall into it, and water at its side."""
    soil = SOILS[0]
    cases = (
        (
            "a surface in the passage",
            {"road": -59, "cells": passage(-59), "ground": {}, "water": False},
            "the cell that tunnel keeps open at Y -59. Change the height of the surface here",
        ),
        (
            "gravel over the passage",
            {"road": None, "cells": passage(-61), "ground": {(7, -60, 5): GRAVEL}, "water": False},
            "The minecraft:gravel over the cell that tunnel keeps open would fall into it.",
        ),
        (
            "a passage in the bank of a pool",
            {"road": None, "cells": [(7, -58, 7)], "ground": {}, "water": True},
            "There is a gap in bank containment for pool",
        ),
    )
    for label, case, reason in cases:
        with tempfile.TemporaryDirectory() as tmp:
            fixture = TunnelSite(
                runtime / "ae", target, Path(tmp), road_jar, soil, water=case["water"]
            )
            if case["water"]:
                fixture.water = ["pool"]
                (assembly(fixture.site) / "water.ae").write_text(
                    "settings earthworks { shore_hold = 0 shore_blend = 0 }\n"
                    "water_body pool { shape = channel points = [[4,0,7],[6,0,7]] width = 3"
                    ' level = -57 depth = 2 shore = "minecraft:sand" }\n'
                )
            capture = changed_capture(fixture.site, fixture.pristine, case["ground"])
            fixture.design(case["road"], {"tunnel": {"cells": case["cells"]}})
            # The tunnel is solved before the gravel comes, which its own ground history refuses.
            fixture.publish(fixture.pristine)
            stopped = fixture.solve("grade", "earthwork", "earthworks", capture, expect=1)
            assert stopped["outcome"] == "stopped" and not stopped["edit"], stopped
            (stop,) = stopped["report"]["stops"]
            assert reason in stop["reason"], stop
            print(f"kept open: {label} stops the earthwork: {stop['reason']}")


def solve_again_without_changes(fixture, capture, findings):
    """Both elements solve over their applied plan, and a new plan has nothing left to change."""
    fixture.solve_both(capture)
    changes, unchanged = fixture.plan(capture, findings=findings)
    assert unchanged == capture, changes


def verify_changed_cell_stops(fixture, capture, cell, design):
    """The abutment stops at a block that someone else put where its accepted solve wrote."""
    fixture.design(*design)
    obstructed = changed_capture(fixture.site, capture, {cell: PLANKS})
    saved = hashes(assembly(fixture.site) / "data")
    stopped = fixture.solve("abutment", "abutment", "roadfixture", obstructed, expect=1)
    assert stopped["outcome"] == "stopped" and not stopped["edit"] and not stopped["files"], stopped
    (stop,) = stopped["report"]["stops"]
    assert stop["reason"].startswith(
        "This block changed since the Saved solution was accepted."
    ), stop
    assert stop["box"] == {"min": list(cell), "max": list(cell)}, stop
    assert stop["subject"] == {"element": full("abutment"), "member": "solved"}, stop
    assert hashes(assembly(fixture.site) / "data") == saved, "a stopped solve changed the accepted files"
    print("changed cell stop:", json.dumps(stop, sort_keys=True))


def earthwork_alone(runtime, directory, target, road_jar):
    """What the earthwork changes on untouched ground beside an abutment with no cells."""
    directory.mkdir()
    fixture = AbutmentSite(runtime / "ae", target, directory, road_jar)
    fixture.design([])
    fixture.solve_both(fixture.pristine)
    # An abutment with no cells writes nothing, which the plan reports.
    changes, _ = fixture.plan(fixture.pristine, findings=[("AE5007", full("abutment"))])
    return changes


def verify_removed_abutment(runtime, target, road_jar):
    """An abutment built over an earthwork's fill, then removed, leaves the fill."""
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar)
        ground = earthwork_alone(runtime, Path(tmp) / "alone", target, road_jar)
        filled = changed_capture(fixture.site, fixture.pristine, ground)
        fixture.design([])
        fixture.solve_both(fixture.pristine)

        over_fill = [(x, y, 6) for x in (6, 8) for y in range(-60, -56)]
        fixture.design(over_fill)
        fixture.solve_both(filled)
        _, built = fixture.plan(filled)
        assert built != filled

        fixture.design([])
        removal = fixture.solve_both(built)
        assert removal.startswith(b"AEWS\10"), removal[:5]
        changes, restored = fixture.plan(built)
        assert restored == filled, changes
        print("claimed cells: a removed abutment leaves the earthwork's fill")


POPPY = {"block": "minecraft:poppy", "properties": {}}
TALL_GRASS = "minecraft:tall_grass"
# Only the lower half of a tall plant stands on the ground.
TALL_PLANT_FAMILY = {
    **PLANT_FAMILY,
    "states": {"default": {"half": "lower"}, "properties": {"half": ["lower", "upper"]}},
    "traits": {
        **PLANT_FAMILY["traits"],
        "support": [{"direction": "down", "when": {"half": "lower"}}],
        "partner": [
            {"direction": "up", "when": {"half": "lower"}},
            {"direction": "down", "when": {"half": "upper"}},
        ],
    },
}
# Plants on the plain, whose top dirt block is at Y -58, under the middle of the platform.
PLANTS_UNDER_PLATFORM = {
    (6, -57, 6): GRASS_PLANT,
    (7, -57, 6): POPPY,
    (6, -57, 7): {"block": TALL_GRASS, "properties": {"half": "lower"}},
    (6, -56, 7): {"block": TALL_GRASS, "properties": {"half": "upper"}},
}


def verify_tree_at_capture_edge(runtime, site):
    """Only the site's chunk is captured. The oak's trunk stands on the western edge."""
    ae = runtime / "ae"
    shutil.rmtree(assembly(site) / "data")
    (assembly(site) / "grade.ae").write_text(
        "earthwork grade {\n"
        "  areas = [{ box = { min = [0,-64,0] max = [15,-49,15] } }]\n"
        "  pads = [{ box = { min = [8,-64,7] max = [9,-49,8] } level = -59 }]\n"
        "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n}\n"
    )
    registry, plain = world(site, "stone", extra=tree_families())
    oak = {(0, y, 7): OAK_LOG for y in (-60, -59, -58, -57)}
    oak[1, -57, 7] = crown_leaf(1)
    capture = changed_capture(site, plain, oak)

    def solve_and_plan(snapshot):
        inputs = "--registry", registry, "--snapshot", snapshot
        result = solve_example(ae, site, inputs)
        accept_fixture(site, result, "grade", "solved", "earthworks")
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished", event
        plan = site / event["path"]
        assert not json.loads((plan / "manifest.json").read_bytes())["blocking"], event
        return planned_changes(plan)

    changes = solve_and_plan(capture)
    assert (8, -59, 7) in changes and not changes.keys() & oak.keys(), changes
    replay = solve_and_plan(changed_capture(site, capture, changes))
    assert not replay, replay


def verify_platform_moved_down(runtime, target):
    """A platform fills over plants, is planned, and is moved down to cut where they stood.

    The cut removes the earthwork's own fill, so its plan leaves air there. A built block put into a
    filled cell stops the solve instead. A platform moved back to the ground puts the plants back.
    Rolling back needs a server, so writing each plan's recorded states back, newest first, stands
    in for it here.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = Path(tmp) / "site"
        shutil.copytree(target, site)
        for stale in ("grade.ae", "data"):
            path = assembly(site) / stale
            shutil.rmtree(path) if path.is_dir() else path.unlink()
        registry, untouched = world(
            site,
            "stone",
            ground_y=-58,
            solids=(PLANKS["block"],),
            extra={
                GRASS_PLANT["block"]: PLANT_FAMILY,
                POPPY["block"]: PLANT_FAMILY,
                TALL_GRASS: TALL_PLANT_FAMILY,
            },
        )
        pristine = changed_capture(site, untouched, PLANTS_UNDER_PLATFORM)

        def solve(level, capture, expect=0):
            (assembly(site) / "grade.ae").write_text(
                "earthwork grade {\n"
                "  areas = [{ box = { min = [1,-64,1] max = [12,-49,12] } }]\n"
                f"  pads = [{{ box = {{ min = [5,-64,5] max = [8,-49,8] }} level = {level} }}]\n"
                "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n}\n"
            )
            inputs = "--registry", registry, "--snapshot", capture
            return run(
                ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork",
                *inputs, expect=expect,
            )[-1]["result"]

        def apply(level, capture):
            """Accepts a solve and returns the capture with its plan applied."""
            result = solve(level, capture)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(site, result, "grade", "solved", "earthworks")
            inputs = "--registry", registry, "--snapshot", capture
            event = run(ae, site, "plan", *inputs)[-1]
            assert event["event"] == "finished" and not event["findings"], event
            plan = site / event["path"]
            changes = planned_changes(plan)
            return changes, changed_capture(site, capture, changes), replaced_states(plan)

        fill, filled, under_fill = apply(-55, pristine)
        assert {cell: fill[cell] for cell in PLANTS_UNDER_PLATFORM} == {
            cell: DIRT for cell in PLANTS_UNDER_PLATFORM
        }, fill

        built = (6, -57, 6)
        obstructed = changed_capture(site, filled, {built: PLANKS})
        saved = hashes(assembly(site) / "data")
        stopped = solve(-59, obstructed, expect=1)
        assert stopped["outcome"] == "stopped" and not stopped["edit"] and not stopped["files"], (
            stopped
        )
        (stop,) = stopped["report"]["stops"]
        assert stop["reason"].startswith("This block changed since"), stop
        assert "captured minecraft:oak_planks" in stop["reason"], stop
        assert stop["box"] == {"min": list(built), "max": list(built)}, stop
        assert hashes(assembly(site) / "data") == saved, "a stopped solve changed the accepted pair"
        print("built block in the fill:", json.dumps(stop, sort_keys=True))

        cut, lowered, under_cut = apply(-59, filled)
        assert {cell: cut[cell] for cell in PLANTS_UNDER_PLATFORM} == {
            cell: AIR for cell in PLANTS_UNDER_PLATFORM
        }, cut

        unrolled = changed_capture(site, lowered, under_cut)
        assert unrolled == filled, "rolling back the cut should give the fill back"
        assert changed_capture(site, unrolled, under_fill) == pristine

        _, returned, _ = apply(-58, lowered)
        assert returned == pristine, "moving back to the ground should restore the plants"
        print("platform moved down:", len(cut), "cells cut over its own fill, plants restored")


def grass_block(snowy):
    return {"block": "minecraft:grass_block", "properties": {"snowy": snowy}}


SNOW = {"block": "minecraft:snow", "properties": {"layers": "1"}}
SNOW_FAMILY = {
    **PLANT_FAMILY,
    "states": {
        "default": {"layers": "1"},
        "properties": {"layers": [str(n) for n in range(1, 9)]},
    },
}
GRASS_BLOCK_FAMILY = {
    "mod": "minecraft",
    "states": {"default": {"snowy": "false"}, "properties": {"snowy": ["false", "true"]}},
    "traits": {
        "block_entity": False,
        "sturdy": [{"faces": ["down", "up", "north", "south", "west", "east"], "when": {}}],
    },
}


def covered(top):
    """Snow, grass and tall grass over the middle of a platform whose top block is at `top`.

    The game marks the grass block that snow lies on.
    """
    return {
        (6, top, 6): grass_block("true"),
        (6, top + 1, 6): SNOW,
        (7, top + 1, 6): GRASS_PLANT,
        (6, top + 1, 7): {"block": TALL_GRASS, "properties": {"half": "lower"}},
        (6, top + 2, 7): {"block": TALL_GRASS, "properties": {"half": "upper"}},
    }


def verify_cover_on_raised_pad(runtime, target):
    """Snow falls and grass grows on a raised platform, which is raised further and then removed.

    None of it is part of the ground that the platform replaced, so the same design leaves it, and
    removing the platform ends at the first ground.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = Path(tmp) / "site"
        shutil.copytree(target, site)
        for stale in ("grade.ae", "data"):
            path = assembly(site) / stale
            shutil.rmtree(path) if path.is_dir() else path.unlink()
        registry, untouched = world(
            site,
            "stone",
            ground_y=-58,
            extra={
                "minecraft:grass_block": GRASS_BLOCK_FAMILY,
                SNOW["block"]: SNOW_FAMILY,
                GRASS_PLANT["block"]: PLANT_FAMILY,
                TALL_GRASS: TALL_PLANT_FAMILY,
            },
        )
        surface = {(x, -58, z): grass_block("false") for x in range(16) for z in range(16)}
        pristine = changed_capture(site, untouched, surface)

        def apply(level, capture, findings=()):
            """Accepts the design with its platform at `level` and applies its plan."""
            pads = (
                f"  pads = [{{ box = {{ min = [5,-64,5] max = [8,-49,8] }} level = {level} }}]\n"
                if level is not None
                else ""
            )
            (assembly(site) / "grade.ae").write_text(
                "earthwork grade {\n"
                "  areas = [{ box = { min = [1,-64,1] max = [12,-49,12] } }]\n"
                f"{pads}  cut_slope = 1\n  fill_slope = 1\n  replant = none\n}}\n"
            )
            inputs = "--registry", registry, "--snapshot", capture
            result = run(
                ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork",
                *inputs,
            )[-1]["result"]
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(site, result, "grade", "solved", "earthworks")
            event = run(ae, site, "plan", *inputs)[-1]
            assert event["event"] == "finished", event
            assert tuple(finding["code"] for finding in event["findings"]) == findings, event
            changes = planned_changes(site / event["path"])
            return changes, changed_capture(site, capture, changes)

        _, raised = apply(-57, pristine)
        weathered = changed_capture(site, raised, covered(-57))
        # AE5007 says that the plan writes nothing.
        again, _ = apply(-57, weathered, ("AE5007",))
        assert again == {}, again

        _, higher = apply(-55, weathered)
        _, returned = apply(None, changed_capture(site, higher, covered(-55)))
        assert returned == pristine, "removing the platform should end at the first ground"
        print("cover on a raised platform: left by the same design, gone with the platform")


def tree_block(properties, default):
    return {
        "mod": "minecraft",
        "states": {"default": default, "properties": properties},
        "traits": {"block_entity": False},
    }


OAK_LOG = {"block": "minecraft:oak_log", "properties": {"axis": "y"}}
LEAF_DEFAULT = {"distance": "7", "persistent": "false", "waterlogged": "false"}
OAK_LEAF = {"block": "minecraft:oak_leaves", "properties": {**LEAF_DEFAULT, "distance": "1"}}
# The road's columns and, above the dirt that ends at Y -61, the plants that stand on them. One
# leaf of the tree hangs beside the road.
RAISED_ROAD = [(x, z) for x in range(6, 10) for z in range(6, 9)]
PLANTS_UNDER_ROAD = {
    (7, -60, 7): GRASS_PLANT,
    (8, -60, 6): {"block": TALL_GRASS, "properties": {"half": "lower"}},
    (8, -59, 6): {"block": TALL_GRASS, "properties": {"half": "upper"}},
    **{(7, y, 8): OAK_LOG for y in (-60, -59, -58)},
    (7, -57, 8): OAK_LEAF,
    (6, -58, 8): OAK_LEAF,
    (5, -58, 8): {**OAK_LEAF, "properties": {**LEAF_DEFAULT, "distance": "2"}},
}


SUGAR_CANE = {"block": "minecraft:sugar_cane", "properties": {}}
# Under a road level with a plain whose top is at Y -57: the upper half of this tall grass and the
# base of this sugar cane are the only parts that an opening from Y -62 to Y -60 holds.
PLANTS_BESIDE_AN_OPENING = {
    (7, -63, 7): {"block": TALL_GRASS, "properties": {"half": "lower"}},
    (7, -62, 7): {"block": TALL_GRASS, "properties": {"half": "upper"}},
    (8, -60, 7): SUGAR_CANE,
    (8, -59, 7): SUGAR_CANE,
}


class RaisedRoad:
    """A road fixture site whose earthwork fits a road over plants, by default grass, tall grass and
    a tree on the plain.
    """

    def __init__(
        self, ae, target, directory, road_jar, plants=PLANTS_UNDER_ROAD, ground_y=-61,
        families=None,
    ):
        self.ae = ae
        self.site = road_site(ae, target, directory, road_jar)
        self.registry, untouched = world(
            self.site,
            "stone",
            ground_y=ground_y,
            solids=(BRICKS["block"],),
            extra={
                GRASS_PLANT["block"]: PLANT_FAMILY,
                SUGAR_CANE["block"]: PLANT_FAMILY,
                TALL_GRASS: TALL_PLANT_FAMILY,
                OAK_LOG["block"]: tree_block({"axis": ["x", "y", "z"]}, {"axis": "y"}),
                OAK_LEAF["block"]: tree_block(
                    {
                        "distance": [str(value) for value in range(1, 8)],
                        "persistent": ["false", "true"],
                        "waterlogged": ["false", "true"],
                    },
                    LEAF_DEFAULT,
                ),
                **(families or {}),
            },
        )
        self.pristine = changed_capture(self.site, untouched, plants)
        (assembly(self.site) / "grade.ae").write_text(
            "earthwork grade {\n"
            "  areas = [{ box = { min = [0,-64,0] max = [15,-44,15] } }]\n"
            "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  fits = [road]\n}\n"
        )

    def publish(self, capture, level, openings=(), opening_to=None):
        """Solves and accepts the road's formation at this level."""
        stations = [[x, level, z] for x, z in RAISED_ROAD]
        opened = ""
        if openings:
            opened = f" openings = {json.dumps(openings)} opening_to = {opening_to}"
        (assembly(self.site) / "road.ae").write_text(f"fixture_road road {{ stations = {stations}{opened} }}\n")
        self._accept(capture, "road", "stations", "roadfixture", "formation")

    def earthwork(self, capture, *silent):
        """Solves the earthwork and plans it, returning the plan.

        `silent` names the elements besides the road, which builds no blocks of its own, that
        write nothing.
        """
        self._accept(capture, "grade", "earthwork", "earthworks", "solved")
        inputs = "--registry", self.registry, "--snapshot", capture
        event = run(self.ae, self.site, "plan", *inputs)[-1]
        found = [(f["code"], f["name"]) for f in event["findings"]]
        assert event["event"] == "finished", event
        assert found == [("AE5007", full(name)) for name in (*silent, "road")], event
        return self.site / event["path"]

    def _accept(self, capture, element, solver, component, member):
        inputs = "--registry", self.registry, "--snapshot", capture
        result = run(
            self.ae, self.site, "solve", element, "--component", component, "--solver", solver,
            *inputs,
        )[-1]["result"]
        assert result["outcome"] == "done" and not result["report"]["stops"], result
        accept_fixture(self.site, result, element, member, component)


def verify_raised_formation(runtime, target, road_jar):
    """A road raised over grass, tall grass and a tree clears them, and rolls back to them.

    The road is raised one block and then three. It solves again over its own fill. Rolling back
    needs a server, so writing the plan's recorded states back stands in for it.
    """
    for level in (-60, -58):
        with tempfile.TemporaryDirectory() as tmp:
            road = RaisedRoad(runtime / "ae", target, Path(tmp), road_jar)
            road.publish(road.pristine, level)
            raised = road.earthwork(road.pristine)
            changes = planned_changes(raised)
            under = replaced_states(raised)
            expected = {
                (x, y, z): DIRT if (x, z) in RAISED_ROAD and y <= level else AIR
                for x, y, z in PLANTS_UNDER_ROAD
            }
            assert {cell: changes[cell] for cell in PLANTS_UNDER_ROAD} == expected, changes

            applied = changed_capture(road.site, road.pristine, changes)
            assert planned_changes(road.earthwork(applied, "grade")) == {}
            assert changed_capture(road.site, applied, under) == road.pristine
            print(
                "raised formation: road raised", level + 61, "block(s),", len(changes),
                "cells changed, plants and tree restored",
            )


def verify_opening_after_build(runtime, target, road_jar):
    """A road on an embankment gets a culvert after it is built.

    The embankment is planned over grass, tall grass and a tree, and then an opening goes through
    two of the road's columns, from the surface up in one run and from below it in the other. The
    opening takes the earthwork's own fill. Rolling back needs a server, so writing each plan's
    recorded states back, newest first, stands in for it.
    """
    level, opening_to = -56, -58
    for opening_from in (-61, -62):
        with tempfile.TemporaryDirectory() as tmp:
            road = RaisedRoad(runtime / "ae", target, Path(tmp), road_jar)
            road.publish(road.pristine, level)
            raised = road.earthwork(road.pristine)
            built = changed_capture(road.site, road.pristine, planned_changes(raised))

            culvert = [[x, opening_from, z] for x, z in RAISED_ROAD if x in (7, 8)]
            road.publish(built, level, culvert, opening_to)
            opened = road.earthwork(built)
            changes = planned_changes(opened)
            cells = {
                (x, y, z) for x, _, z in culvert for y in range(opening_from, opening_to + 1)
            }
            assert {cell: changes[cell] for cell in cells} == {c: AIR for c in cells}, changes

            applied = changed_capture(road.site, built, changes)
            assert planned_changes(road.earthwork(applied, "grade")) == {}
            unrolled = changed_capture(road.site, applied, replaced_states(opened))
            assert unrolled == built, "rolling back the opening should give the embankment back"
            assert changed_capture(road.site, unrolled, replaced_states(raised)) == road.pristine
            print(
                "opening after build: from Y", opening_from, len(changes),
                "cells changed, embankment and first ground restored",
            )


def verify_opening_through_cave_plants(runtime, target, road_jar):
    """An opening under the ground takes each plant that it cuts whole.

    The pinned Engine refuses a plan that leaves half of a two-block plant, or that takes the block
    under a plant that it does not write.
    """
    level = -57
    with tempfile.TemporaryDirectory() as tmp:
        road = RaisedRoad(
            runtime / "ae", target, Path(tmp), road_jar, PLANTS_BESIDE_AN_OPENING, level
        )
        culvert = [[x, -62, z] for x, z in RAISED_ROAD if x in (7, 8)]
        road.publish(road.pristine, level, culvert, -60)
        opened = road.earthwork(road.pristine)
        changes = planned_changes(opened)
        assert {cell: changes.get(cell) for cell in PLANTS_BESIDE_AN_OPENING} == {
            cell: AIR for cell in PLANTS_BESIDE_AN_OPENING
        }, changes

        applied = changed_capture(road.site, road.pristine, changes)
        assert planned_changes(road.earthwork(applied, "grade")) == {}
        assert changed_capture(road.site, applied, replaced_states(opened)) == road.pristine
        print("opening through cave plants:", len(changes), "cells changed, plants restored")


def verify_structure_where_a_plant_was_cleared(runtime, target, road_jar):
    """A structure built where an opening cleared tall grass brings no half of it back.

    Its brick goes in the upper half's cell, which is in the opening, or in the lower one's beside
    it. It claims that cell with the air it found, gives it back and leaves the plant gone.
    """
    level = -57
    for brick in ((7, -62, 7), (7, -63, 7)):
        with tempfile.TemporaryDirectory() as tmp:
            road = RaisedRoad(
                runtime / "ae", target, Path(tmp), road_jar, PLANTS_BESIDE_AN_OPENING, level
            )
            culvert = [[x, -62, z] for x, z in RAISED_ROAD if x in (7, 8)]
            road.publish(road.pristine, level, culvert, -60)
            opened = road.earthwork(road.pristine)
            cleared = changed_capture(road.site, road.pristine, planned_changes(opened))
            grade = assembly(road.site) / "grade.ae"
            grade.write_text(grade.read_text().replace("fits = [road]", "fits = [road, abutment]"))

            def build(capture, cells):
                (assembly(road.site) / "abutment.ae").write_text(
                    f"fixture_abutment abutment {{ cells = {cells} stations = [] }}\n"
                )
                for solver, member in (("abutment", "solved"), ("abutment_formation", "formation")):
                    road._accept(capture, "abutment", solver, "roadfixture", member)

            build(cleared, [list(brick)])
            built_plan = road.earthwork(cleared, "grade")
            assert planned_changes(built_plan) == {brick: BRICKS}, planned_changes(built_plan)
            built = changed_capture(road.site, cleared, planned_changes(built_plan))
            build(built, [list(brick)])
            assert planned_changes(road.earthwork(built, "abutment", "grade")) == {}

            build(built, [])
            road._accept(built, "grade", "earthwork", "earthworks", "solved")
            inputs = "--registry", road.registry, "--snapshot", built
            event = run(road.ae, road.site, "plan", *inputs)[-1]
            assert event["event"] == "finished", event
            changes = planned_changes(road.site / event["path"])
            assert changes == {brick: AIR}, (changes, event["findings"])
            print("cleared plant: stays gone under a structure with its brick at Y", brick[1])


def split_plant_cases():
    # Each case names the structure's cells and the cell that has to stay empty. A post beside the
    # tall grass under the fill holds up the brick in the upper half's cell once the fill has gone.
    lower, upper = (8, -60, 6), (8, -59, 6)
    post = [(9, -60, 6), (9, -59, 6)]
    culvert = [[x, -62, z] for x, z in RAISED_ROAD if x in (7, 8)]
    filled = (PLANTS_UNDER_ROAD, -61, ())
    opened = (PLANTS_BESIDE_AN_OPENING, -57, culvert)
    return {
        "tall grass under fill, upper held": (filled, [upper, *post], lower),
        "tall grass under fill, lower held": (filled, [lower], upper),
        "tall grass in an opening, upper held": (opened, [(7, -62, 7)], (7, -63, 7)),
        "tall grass in an opening, lower held": (opened, [(7, -63, 7)], (7, -62, 7)),
        "sugar cane in an opening, base held": (opened, [(8, -60, 7)], (8, -59, 7)),
    }


def verify_plant_a_structure_splits(label, runtime, target, road_jar):
    """An earthwork that goes while a structure holds part of a plant puts back no part that needs it.

    A road is raised over tall grass, or opens a cave under itself where tall grass and sugar cane
    stand. A structure is built where part of a plant was, and the road is dropped. The part that
    cannot stand without the held one stays out, and may wait outside every Area. Once the structure
    goes too, the plant comes back whole and the ground is as it first was. The pinned Engine
    refuses a plan that leaves half of a two-block plant.
    """
    (plants, ground_y, openings), cells, emptied = split_plant_cases()[label]
    with tempfile.TemporaryDirectory() as tmp:
        road = RaisedRoad(runtime / "ae", target, Path(tmp), road_jar, plants, ground_y)
        road.publish(road.pristine, -57, openings, -60 if openings else None)
        _plan_split_plant(road, cells, emptied, narrowed="sugar cane" in label)
        print("split plant:", label, "comes back whole once the structure goes")


def _plan_split_plant(road, cells, emptied, narrowed):
    """Builds a structure in `cells` over a road's earthwork, drops the road and then removes it.

    Where `narrowed` is set, the Area also leaves the plant for a while before the structure goes.
    """
    grade = assembly(road.site) / "grade.ae"
    structure = [list(cell) for cell in cells]

    def fit(names):
        grade.write_text(re.sub(r"fits = \[.*?\]", f"fits = [{names}]", grade.read_text()))

    def build(capture, wanted):
        (assembly(road.site) / "abutment.ae").write_text(
            f"fixture_abutment abutment {{ cells = {wanted} stations = [] }}\n"
        )
        for solver, member in (("abutment", "solved"), ("abutment_formation", "formation")):
            road._accept(capture, "abutment", solver, "roadfixture", member)

    def plan(capture):
        """Solves the earthwork and returns what its plan changes, finding only idle elements."""
        road._accept(capture, "grade", "earthwork", "earthworks", "solved")
        inputs = "--registry", road.registry, "--snapshot", capture
        event = run(road.ae, road.site, "plan", *inputs)[-1]
        assert event["event"] == "finished", event
        assert {f["code"] for f in event["findings"]} <= {"AE5007"}, event["findings"]
        return planned_changes(road.site / event["path"])

    done = changed_capture(road.site, road.pristine, plan(road.pristine))

    fit("road, abutment")
    build(done, structure)
    changes = plan(done)
    assert changes == {cell: BRICKS for cell in cells}, changes
    built = changed_capture(road.site, done, changes)

    fit("abutment")
    build(built, structure)
    changes = plan(built)
    assert changes.get(emptied, AIR) == AIR and not set(cells) & set(changes), changes
    dropped = changed_capture(road.site, built, changes)
    build(dropped, structure)
    assert plan(dropped) == {}

    if narrowed:
        # The waiting cell holds air, so the solve writes nothing there and may leave it outside.
        whole = grade.read_text()
        west = "areas = [{ box = { min = [0,-64,0] max = [5,-44,15] } }]"
        grade.write_text(re.sub(r"areas = \[.*\]", west, whole))
        assert plan(dropped) == {}
        grade.write_text(whole)

    build(dropped, [])
    changes = plan(dropped)
    assert changed_capture(road.site, dropped, changes) == road.pristine, changes


def verify_structure_moved_over_a_plant(way, plant, runtime, target, road_jar):
    """A structure moves a block up or down off a plant of two blocks, and the earthwork fills the
    cell that it frees.

    The half that the structure still covers cannot let the other stand, so the plan empties the
    freed cell. Ground put there stops no solve, a built block stops the structure's, and dropping
    both designs gives the first ground back, both halves included. The pinned Engine refuses a
    plan that leaves half of a two-block plant.
    """
    x, z = 7, 6
    lower, upper = (x, -60, z), (x, -59, z)
    # A leg beside the plant, so that the structure stands while the cell under it is empty.
    leg = [(x + 1, y, z) for y in (-61, -60, -59)]
    # The platform's level fills the cell that each move frees.
    level, moved, freed = {
        "up": (-60, [upper, (x, -58, z)], lower),
        "down": (-59, [(x, -61, z), lower], upper),
    }[way]
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(
            runtime / "ae", target, Path(tmp), road_jar, {plant: TALL_PLANT_FAMILY}
        )
        halves = {
            lower: {"block": plant, "properties": {"half": "lower"}},
            upper: {"block": plant, "properties": {"half": "upper"}},
        }
        pristine = changed_capture(fixture.site, fixture.pristine, halves)
        platform = [[i, level, k] for i in range(x - 1, x + 2) for k in range(z - 1, z + 2)]
        fixture.design([lower, upper, *leg], stations=platform)
        fixture.solve_both(pristine)
        _, built = fixture.plan(pristine)

        fixture.design([*moved, *leg], stations=platform)
        fixture.solve_both(built)
        # AE5008 names the structure's cell that the earthwork leaves to the structure.
        changes, filled = fixture.plan(built, findings=[("AE5008", full("grade"))])
        assert changes[freed] == DIRT, changes
        fixture.solve_both(filled)
        again, unchanged = fixture.plan(filled, findings=STANDING)
        assert unchanged == filled, again

        obstructed = changed_capture(fixture.site, filled, {freed: PLANKS})
        stopped = fixture.solve(
            "abutment", "abutment", "roadfixture", obstructed, expect=1
        )
        (stop,) = stopped["report"]["stops"]
        assert stop["reason"].startswith(
            "This block changed since the Saved solution was accepted."
        ), stop
        assert stop["box"] == {"min": list(freed), "max": list(freed)}, stop

        fixture.design([], stations=[])
        fixture.solve_both(filled)
        changes, restored = fixture.plan(filled)
        assert restored == pristine, changes
        print("plant under a structure moved", way, "comes back whole:", plant)


def verify_plant_grown_in_a_saved_column(runtime, target, road_jar):
    """A plant grows where the saved ground holds air, a structure takes it, and a pad follows.

    Felling a tree whose leaf hung over the column saves the column before the plant is there. The
    plant is whole all the same, so dropping both designs gives back both halves: with a pad that
    fills the lower half only and goes first, and with one that fills both and goes with the structure.
    """
    lower, upper = (7, -60, 6), (7, -59, 6)
    peony = "minecraft:peony"
    halves = {
        lower: {"block": peony, "properties": {"half": "lower"}},
        upper: {"block": peony, "properties": {"half": "upper"}},
    }
    tree = {**oak_beside(9, 6), (7, -57, 6): crown_leaf(2)}
    # The structure keeps one cell away from the plant, so that it stands before and after.
    elsewhere = (4, -60, 6)
    families = {**tree_families(), peony: TALL_PLANT_FAMILY}
    # The narrow pad takes the trunk, and the wide one reaches the plant's column.
    narrow, wide = ((9, 5), (9, 7)), ((6, 5), (9, 7))
    for level, is_pad_dropped_first in ((-60, True), (-59, False)):
        with tempfile.TemporaryDirectory() as tmp:
            fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar, families)

            def pad(box, top):
                pads = (
                    ""
                    if box is None
                    else f"  pads = [{{ box = {{ min = [{box[0][0]},-64,{box[0][1]}]"
                    f" max = [{box[1][0]},-52,{box[1][1]}] }} level = {top} }}]\n"
                )
                (assembly(fixture.site) / "grade.ae").write_text(
                    "earthwork grade {\n"
                    "  areas = [{ box = { min = [1,-64,1] max = [14,-52,11] } }]\n"
                    f"{pads}  cut_slope = 1\n  fill_slope = 1\n  replant = none\n"
                    "  fits = [abutment]\n}\n"
                )

            def turn(cells, capture):
                fixture.design(cells, stations=[])
                fixture.solve_both(capture)
                event = run(fixture.ae, fixture.site, "plan", *fixture.inputs(capture))[-1]
                assert event["event"] == "finished", event
                found = {f["code"] for f in event["findings"]}
                assert found <= {"AE5007", "AE5008"}, event
                changes = planned_changes(fixture.site / event["path"])
                return changed_capture(fixture.site, capture, changes)

            first = changed_capture(fixture.site, fixture.pristine, tree)
            pad(narrow, -60)
            felled = turn([elsewhere], first)
            planted = changed_capture(fixture.site, felled, halves)
            built = turn([elsewhere, lower, upper], planted)
            pad(wide, level)
            capture = turn([elsewhere, lower, upper], built)
            pad(None, None)
            if is_pad_dropped_first:
                capture = turn([elsewhere, lower, upper], capture)
            capture = turn([], capture)

            assert capture == changed_capture(fixture.site, first, halves), level
            print("plant grown in a saved column comes back whole: pad at", level)


# Two corners with different radii, so a radius applied to the wrong corner moves the water.
CURVED_CHANNEL = [(1, 2, 0), (9, 2, 4), (9, 10, 2), (2, 10, 0)]
CURVED_RADII = "[4, 2]"  # the inner radii of CURVED_CHANNEL, as the design writes them
WATER_YS = (-62, -61)


# A road along X 1 to 14 at Z 7 to 9 over the plain, whose top dirt block is at Y -61. It is raised
# a block near each end and six over the middle, which no earthwork covers.
LONG_ROAD = {
    (x, z): -55 if 6 <= x <= 9 else -60 if x in (2, 3, 12, 13) else -61
    for x in range(1, 15)
    for z in range(7, 10)
}
LONG_ROAD_ENDS = {
    # The earthwork's Area in X, the columns that it raises and the box of the rows outside it.
    "west": ((0, 5), (2, 3), "from 6 -61 7 to 14 -55 9"),
    "east": ((10, 15), (12, 13), "from 1 -61 7 to 9 -55 9"),
}


def assert_both_ends_stale(ae, site, inputs):
    """A plan refuses the earthworks at both ends of the road."""
    event = run(ae, site, "plan", *inputs, expect=1)[-1]
    assert event["event"] == "refused" and event["reason"] == "needs_solve", event
    stale = sorted(
        f["name"] for f in event["findings"] if f["code"] == "AE3005" and f["cause"] == "stale"
    )
    assert stale == sorted(full(end) for end in LONG_ROAD_ENDS), event


def verify_long_road(runtime, target, road_jar):
    """An earthwork at each end of a long road fits all of it and shapes its own end.

    The road's formation holds rows that neither earthwork covers. Each solve report counts the rows
    outside its Areas, both plans apply together, and a change to any row makes both earthworks
    stale, while solving them again gives the edits that their own rows ask for.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        inputs = selectors(site, "stone")

        def road(rows):
            stations = [[x, y, z] for (x, z), y in sorted(rows.items())]
            (assembly(site) / "road.ae").write_text(f"fixture_road road {{ stations = {stations} }}\n")
            result = run(
                ae, site, "solve", "road", "--component", "roadfixture", "--solver", "stations",
                *inputs,
            )[-1]["result"]
            assert result["outcome"] == "done", result
            accept_fixture(site, result, "road", "formation", "roadfixture")

        def solve_ends(boxes):
            """Solve the two earthworks as one review set, and give each payload by its end."""
            offers = []
            for result in run(ae, site, "solve", "--stale", *inputs)[-1]["review"]:
                solved = result["edit"]["documentChanges"][0]
                end = solved["designUri"].rsplit("/", 1)[-1].removesuffix(".ae")
                assert result["outcome"] == "done" and not result["report"]["stops"], result
                report = f" Fit 1, road: 27 of 42 rows are outside the Areas, {boxes[end]}."
                assert result["report"]["summary"].endswith(report), result["report"]
                offers.append((result, end, "solved", "earthworks"))
            accept_review(site, offers)
            return {end: solved_payload(site, end, "solved") for _, end, _, _ in offers}

        def planned():
            event = run(ae, site, "plan", *inputs)[-1]
            assert event["event"] == "finished", event
            # The fixture road lowers no forms, so its only finding is that it wrote nothing.
            assert [(f["code"], f["name"]) for f in event["findings"]] == [("AE5007", full("road"))], event
            return planned_changes(site / event["path"])

        for end, ((west, east), _, _) in LONG_ROAD_ENDS.items():
            (assembly(site) / f"{end}.ae").write_text(
                f"earthwork {end} {{\n"
                f"  areas = [{{ box = {{ min = [{west},-64,5] max = [{east},-52,11] }} }}]\n"
                "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  fits = [road]\n}\n"
            )
        road(LONG_ROAD)
        before = solve_ends({end: box for end, (_, _, box) in LONG_ROAD_ENDS.items()})
        changes = planned()
        raised = {
            (x, z) for _, columns, _ in LONG_ROAD_ENDS.values() for x in columns for z in (7, 8, 9)
        }
        assert {(x, z) for x, _, z in changes} == raised, sorted(changes)
        assert all(changes[x, -60, z] == DIRT for x, z in raised), changes
        print("long road: an earthwork at each end solves and plans", len(changes), "cells")

        # One byte of the Y of a row that neither earthwork covers, in the accepted formation alone.
        formation = assembly(site) / "data/solved/road.formation"
        accepted = formation.read_bytes()
        low_byte = accepted.index(b"AEFM\1") + 9 + 20 * sorted(LONG_ROAD).index((8, 8)) + 11
        edited = bytearray(accepted)
        edited[low_byte] ^= 1
        write_recorded(site, formation, bytes(edited))
        assert_both_ends_stale(ae, site, inputs)
        write_recorded(site, formation, accepted)
        assert planned() == changes

        # The road moves over the middle and at one column of the east end, far from the west one.
        road({**LONG_ROAD, (8, 8): -54, (13, 8): -61})
        assert_both_ends_stale(ae, site, inputs)
        # One end is solved by name while the other is stale too.
        alone = run(
            ae, site, "solve", "west", "--component", "earthworks", "--solver", "earthwork",
            *inputs,
        )[-1]["result"]
        assert alone["outcome"] == "done" and not alone["report"]["stops"], alone
        assert alone["report"]["summary"].endswith(" from 6 -61 7 to 14 -54 9."), alone["report"]
        after = solve_ends(
            {"west": "from 6 -61 7 to 14 -54 9", "east": "from 1 -61 7 to 9 -54 9"}
        )
        assert answer(after["west"]) == answer(before["west"]), "the west earthwork's edits changed"
        assert answer(after["east"]) != answer(before["east"]), "the east earthwork missed its row"
        assert {(x, z) for x, _, z in planned()} == raised - {(13, 8)}
        print("long road: a change at the far end makes both stale, and one review solves them")


# A structure with an end in each of two Areas: rows at the plain's height, whose top dirt block is at
# Y -61, raised a block inside each edge, and blocks from inside the ground to above it.
END_STATIONS = {
    "west": [[x, -60 if x in (2, 3) else -61, z] for x in (1, 2, 3, 5) for z in range(6, 9)],
    "east": [[x, -60 if x in (12, 13) else -61, z] for x in (10, 12, 13, 14) for z in range(6, 9)],
}
END_CELLS = {
    "west": [(2, y, 7) for y in range(-63, -56)],
    "east": [(13, y, 7) for y in range(-63, -57)],
}


def verify_given_up_end(runtime, target, road_jar):
    """A built structure gives up one end, and the earthworks at both ends solve again.

    The west earthwork then has no row inside its Area, only the blocks that the structure gives
    back there, and it restores the ground around them. With the structure's design dropped as well,
    the first ground is back.
    """
    with tempfile.TemporaryDirectory() as tmp:
        fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar)
        (assembly(fixture.site) / "grade.ae").unlink()
        for end, (low, high) in (("west", (0, 5)), ("east", (10, 15))):
            (assembly(fixture.site) / f"{end}.ae").write_text(
                f"earthwork {end} {{\n"
                f"  areas = [{{ box = {{ min = [{low},-64,4] max = [{high},-52,10] }} }}]\n"
                "  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  fits = [abutment]\n}\n"
            )

        def publish(ends, capture):
            cells = [cell for end in ends for cell in END_CELLS[end]]
            fixture.design(cells, stations=[row for end in ends for row in END_STATIONS[end]])
            fixture.publish(capture)

        def solve_review(capture):
            """Solve the two stale earthworks as one review set and return their summaries."""
            review = run(fixture.ae, fixture.site, "solve", "--stale", *fixture.inputs(capture))
            offers, summaries = [], {}
            for result in review[-1]["review"]:
                assert result["outcome"] == "done" and not result["report"]["stops"], result
                end = result["edit"]["documentChanges"][0]["designUri"].rsplit("/", 1)[-1][:-3]
                offers.append((result, end, "solved", "earthworks"))
                summaries[end] = result["report"]["summary"]
            accept_review(fixture.site, offers)
            assert sorted(summaries) == ["east", "west"], review
            return summaries

        def apply(capture):
            event = run(fixture.ae, fixture.site, "plan", *fixture.inputs(capture))[-1]
            assert event["event"] == "finished", event
            changes = planned_changes(fixture.site / event["path"])
            return changes, changed_capture(fixture.site, capture, changes)

        publish(("west", "east"), fixture.pristine)
        solve_review(fixture.pristine)
        changes, built = apply(fixture.pristine)
        cells = [*END_CELLS["west"], *END_CELLS["east"]]
        assert all(changes[cell] == BRICKS for cell in cells), changes

        publish(("east",), built)
        summaries = solve_review(built)
        report = " Fit 1, abutment: 12 of 12 rows are outside the Areas, from 10 -61 6 to 14 -60 8."
        assert summaries["west"].endswith(report), summaries
        changes, given_up = apply(built)
        assert all(changes[cell] != BRICKS for cell in END_CELLS["west"]), changes
        assert {x for x, _, _ in changes} <= set(range(6)), "the east end changed"

        publish((), given_up)
        solve_review(given_up)
        _, dropped = apply(given_up)
        assert dropped == changed_capture(fixture.site, fixture.pristine, {}), dropped
        print("given up end: both earthworks solve and plan, and the first ground comes back")


def engine_band(runtime, low, high, corners):
    """The columns of the Engine's walked path band, from the pinned runtime's own extension API."""
    out = subprocess.run(
        [
            str(runtime / "jdk/bin/java"),
            "-cp",
            str(runtime / "lib/extension-api.jar"),
            str(ROOT / "tests/PathBand.java"),
            str(low),
            str(high),
            *(f"{x},{z},{radius}" for x, z, radius in corners),
        ],
        capture_output=True,
        text=True,
        check=True,
        timeout=TIMEOUT,
    ).stdout
    return {tuple(map(int, line.split())) for line in out.splitlines()}


def curved_channel_site(target, tmp, radius):
    """A one-chunk crossing world with a three-wide channel round two turns of these radii."""
    site = Path(tmp) / "site"
    shutil.copytree(target, site)
    for stale in ("grade.ae", "data"):
        path = assembly(site) / stale
        shutil.rmtree(path) if path.is_dir() else path.unlink()
    points = ", ".join(f"[{x}, 0, {z}]" for x, z, _ in CURVED_CHANNEL)
    (assembly(site) / "grade.ae").write_text(
        "earthwork grade {\n"
        "  areas = [{ box = { min = [0, -64, 0] max = [12, -52, 12] } }]\n"
        "  cut_slope = 3\n  fill_slope = 3\n  replant = none\n  fits = [canal]\n}\n"
        f"water_body canal {{ shape = channel points = [{points}] radius = {radius} width = 3"
        ' level = -61 depth = 2 shore = "minecraft:sand" }\n'
    )
    return site, crossing_world(site)


def verify_curved_channel(runtime, target):
    """A channel's radius binds, solves and plans for real, and its water is the Engine's band.

    The radius is written in the design, bound by the real compile as a list of integers, read by
    the real worker and planned by the real runtime, so the planned water is compared with the band
    the pinned extension API lays for the same corners and radii. A negative entry compiles without
    a finding, so the solve's stop at that entry is what the designer sees.
    """
    ae = runtime / "ae"
    band = engine_band(runtime, -1, 1, CURVED_CHANNEL)
    sharp = engine_band(runtime, -1, 1, [(x, z, 0) for x, z, _ in CURVED_CHANNEL])
    # The ends are sharp, so reading the radii backwards swaps the two inner ones.
    radii = [radius for _, _, radius in CURVED_CHANNEL]
    swapped = engine_band(
        runtime,
        -1,
        1,
        [(x, z, radius) for (x, z, _), radius in zip(CURVED_CHANNEL, reversed(radii))],
    )
    assert band != sharp, "the radii round nothing"
    assert band != swapped, "the order of the radii moves nothing"
    banks = {
        (x + dx, z + dz) for x, z in band for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1))
    } - band
    with tempfile.TemporaryDirectory() as tmp:
        site, inputs = curved_channel_site(target, tmp, CURVED_RADII)
        grade = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *inputs,
        )[-1]["result"]
        assert grade["outcome"] == "done" and not grade["report"]["stops"], grade
        accept_fixture(site, grade, "grade", "solved", "earthworks")
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished" and event["findings"] == [], event
        cells = [
            cell
            for p in sorted((site / event["path"] / "cells").glob("*.json"))
            for cell in json.loads(p.read_bytes())
        ]
        writes = {
            tuple(cell["at"]): cell["to"]["block"] for cell in cells if cell["kind"] == "write"
        }
        # Water fills exactly the band's columns from the bed to the level, at no other height.
        water = {at for at, block in writes.items() if block == "minecraft:water"}
        expected = {(x, y, z) for x, z in band for y in WATER_YS}
        assert water == expected, sorted(water ^ expected)
        bed = {
            (x, z) for (x, y, z), block in writes.items() if y == -63 and block == "minecraft:sand"
        }
        assert band <= bed, sorted(band - bed)
        # Each bank holds the water: the crossing world's dirt beside it, lined with the shore.
        for x, z in sorted(banks):
            for y in WATER_YS:
                assert writes.get((x, y, z)) == "minecraft:sand", ((x, y, z), writes.get((x, y, z)))
        print(
            "curved channel: planned water on the Engine band of",
            len(band),
            "columns, lined banks on",
            len(banks),
        )
    for radius, subject, reason in (
        (
            "[-4, 2]",
            {"element": full("canal"), "member": "radius", "row": 0},
            "Corner radius 1 for canal is -4 blocks.",
        ),
        ("[4]", {"element": full("canal"), "member": "radius"}, "Corner radii for canal hold 1 entry,"),
    ):
        with tempfile.TemporaryDirectory() as tmp:
            site, inputs = curved_channel_site(target, tmp, radius)
            # Planning waits for the earthwork's solve; the radius itself gets no finding.
            event = run(ae, site, "plan", *inputs, expect=1)[-1]
            assert waits_for(event, "grade"), event
            refused = run(
                ae,
                site,
                "solve",
                "grade",
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                *inputs,
                expect=1,
            )[-1]
            assert [(f["code"], f["cause"]) for f in refused["findings"]] == [
                ("AE8026", "stopped")
            ], refused
            result = refused["result"]
            (stop,) = result["report"]["stops"]
            assert result["outcome"] == "stopped" and stop["subject"] == subject, result
            assert stop["reason"].startswith(reason), stop
            print("radius", radius, "plans without a finding and stops the solve:", stop["reason"])


def crown_leaf(distance):
    return {**OAK_LEAF, "properties": {**LEAF_DEFAULT, "distance": str(distance)}}


# A dependent's structure needs the box over the road's columns, three cells high. One tree stands in
# it and another stands beside it, with a crown that hangs above it and holds up two leaves of the
# first.
PLANTS_ABOUT_A_ROOM = {
    **{(7, y, 7): OAK_LOG for y in (-60, -59, -58, -57)},
    (7, -56, 7): crown_leaf(1),
    (6, -57, 7): crown_leaf(1),
    (5, -57, 7): crown_leaf(2),
    (7, -57, 8): crown_leaf(1),
    (8, -57, 7): crown_leaf(1),
    (8, -58, 7): crown_leaf(1),
    (9, -57, 7): crown_leaf(2),
    **{(12, y, 7): OAK_LOG for y in (-60, -59, -58, -57, -56, -55)},
    (11, -55, 7): crown_leaf(1),
    (10, -55, 7): crown_leaf(2),
    (9, -55, 7): crown_leaf(3),
    (9, -56, 7): crown_leaf(3),
    (9, -55, 8): crown_leaf(4),
    (8, -60, 6): GRASS_PLANT,
    (6, -60, 8): {"block": TALL_GRASS, "properties": {"half": "lower"}},
    (6, -59, 8): {"block": TALL_GRASS, "properties": {"half": "upper"}},
}
TAKEN_FROM_THE_ROOM = {
    *((7, y, 7) for y in (-60, -59, -58, -57)),
    (7, -56, 7), (6, -57, 7), (5, -57, 7), (7, -57, 8), (8, -58, 7),
    (8, -60, 6), (6, -60, 8), (6, -59, 8),
}
ROOM = "fixture_clearance room { box = { min = [6, -60, 6] max = [9, -58, 8] } }\n"
SNOW = {"block": "minecraft:snow", "properties": {"layers": "1"}}


VINE_SIDES = ("east", "north", "south", "up", "west")


def vine(side):
    """A vine that hangs on the block on this side of it."""
    properties = {name: str(name == side).lower() for name in VINE_SIDES}
    return {"block": "minecraft:vine", "properties": properties}


# A tree in the room and one beside it, with a vine on the second trunk that touches the last leaf
# of the first crown. The leaf is the second tree's by the vine, and only the first one holds it up.
VINED_PAIR = {
    **{(7, y, 7): OAK_LOG for y in (-60, -59, -58, -57)},
    **{(x, -57, 7): crown_leaf(x - 7) for x in (8, 9, 10)},
    (11, -57, 7): vine("east"),
    **{(12, y, 7): OAK_LOG for y in (-60, -59, -58, -57, -56, -55)},
    (12, -54, 7): crown_leaf(1),
    (13, -55, 7): crown_leaf(1),
}
# The same, with a third tree whose vine takes a leaf from the second.
VINED_ROW = {
    **VINED_PAIR,
    **{(12, -57, z): crown_leaf(7 - z) for z in (6, 5, 4)},
    (12, -57, 3): vine("north"),
    **{(12, y, 2): OAK_LOG for y in (-60, -59, -58, -57, -56)},
}


def verify_clearing_stops_at_a_vine(runtime, target, road_jar):
    """A dependent stops where felling its tree would leave a neighbor's leaf with no log, as an
    earthwork over the same box does.

    Widening the room by that leaf would fell the neighbor, and in a row the next tree too.
    """
    for plants in (VINED_PAIR, VINED_ROW):
        with tempfile.TemporaryDirectory() as tmp:
            ae = runtime / "ae"
            sides = {name: ["false", "true"] for name in VINE_SIDES}
            road = RaisedRoad(
                ae, target, Path(tmp), road_jar, plants=plants,
                families={"minecraft:vine": tree_block(sides, vine(None)["properties"])},
            )
            site = road.site
            inputs = "--registry", road.registry, "--snapshot", road.pristine
            grade = (assembly(site) / "grade.ae").read_text()

            def stop(element, component, solver):
                result = run(
                    ae, site, "solve", element, "--component", component, "--solver", solver,
                    *inputs, expect=1,
                )[-1]["result"]
                assert result["outcome"] == "stopped", result
                (found,) = result["report"]["stops"]
                assert found["box"] == {"min": [10, -57, 7], "max": [10, -57, 7]}, found
                return found["reason"]

            (assembly(site) / "grade.ae").unlink()
            (assembly(site) / "room.ae").write_text(ROOM)
            assert "with no log to hold them up" in stop("room", "roadfixture", "clearance")
            (assembly(site) / "room.ae").unlink()
            (assembly(site) / "grade.ae").write_text(grade)
            road.publish(road.pristine, -61)
            assert "without support" in stop("grade", "earthworks", "earthwork")
    print("dependent clearing: stops at a leaf that a vine gives a neighbor, as the earthwork does")


def oak_beside(x, z):
    """An oak with a four block trunk, a leaf on each side of its top and one above it."""
    cells = {(x, y, z): OAK_LOG for y in (-60, -59, -58, -57)}
    for leaf in ((x - 1, -57, z), (x + 1, -57, z), (x, -57, z - 1), (x, -57, z + 1), (x, -56, z)):
        cells[leaf] = crown_leaf(1)
    return cells


def tree_families():
    """The blocks of an oak and of a vine, for a registry."""
    leaf = {
        "distance": [str(steps) for steps in range(1, 8)],
        "persistent": ["false", "true"],
        "waterlogged": ["false", "true"],
    }
    sides = {name: ["false", "true"] for name in VINE_SIDES}
    return {
        OAK_LOG["block"]: tree_block({"axis": ["x", "y", "z"]}, {"axis": "y"}),
        OAK_LEAF["block"]: tree_block(leaf, LEAF_DEFAULT),
        "minecraft:vine": tree_block(sides, vine(None)["properties"]),
    }


# A vine that hangs on the leaf west of the oak at X 11, Z 6, and on nothing else.
STRAY_VINE = (10, -57, 7)
# Trees about the platform, each with a leaf where the abutment first stands: the two cells of the
# abutment, the leaf among them, what the plan that moves the abutment off it leaves there, and what
# is found by a plan that solves over that and by the plan that then drops the abutment.
COVERED_LEAVES = (
    (
        "in the slope",
        {**oak_beside(11, 6), STRAY_VINE: vine("north")},
        [(10, -58, 6), (10, -57, 6)],
        (10, -57, 6),
        AIR,
        STANDING[:2],
        STANDING[1:2],
    ),
    (
        "under the platform",
        oak_beside(8, 6),
        [(7, -58, 6), (7, -57, 6)],
        (7, -57, 6),
        AIR,
        STANDING[:2],
        STANDING[1:2],
    ),
    (
        "that the platform fills over",
        {
            **{(8, y, 6): OAK_LOG for y in (-60, -59)},
            (7, -59, 6): crown_leaf(1),
            (8, -58, 6): crown_leaf(1),
        },
        [(7, -59, 6), (7, -58, 6)],
        (7, -59, 6),
        DIRT,
        STANDING,
        (),
    ),
)


def verify_leaf_of_a_felled_tree(runtime, target, road_jar):
    """An abutment covers a leaf, the earthwork fells its tree, and the abutment moves off.

    No log would hold the leaf, so the abutment gives back air. Dropping both designs still brings
    the tree back with the leaf, and the vine on it, from the earthwork's saved ground.
    """
    for label, tree, cells, leaf, left, settled, dropped in COVERED_LEAVES:
        with tempfile.TemporaryDirectory() as tmp:
            fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar, tree_families())
            first = changed_capture(fixture.site, fixture.pristine, tree)
            fixture.design(cells)
            fixture.solve_both(first)
            _, built = fixture.plan(first)

            fixture.design([(x - 1, y, z) for x, y, z in cells])
            fixture.solve_both(built)
            changes, moved = fixture.plan(built)
            assert changes[leaf] == left, changes
            solve_again_without_changes(fixture, moved, findings=settled)

            fixture.design([])
            fixture.solve_both(moved)
            _, removed = fixture.plan(moved, findings=dropped)
            fixture.publish(removed)
            fixture.grade("[]")
            result = fixture.solve("grade", "earthwork", "earthworks", removed)
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(fixture.site, result, "grade", "solved", "earthworks")
            changes, restored = fixture.plan(removed, findings=[("AE5007", full("abutment"))])
            assert restored == first, changes
            print(f"claimed cells: a leaf {label} goes with its tree and comes back with it")


def verify_leaf_of_a_lone_structure(runtime, target, road_jar):
    """A structure with no earthwork under it covers a leaf and moves off.

    The leaf comes back while its tree stands, and is air where somebody else has felled the tree.
    Where the same person left a vine on that leaf alone, air there would strand the vine, so the
    leaf goes back and the plan refuses it as one that would decay.
    """
    leaf = (10, -57, 6)
    plain = oak_beside(11, 6)
    vined = {**plain, STRAY_VINE: vine("north")}
    felled = {cell: AIR for cell in plain if cell != leaf}
    columns = [[(x, y, 6) for y in (-60, -59, -58, -57)] for x in (10, 9)]
    cases = (
        ("comes back while its tree stands", vined, {}, crown_leaf(1), ()),
        ("is air once its tree is felled", plain, felled, AIR, ()),
        ("goes back under a vine", vined, felled, crown_leaf(7), (("AE4161", full("abutment")),)),
    )
    for label, tree, felling, left, findings in cases:
        with tempfile.TemporaryDirectory() as tmp:
            fixture = AbutmentSite(runtime / "ae", target, Path(tmp), road_jar, tree_families())
            (assembly(fixture.site) / "grade.ae").unlink()

            def build(cells, capture):
                fixture.design(cells)
                result = fixture.solve("abutment", "abutment", "roadfixture", capture)
                assert result["outcome"] == "done" and not result["report"]["stops"], result
                accept_fixture(fixture.site, result, "abutment", "solved", "roadfixture")

            first = changed_capture(fixture.site, fixture.pristine, tree)
            build(columns[0], first)
            _, built = fixture.plan(first)
            later = changed_capture(fixture.site, built, felling)
            build(columns[1], later)
            changes, _ = fixture.plan(later, findings=findings)
            assert changes[leaf] == left, changes
            print(f"claimed cells: a leaf that a lone abutment moves off {label}")


def verify_planting_into_a_room(runtime, target, road_jar):
    """What an earthwork plants in a dependent's room stays there, since the dependent's removals
    lose to the planting. The earthwork has to stay out of the room itself, by replant = none or by
    a formation over it.
    """
    from planting_history import Grove

    ae = runtime / "ae"
    room = "fixture_clearance room { box = { min = [1, -58, 4] max = [6, -56, 7] } }\n"
    planting = "replant = match replant_from = { min = [10,-59,9] max = [12,-57,9] }"
    for way in ("replant = none", "a formation over the room"):
        with tempfile.TemporaryDirectory() as tmp:
            site = road_site(ae, target, Path(tmp), road_jar)
            (assembly(site) / "data").mkdir()
            grove = Grove(ae, site, cut=False, water=False)
            grove.design(plant=True)
            untouched = grove.capture({})
            grove.accept(untouched)
            planted = grove.plan(untouched)
            done = grove.capture(planted)
            grove.accept(done)
            trees = set(grove.plants)
            assert trees <= set(planted), planted

            def solve_room(capture):
                (assembly(site) / "room.ae").write_text(room)
                result = run(
                    ae, site, "solve", "room", "--component", "roadfixture",
                    "--solver", "clearance", *capture,
                )[-1]["result"]
                assert result["outcome"] == "done" and not result["report"]["stops"], result
                accept_fixture(site, result, "room", "solved", "roadfixture")
                return result["report"]["summary"]

            def planned(capture):
                event = run(ae, site, "plan", *capture)[-1]
                assert event["event"] == "finished", event
                silent = sorted((f["code"], f["name"]) for f in event["findings"])
                return planned_changes(site / event["path"]), silent

            assert solve_room(done).startswith("Clears 8 blocks."), "the room holds the trees"
            changes, silent = planned(done)
            assert changes == {}, changes
            assert silent == [("AE5007", full("grade")), ("AE5007", full("room"))], silent

            (assembly(site) / "room.ae").unlink()
            (assembly(site) / "data/solved/room.solved").unlink()
            grade = (assembly(site) / "grade.ae").read_text()
            assert planting in grade and "fits = [crest]" in grade, grade
            if way == "replant = none":
                (assembly(site) / "grade.ae").write_text(grade.replace(planting, "replant = none"))
            else:
                stations = [[x, -59, z] for x in range(1, 7) for z in range(4, 8)]
                (assembly(site) / "road.ae").write_text(f"fixture_road road {{ stations = {stations} }}\n")
                result = run(
                    ae, site, "solve", "road", "--component", "roadfixture", "--solver", "stations",
                    *done,
                )[-1]["result"]
                accept_fixture(site, result, "road", "formation", "roadfixture")
                (assembly(site) / "grade.ae").write_text(grade.replace("fits = [crest]", "fits = [crest, road]"))
            grove.accept(done)
            changes, _ = planned(done)
            assert {cell: changes.get(cell) for cell in trees} == dict.fromkeys(trees, AIR), changes

            cleared = grove.capture(planted | changes)
            grove.accept(cleared)
            assert solve_room(cleared).startswith("Clears 0 blocks.")
            assert planned(cleared)[0] == {}
        print("dependent clearing: an earthwork stays out of the room with", way)


def verify_clearing_under_snow(runtime, target, road_jar):
    """A dependent takes the snow that lies on a crown that it fells, by asking the Engine what its
    removals would leave without support.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        layers = [str(layer) for layer in range(1, 9)]
        road = RaisedRoad(
            ae, target, Path(tmp), road_jar,
            plants={**PLANTS_ABOUT_A_ROOM, (7, -55, 7): SNOW},
            families={SNOW["block"]: tree_block({"layers": layers}, SNOW["properties"])},
        )
        (assembly(road.site) / "grade.ae").unlink()
        (assembly(road.site) / "room.ae").write_text(ROOM)
        inputs = "--registry", road.registry, "--snapshot", road.pristine
        result = run(
            ae, road.site, "solve", "room", "--component", "roadfixture", "--solver", "clearance",
            *inputs,
        )[-1]["result"]
        assert result["outcome"] == "done" and not result["report"]["stops"], result
        accept_fixture(road.site, result, "room", "solved", "roadfixture")
        event = run(ae, road.site, "plan", *inputs)[-1]
        assert event["event"] == "finished" and not event["findings"], event
        changes = planned_changes(road.site / event["path"])
        assert changes == dict.fromkeys(TAKEN_FROM_THE_ROOM | {(7, -55, 7)}, AIR), changes
        print("dependent clearing: the snow on the felled crown goes with it")


def verify_dependent_clearing(runtime, target, road_jar):
    """A dependent takes from a box the cells that an earthwork takes under a road with that box.

    The road at ground level keeps three cells clear over its columns, which is the dependent's box.
    Both then stand in one site. Their removals of one tree plan as one, and each solves again once
    it is gone. An earthwork that lets the space go puts the tree back into the box, and the
    dependent, which wrote nothing on its last solve, is not stale for it.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        road = RaisedRoad(ae, target, Path(tmp), road_jar, plants=PLANTS_ABOUT_A_ROOM)
        site, pristine = road.site, road.pristine
        grade = (assembly(site) / "grade.ae").read_text()

        def inputs(capture):
            return "--registry", road.registry, "--snapshot", capture

        def planned(capture, *silent):
            event = run(ae, site, "plan", *inputs(capture))[-1]
            assert event["event"] == "finished", event
            found = sorted((f["code"], f["name"]) for f in event["findings"])
            assert found == sorted(("AE5007", full(name)) for name in silent), event
            return planned_changes(site / event["path"])

        def solve_stale(capture):
            offers, summaries = [], {}
            for result in run(ae, site, "solve", "--stale", *inputs(capture))[-1]["review"]:
                assert not result["report"]["stops"], result
                uri = result["edit"]["documentChanges"][0]
                uri = uri.get("designUri", uri.get("newUri"))
                name = uri.rsplit("/", 1)[-1].split(".")[0]
                component = "roadfixture" if name == "room" else "earthworks"
                offers.append((result, name, "solved", component))
                summaries[name] = result["report"]["summary"]
            accept_review(site, offers)
            return summaries

        (assembly(site) / "grade.ae").unlink()
        (assembly(site) / "room.ae").write_text(ROOM)
        result = run(
            ae, site, "solve", "room", "--component", "roadfixture", "--solver", "clearance",
            *inputs(pristine),
        )[-1]["result"]
        assert result["outcome"] == "done" and not result["report"]["stops"], result
        summary = "Clears 12 blocks. 0 of 12 columns stand on rock."
        assert result["report"]["summary"] == summary, result
        accept_fixture(site, result, "room", "solved", "roadfixture")
        alone = planned(pristine)
        assert alone == dict.fromkeys(TAKEN_FROM_THE_ROOM, AIR), alone

        solved_room = assembly(site) / "data/solved/room.solved"
        # Accepting the earthwork alone writes a table without the room, which comes back below.
        owner = json.loads(binding_table(site).read_bytes())["data/solved/room.solved"]
        aside = Path(tmp) / "room.solved"
        solved_room.rename(aside)
        (assembly(site) / "room.ae").unlink()
        (assembly(site) / "grade.ae").write_text(grade)
        road.publish(pristine, -61)
        earthwork = planned_changes(road.earthwork(pristine))
        assert earthwork == alone, sorted(set(earthwork) ^ set(alone))

        aside.rename(solved_room)
        (assembly(site) / "room.ae").write_text(ROOM)
        bind(site, {"data/solved/room.solved": owner})
        assert planned(pristine, "road") == alone
        print("dependent clearing:", len(alone), "cells, as the earthwork over the same box")

        cleared = changed_capture(site, pristine, alone)
        refused = run(ae, site, "plan", *inputs(cleared), expect=1)[-1]
        stale = sorted(f["name"] for f in refused["findings"] if f["code"] == "AE3005")
        assert refused["event"] == "refused" and stale == [full("grade"), full("room")], refused
        summaries = solve_stale(cleared)
        assert summaries["room"] == "Clears 0 blocks. 0 of 12 columns stand on rock.", summaries
        assert planned(cleared, "grade", "road", "room") == {}

        (assembly(site) / "grade.ae").write_text(grade.replace("fits = [road]", "fits = []"))
        assert sorted(solve_stale(cleared)) == ["grade"]
        returned = planned(cleared, "road", "room")
        assert set(returned) == TAKEN_FROM_THE_ROOM, sorted(returned)
        restored = changed_capture(site, cleared, returned)
        assert restored == pristine
        assert sorted(solve_stale(restored)) == ["grade"], "the room saw the tree return"
        print("dependent clearing: the earthwork gives back", len(returned), "cells into the box")


def verify_new_earthworks(runtime, target, road_jar):
    """An earthwork waits for its first solve, and a solve of the stale set picks it up.

    It waits for nothing else to be picked up: a water body is never solved, and a solved road
    stays as it is. Each of two that wait is solved by name beside the other. One that fits a road
    with no formation stops until the road is solved.
    """
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = road_site(ae, target, Path(tmp), road_jar)
        inputs = crossing_world(site)

        def earthwork(name, low, high, member):
            (assembly(site) / f"{name}.ae").write_text(
                f"earthwork {name} {{\n"
                f"  areas = [{{ box = {{ min = [{low[0]},-64,{low[1]}]"
                f" max = [{high[0]},-52,{high[1]}] }} }}]\n"
                f"  cut_slope = 1\n  fill_slope = 1\n  replant = none\n  {member}\n}}\n"
            )

        def pad(x, z):
            return f"pads = [{{ box = {{ min = [{x},-64,{z}] max = [{x},-56,{z}] }} level = -60 }}]"

        def solve(element, solver, component, expect=0):
            return run(
                ae, site, "solve", element, "--component", component, "--solver", solver, *inputs,
                expect=expect,
            )[-1]

        def accept(element, result, member="solved", component="earthworks"):
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(site, result, element, member, component)

        def solve_road(name, station):
            (assembly(site) / f"{name}.ae").write_text(
                f"fixture_road {name} {{ stations = [{station}] }}\n"
            )
            result = solve(name, "stations", "roadfixture")["result"]
            accept(name, result, "formation", "roadfixture")

        def solve_stale():
            offers = []
            for result in run(ae, site, "solve", "--stale", *inputs)[-1]["review"]:
                name = Path(result["edit"]["documentChanges"][0]["newUri"]).stem
                assert not result["report"]["stops"], result
                offers.append((result, name, "solved", "earthworks"))
            accept_review(site, offers)
            return sorted(name for _, name, _, _ in offers)

        def refused_plan():
            """The refused plan, without the note that a fixture road writes nothing."""
            event = run(ae, site, "plan", *inputs, expect=1)[-1]
            event["findings"] = [f for f in event["findings"] if f["code"] != "AE5007"]
            return event

        (assembly(site) / "pond.ae").write_text(
            "water_body pond { shape = lake points = [[3, 0, 3], [6, 0, 3], [6, 0, 6], [3, 0, 6]]"
            ' level = -61 depth = 2 shore = "minecraft:sand" }\n'
        )
        earthwork("basin", (0, 0), (9, 9), "fits = [pond]")
        assert waits_for(refused_plan(), "basin")
        assert solve_stale() == ["basin"]
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished" and not event["findings"], event
        water = planned_changes(site / event["path"]).values()
        assert any(state["block"] == "minecraft:water" for state in water), sorted(water, key=str)
        print("new earthwork: one that fits only a water body is solved with the stale set")

        solve_road("road", "[13, -60, 13]")
        earthwork("bank", (11, 11), (15, 15), "fits = [road]")
        assert waits_for(refused_plan(), "bank")
        assert solve_stale() == ["bank"]
        print("new earthwork: one that fits a solved road is solved with the stale set")

        earthwork("north", (11, 0), (15, 4), pad(13, 2))
        earthwork("south", (0, 11), (4, 15), pad(2, 13))
        # South is offered before either is accepted, so each of the two solves while the other
        # waits. That offer read the store from before north, so south is solved again to accept it.
        offer = solve("south", "earthwork", "earthworks")["result"]
        assert offer["outcome"] == "done" and not offer["report"]["stops"], offer
        accept("north", solve("north", "earthwork", "earthworks")["result"])
        accept("south", solve("south", "earthwork", "earthworks")["result"])
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished", event
        # The fixture road lowers no forms, so its only finding is that it wrote nothing.
        assert [(f["code"], f["name"]) for f in event["findings"]] == [("AE5007", full("road"))], event
        print("new earthwork: each of two is solved by name while the other waits")

        (assembly(site) / "lane.ae").write_text("fixture_road lane { stations = [[7, -60, 13]] }\n")
        earthwork("verge", (5, 11), (9, 15), "fits = [lane]")
        stopped = solve("verge", "earthwork", "earthworks", expect=1)["result"]
        (stop,) = stopped["report"]["stops"]
        assert stop["reason"] == (
            "The element lane in Landforms to fit has no saved formation. Solve it and accept the"
            " proposal."
        ), stop
        solve_road("lane", "[7, -60, 13]")
        accept("verge", solve("verge", "earthwork", "earthworks")["result"])
        event = run(ae, site, "plan", *inputs)[-1]
        assert event["event"] == "finished", event
        assert {f["code"] for f in event["findings"]} == {"AE5007"}, event["findings"]
        print("new earthwork: one that fits an unsolved road is solved by name after the road")


TALL_PLANTS = ("tall_grass", "large_fern", "lilac", "rose_bush", "peony", "sunflower")


def verify_channel_through_tall_plants(runtime, target):
    """A channel takes both halves of each two-block plant on its bank and on its bed, and gives
    them back when it goes. The lining of a bank reaches no higher than the lower half.
    """
    families = {"minecraft:" + plant: TALL_PLANT_FAMILY for plant in TALL_PLANTS}
    # The channel covers X 4 and 5, so X 6 is its bank.
    plants = {
        (x, y, z): {"block": "minecraft:" + plant, "properties": {"half": half}}
        for z, plant in enumerate(TALL_PLANTS, 4)
        for x in (5, 6)
        for y, half in ((-60, "lower"), (-59, "upper"))
    }
    with tempfile.TemporaryDirectory() as tmp:
        ae = runtime / "ae"
        site = Path(tmp) / "site"
        shutil.copytree(target, site)
        for stale in ("grade.ae", "data"):
            path = assembly(site) / stale
            shutil.rmtree(path) if path.is_dir() else path.unlink()
        registry, flat = world(site, "stone", water=True, extra=families)
        planted = changed_capture(site, flat, plants)

        def solve_and_plan(capture, fits):
            (assembly(site) / "grade.ae").write_text(
                "earthwork grade {\n"
                "  areas = [{ box = { min = [1, -64, 1] max = [12, -52, 13] } }]\n"
                f"  cut_slope = 3\n  fill_slope = 3\n  replant = none\n{fits}}}\n"
            )
            inputs = "--registry", registry, "--snapshot", capture
            result = run(
                ae, site, "solve", "grade", "--component", "earthworks", "--solver", "earthwork",
                *inputs,
            )[-1]["result"]
            assert result["outcome"] == "done" and not result["report"]["stops"], result
            accept_fixture(site, result, "grade", "solved", "earthworks")
            event = run(ae, site, "plan", *inputs)[-1]
            assert event["event"] == "finished", event
            assert not json.loads((site / event["path"] / "manifest.json").read_text())["blocking"]
            return planned_changes(site / event["path"])

        (assembly(site) / "canal.ae").write_text(
            "water_body canal { shape = channel points = [[5, 0, 3], [5, 0, 10]] width = 2"
            ' level = -61 depth = 2 shore = "minecraft:sand" }\n'
        )
        dug = solve_and_plan(planted, "  fits = [canal]\n")
        left = sorted(set(plants) - set(dug))
        assert not left, left
        assert all(dug[cell]["block"] != plants[cell]["block"] for cell in plants), dug

        (assembly(site) / "canal.ae").unlink()
        built = changed_capture(site, planted, dug)
        restored = solve_and_plan(built, "")
        assert changed_capture(site, built, restored) == planted
        print("channel through tall plants:", len(plants), "halves taken and given back")


# Each works on a copy of the site of its own, so they can run side by side.
SITE_CHECKS = (
    verify_tree_at_capture_edge,
    verify_curved_channel,
    verify_platform_moved_down,
    verify_cover_on_raised_pad,
    verify_channel_through_tall_plants,
)
# An earthwork solves again after the structure it fits has been built, moved or removed. The road
# fixture's abutment wins the cells it shares with the earthwork. It stands partly in the ground,
# partly above its platform and partly inside an opening, and publishes its claims from its ground
# history.
CLAIMED_CELL_CHECKS = (
    verify_covered_fill,
    verify_built_and_moved_abutment,
    verify_removed_abutment,
    verify_support_left_to_the_plan,
    verify_plant_owed_past_cut_ground,
    verify_leaf_of_a_felled_tree,
    verify_leaf_of_a_lone_structure,
    verify_cleared_plant_bears_nothing,
    verify_floor_lowered_and_raised,
)
# A tunnel keeps its passage open under the test road.
KEPT_OPEN_CHECKS = (
    *(functools.partial(verify_passage_under_road, number) for number in range(3)),
    verify_moved_passage,
    verify_two_passages,
    verify_lined_passage,
    verify_cut_over_bore,
    verify_passage_stops,
)
# The slowest come first, so that none of them runs on alone at the end.
ROAD_CHECKS = (
    *CLAIMED_CELL_CHECKS,
    *KEPT_OPEN_CHECKS,
    *(functools.partial(verify_plant_a_structure_splits, label) for label in split_plant_cases()),
    verify_running_water,
    *(
        functools.partial(verify_structure_moved_over_a_plant, way, plant)
        for plant in (TALL_GRASS, "minecraft:peony")
        for way in ("up", "down")
    ),
    verify_structure_where_a_plant_was_cleared,
    verify_plant_grown_in_a_saved_column,
    verify_older_levels,
    verify_opening_crossing,
    verify_dependent_exports,
    verify_dependent_clearing,
    verify_clearing_under_snow,
    verify_clearing_stops_at_a_vine,
    verify_planting_into_a_room,
    verify_dependent_history,
    verify_staged_pier,
    verify_raised_formation,
    verify_opening_after_build,
    verify_opening_through_cave_plants,
    verify_long_road,
    verify_given_up_end,
    verify_new_earthworks,
)


def verify(runtime, target, extension_api, authoring_api, earthworks_authoring, road_jar=None):
    checks = [
        functools.partial(
            verify_formation_example,
            runtime,
            target,
            extension_api,
            authoring_api,
            earthworks_authoring,
        ),
        functools.partial(verify_landform_point_elevations, runtime / "ae", target),
        functools.partial(verify_edits_of_the_example, runtime / "ae", target),
        functools.partial(verify_house_in_the_way, runtime),
        functools.partial(verify_combined_history, runtime),
    ]
    checks += [functools.partial(on_private_site, check, runtime, target) for check in SITE_CHECKS]
    if road_jar is not None:
        checks += [
            functools.partial(on_private_site, check, runtime, target, road_jar)
            for check in ROAD_CHECKS
        ]
    run_checks(checks)


def verify_edits_of_the_example(ae, target):
    """One site through all of these, in this order: each starts from what the last one left."""
    with private_site(target) as site:
        verify_presentation(ae, site)
        verify_pad_stop(ae, site)
        verify_area_floor_stop(ae, site)
        verify_retired_write_floor_stop(ae, site)
        verify_survey(ae, site)
        verify_unreadable_solution(ae, site)
        verify_legacy_ground_recovery(ae, site)
        verify_example(ae, site)
        restore_golden_design(site)
        plan = ("plan", *selectors(site, "bedrock"))
        docs = assembly(site) / "grade.ae"
        design = docs.read_text()
        solved = assembly(site) / "data/solved/grade.solved"
        data = solved.read_bytes()

        def good():
            event = run(ae, site, *plan)[-1]
            print(event)
            assert (
                event["event"] == "finished"
                and [(f["code"], f["name"]) for f in event["findings"]] == []
            )
            return site / event["path"]

        first = good()
        original = hashes(first)
        shutil.rmtree(first)
        assert original == hashes(good())
        print("repeat plan:", sha(canonical(original)), original)

        def rejected(code, text):
            event = run(ae, site, *plan)[-1]
            findings = event["findings"]
            print(findings)
            assert json.loads((site / event["path"] / "manifest.json").read_text())["blocking"]
            assert not any((site / event["path"] / "cells").glob("*.json")), (
                "refused element emitted cells"
            )
            assert any(f["code"] == code and text in json.dumps(f) for f in findings), findings

        for old, new in [
            ("earthwork grade {", "earthwork grade {\n  bench_width = 4"),
            ("height = 1", "height = 2"),
            ("level = -61", "level = -60"),
        ]:
            docs.write_text(design.replace(old, new))
            assert_stale_plan(ae, site, plan[1:])
        # Both forms bind. Any authored record changes the own digest and requires a new solution.
        terrace = "terraces = [{ box = { min = [4,-64,4] max = [10,-56,10] } step = 2 min_width = 4"
        for fields in ("", " shape = axis axis = z edge_smooth = 0 edge_slope = 2/6"):
            docs.write_text(
                design.replace(
                    "earthwork grade {", "earthwork grade {\n  " + terrace + fields + " }]"
                )
            )
            assert_stale_plan(ae, site, plan[1:])
        docs.write_text(design + "\nsettings earthworks { bench_width = 4 }\n")
        assert_stale_plan(ae, site, plan[1:])
        docs.write_text(design)
        write_recorded(site, solved, data[:-1] + bytes([data[-1] ^ 1]))
        assert_stale_plan(ae, site, plan[1:])
        write_recorded(site, solved, with_extra_byte(data))
        rejected("AE3003", "Restore both files of the last applied plan, or delete both and solve again.")
        solved.unlink()
        verify_terrace(ae, site, plan[1:])


def verify_terrace(ae, site, selectors):
    """Solve equivalent terraces through the real worker; omission only changes the digest."""
    design = (
        "earthwork grade {\n"
        "  areas = [{ box = { min = [4,-63,4] max = [10,-56,10] } }]\n"
        "  terraces = [{ box = { min = [5,-63,5] max = [9,-56,9] }"
        " step = 1 min_width = 2%s }]\n"
        "}\n"
    )

    def solve(fields):
        docs = assembly(site) / "grade.ae"
        source = design % fields
        docs.write_text(source)
        result = run(
            ae,
            site,
            "solve",
            "grade",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *selectors,
        )[-1]["result"]
        assert result["outcome"] == "done", result
        (solution,) = (site / file for file in result["files"] if Path(file).name == "solution")
        encoded = solution.read_bytes()
        assert encoded.startswith(b"AEJOBDAT\1"), result
        payload = encoded[13 + struct.unpack_from(">I", encoded, 9)[0] :]
        assert payload.startswith(b"AEWS\3"), result

        accept_fixture(site, result, "grade", "solved", "earthworks")
        assert docs.read_text() == source
        assert (assembly(site) / "data/solved/grade.solved").read_bytes() == encoded
        assert (assembly(site) / "data/stores/earthworks/grade/ground.aeground").is_file()
        event = run(ae, site, "plan", *selectors)[-1]
        manifest = (site / event["path"] / "manifest.json").read_bytes()
        assert not json.loads(manifest)["blocking"], event
        # The directory owns the history. Moving the pair must admit a re-solve under the new name.
        docs.write_text(source.replace("earthwork grade {", "earthwork bank {"))
        moved = (assembly(site) / "data/solved/grade.solved").rename(assembly(site) / "data/solved/bank.solved")
        owner = (assembly(site) / "data/stores/earthworks/grade").rename(assembly(site) / "data/stores/earthworks/bank")
        renamed = run(
            ae,
            site,
            "solve",
            "bank",
            "--component",
            "earthworks",
            "--solver",
            "earthwork",
            *selectors,
        )[-1]["result"]
        assert renamed["outcome"] == "done", renamed
        # Each variant starts a fresh solve, independent of the other variant's history.
        moved.unlink()
        (owner / "ground.aeground").unlink()
        owner.rmdir()
        return payload, manifest

    omitted, omitted_manifest = solve("")
    explicit, explicit_manifest = solve(" shape = axis axis = z edge_smooth = 8 edge_slope = 1/3")
    assert omitted[5:37] != explicit[5:37], "omission changed no own digest"
    assert omitted[37:-4] == explicit[37:-4], "equivalent terraces changed the solution operations"
    assert omitted_manifest != explicit_manifest, "the plan did not record the design change"
    print("terrace solve payloads:", sha(omitted), sha(explicit))
    print("terrace plan manifests:", sha(omitted_manifest), sha(explicit_manifest))


def verify_landform_point_elevations(ae, source):
    """A ridge's written Y binds the source while its X/Z line determines the edits."""
    with private_site(source) as site:
        shutil.rmtree(assembly(site) / "data")
        design = assembly(site) / "grade.ae"
        inputs = selectors(site, "stone")
        level_line = """
earthwork grade {
  areas = [{ box = { min = [4, -64, 4] max = [10, -56, 10] } }]
  cut_slope = 1 fill_slope = 1
  replant = none
  fits = [berm]
}
landform berm {
  shape = ridge
  points = [[6, -61, 5], [6, -61, 8]]
  height = 1
  width = 1
}
""".lstrip()

        def accept_and_plan(text):
            result = solve_example(ae, site, inputs)
            accept_fixture(site, result, "grade", "solved", "earthworks")
            assert design.read_text() == text
            event = run(ae, site, "plan", *inputs)[-1]
            assert event["event"] == "finished" and not event["findings"], event
            return planned_changes(site / event["path"])

        design.write_text(level_line)
        original = accept_and_plan(level_line)
        # Raising the surface shifts its three-block dirt profile up over the backing stone.
        expected = {
            (6, y, z): {"block": block, "properties": {}}
            for z in range(5, 9)
            for y, block in ((-63, "minecraft:stone"), (-60, "minecraft:dirt"))
        }
        assert original == expected, original

        varied_line = level_line.replace("[[6, -61, 5], [6, -61, 8]]", "[[6, -62, 5], [6, -50, 8]]")
        assert varied_line != level_line
        design.write_text(varied_line)
        assert_stale_plan(ae, site, inputs)
        revised = accept_and_plan(varied_line)
        assert revised == original, revised
        print("Landform points: different written elevations produce the same ridge edits")


def verify_presentation(ae, site):
    """Compare expected Inspector facts with default and written values from the real server."""
    geometry = assembly(site) / "inspector.ae"
    geometry.write_text(
        "water_body pond { shape = lake points = [[5,0,5],[8,0,5],[5,0,8]] level = -60 depth = 1 }\n"
        "terrace_edge crest { points = [[5,0,5],[8,0,5]] level = -60 }\n"
    )
    design = within("grade.ae")
    targets = [
        (design, 0),
        (design, 11),
        (within(geometry.name), 0),
        (within(geometry.name), 1),
    ]
    results, settings = presentation_replies(ae, site, targets)
    geometry.unlink()

    expected = json.loads((ROOT / "tests/presentation.json").read_text())
    expected_settings = {row[0]: tuple(row[1:]) for row in expected["settings"]}
    expected_links = {row[0]: tuple(row[1:]) for row in expected["links"]}
    expected_geometry = {row[0]: tuple(row[1:]) for row in expected["geometry"]}
    expected_choices = {(row[0], row[1]): tuple(row[2:]) for row in expected["choices"]}
    expected_bounds = {row[0]: tuple(row[1:]) for row in expected["bounds"]}
    assert all(
        len(expected[name]) == len(table)
        for name, table in (
            ("settings", expected_settings),
            ("links", expected_links),
            ("geometry", expected_geometry),
            ("choices", expected_choices),
            ("bounds", expected_bounds),
        )
    )

    actual, actual_choices, actual_links, actual_geometry, actual_bounds = {}, {}, {}, {}, {}
    site_values = {member["name"]: member["effectiveValue"] for member in settings["members"]}

    def condition_text(condition):
        return f"{condition['member']} = {', '.join(condition['words'])}" if condition else ""

    def collect(path, member, groups, parent_group="", site_setting=False):
        group = groups[member["group"]] if "group" in member else parent_group
        actual[path] = (
            member["label"],
            member["description"],
            member.get("unit", ""),
            str(member.get("default", "")),
            group,
        )
        if "default" in member:
            expected_type = int if member["type"] == "INTEGER" else str
            assert type(member["default"]) is expected_type, (path, member)
            assert member.get("value") is None and member.get("range") is None, (path, member)
        bounds = tuple(
            "" if member.get(key) is None else str(member[key])
            for key in ("minimum", "maximum", "singular")
        )
        if any(bounds):
            actual_bounds[path] = bounds
        if "coordinate" in member or "inherits" in member:
            actual_links[path] = (member.get("coordinate", ""), member.get("inherits", ""))
        if any(key in member for key in ("appliesWhen", "closedWhen", "footprint")):
            if "footprint" in member:
                assert member["footprint"] is True, (path, member)
            actual_geometry[path] = (
                condition_text(member.get("appliesWhen")),
                condition_text(member.get("closedWhen")),
                "true" if member.get("footprint") else "",
            )
        if "inherits" in member:
            assert "default" not in member, path
            assert member["inheritedValue"] == site_values[member["inherits"]], (path, member)
        else:
            assert "inheritedValue" not in member, path
        if not site_setting and member["type"] in ("ELEMENTS", "POSITIONS", "RECORDS"):
            assert member["singular"], path
        assert [choice["word"] for choice in member.get("choices", [])] == (
            member["words"] or []
        ), path
        for choice in member.get("choices", []):
            actual_choices[path, choice["word"]] = (choice["label"], choice["description"])
        if not site_setting:
            for field in member.get("fields") or []:
                collect(path + "." + field["name"], field, groups, group)

    def collect_group(kind, result, site_setting=False):
        groups = {group["id"]: group["label"] for group in result["groups"]}
        expected_groups = dict.fromkeys(
            row[4] for path, row in expected_settings.items() if path.startswith(kind + ".")
        )
        assert list(groups.values()) == list(expected_groups), (kind, groups, list(expected_groups))
        for member in result["members"]:
            collect(kind + "." + member["name"], member, groups, site_setting=site_setting)

    for kind, result in results.items():
        collect_group(kind, result)
    collect_group("earthworks", settings, site_setting=True)
    assert settings["block"] is None, settings
    for member in settings["members"]:
        source = "default" if "default" in member else "unset"
        assert member["valueSource"] == source, member
        assert member["effectiveValue"] == member.get("default"), member
        assert member["value"] is None and member["range"] is None, member

    for name in expected_settings.keys() | actual.keys():
        assert expected_settings.get(name) == actual.get(name), (
            name,
            expected_settings.get(name),
            actual.get(name),
        )
    for name in expected_choices.keys() | actual_choices.keys():
        assert expected_choices.get(name) == actual_choices.get(name), name

    assert expected_links == actual_links, (expected_links, actual_links)
    assert expected_geometry == actual_geometry, (expected_geometry, actual_geometry)
    for name in expected_bounds.keys() | actual_bounds.keys():
        assert expected_bounds.get(name) == actual_bounds.get(name), (
            name,
            expected_bounds.get(name),
            actual_bounds.get(name),
        )
    verify_written_settings(ae, site)
    print_presentation(results["earthwork"], settings)


def verify_written_settings(ae, site):
    """A real settings block changes the inherited value without hiding an element override."""
    settings_file = assembly(site) / "settings.ae"
    design_file = assembly(site) / "grade.ae"
    design = design_file.read_bytes()
    settings_file.write_text("settings earthworks { cut_slope = 1/2 clear = all }\n")
    design_file.write_bytes(
        design.replace(b"earthwork grade {", b"earthwork grade { cut_slope = 3/4")
    )
    try:
        results, settings = presentation_replies(ae, site, [(within(design_file.name), 0)])
        assert settings["block"]["path"] == within(settings_file.name), settings
        expected = {"cut_slope": "1/2", "clear": "all"}
        written = {
            member["name"]: member
            for member in settings["members"]
            if member["valueSource"] == "written"
        }
        assert written.keys() == expected.keys(), written
        for name, value in expected.items():
            member = written[name]
            assert member["value"] == member["effectiveValue"] == value and member["range"], member
        members = {member["name"]: member for member in results["earthwork"]["members"]}
        assert members["cut_slope"]["value"] == "3/4", members["cut_slope"]
        assert members["clear"]["value"] is None, members["clear"]
        for name, value in expected.items():
            assert members[name]["inheritedValue"] == value, members[name]
    finally:
        design_file.write_bytes(design)
        settings_file.unlink()


def print_presentation(grade, settings):
    members = {member["name"]: member for member in grade["members"]}
    (level,) = (field for field in members["pads"]["fields"] if field["name"] == "level")
    facts = ("label", "effectiveValue", "valueSource")
    sample = {
        "pads.level": {
            "coordinate": level["coordinate"],
            "value": members["pads"]["value"][0]["level"],
        },
        "cut_slope": {key: members["cut_slope"][key] for key in ("inherits", "inheritedValue")},
    }
    print("ae/workspace/members:", json.dumps(sample, sort_keys=True))
    print(
        "ae/workspace/settings:",
        json.dumps(
            {member["name"]: {key: member[key] for key in facts} for member in settings["members"]},
            sort_keys=True,
        ),
    )


if __name__ == "__main__":
    action, *args = sys.argv[1:]
    if action == "golden":
        path = assembly(FIXTURE) / "data/solved/grade.solved"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(golden())
    elif action == "install":
        install(*map(Path, args))
    elif action == "verify":
        runtime, *files = map(Path, args)
        with light_runtime(runtime) as light:
            verify(light, *files)
    else:
        raise SystemExit("expected golden, install or verify")
