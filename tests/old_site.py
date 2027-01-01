"""Convert a site that the last release of `ae` to have sites left behind, and hold the world to what
that release did with it: the plan, the unchanged repeat, the rollback and the next solve.

`old_site/built` was made with the `ae` of Engine bea7cefe98e1d346822006459ff35d2e0f31daa5 from the
fixture's site and example design: solve, plan, apply, then solve and plan again over what was built.
`old_site/unbuilt` holds the two files that the second solve replaced, and `old_site/rollback.json`
is what that `ae` then sent to roll the apply back. SOLVED_AGAIN is the solved file that it offered
when it solved `old_site/unbuilt` again over the same capture. No runtime that old is needed here, so
none of these can be made again by this check.
"""

import json
from pathlib import Path
import shutil
import sys
import tempfile

from fixture import run
from fixture_acceptance import sha
from fixture_apply import SERVER, scripted_mod
from fixture_world import ASSEMBLY, LOCK, assembly, full, records, solved_file, state

OLD = Path(__file__).resolve().parent / "old_site"
SOLVED_AGAIN = "sha256:2377c39cc513e24039275c9fd41f1d5ab008da3816c6de12196c429362f532e8"


def recorded_plans():
    """The old plan of the apply, and the one over the built ground."""
    built = OLD / "built"
    receipt = json.loads((built / "receipts/r-000000000001/receipt.json").read_bytes())
    plans = built / ".ae/plans"
    first = plans / receipt["plan_id"]
    (repeat,) = [path for path in plans.iterdir() if path != first]
    return first, repeat


def converted(ae, fixture, folder, built):
    """A copy of the old site, as it stood after the apply or just before it, turned into a world."""
    site = Path(folder).resolve() / "site"
    shutil.copytree(OLD / "built", site)
    if not built:
        shutil.copytree(OLD / "unbuilt", site, dirs_exist_ok=True)
        shutil.rmtree(site / "index")
        shutil.rmtree(site / "receipts")
        shutil.rmtree(site / ".ae/plans" / recorded_plans()[1].name)
    # The jars are not committed. The old site gets the ones the fixture has installed.
    (site / "ae.lock").write_bytes((fixture / LOCK).read_bytes())
    components = site / ".ae/components"
    components.mkdir()
    for jar in (state(fixture) / "components").glob("*.jar"):
        shutil.copyfile(jar, components / jar.name)

    convert = ("world", "convert", "--assembly", ASSEMBLY)
    preview = run(ae, site, *convert, "--preview")[-1]
    assert preview["client_refusals"] == [], preview
    run(ae, site, *convert, "--confirm", preview["fingerprint"])

    assert not (site / "site.ae").exists()
    assert (assembly(site) / "grade.ae").read_bytes() == (OLD / "built/grade.ae").read_bytes()
    return site


def capture_of(original):
    """The options that select the capture that the original plan was made from."""
    manifest = json.loads((original / "manifest.json").read_bytes())
    registry = manifest["files"]["registry.json"].removeprefix("sha256:")
    snapshot = manifest["info"]["snapshot"].removeprefix("sha256:")
    return "--registry", registry, "--snapshot", snapshot


def offered_by_the_next_solve(ae, site, original):
    """The digest of the solved file that the first solve in the world offers."""
    result = run(
        ae,
        site,
        "solve",
        "grade",
        "--component",
        "earthworks",
        "--solver",
        "earthwork",
        *capture_of(original),
    )[-1]["result"]
    assert result["outcome"] == "done", result
    (change,) = [
        change for change in result["edit"]["documentChanges"] if change["kind"] == "solvedFile"
    ]
    staged = "sha256:" + sha((site / solved_file(result)).read_bytes())
    assert staged == change["solutionFingerprint"], result["files"]
    return staged


def plan_over(ae, site, original):
    """Plan over the capture that the original plan was made from."""
    event = run(ae, site, "plan", *capture_of(original))[-1]
    assert event["event"] == "finished", event
    return site / event["path"], event["findings"]


def cells(plan):
    return [
        cell
        for page in sorted((plan / "cells").glob("*.json"))
        for cell in json.loads(page.read_bytes())
    ]


def same_plan(plan, original):
    """The two plans differ only in naming each element with its assembly."""
    expected = cells(original)
    for cell in expected:
        cell["owner"]["element"] = full(cell["owner"]["element"])
    assert cells(plan) == expected
    for name in ("order.json", "registry.json"):
        assert (plan / name).read_bytes() == (original / name).read_bytes(), name
    new, old = (json.loads((path / "manifest.json").read_bytes()) for path in (plan, original))
    assert new["elements"] == [full(name) for name in old["elements"]], new
    for name in ("blocking", "dimension", "roles"):
        assert new[name] == old[name], name


def check_plan(ae, fixture):
    original, _ = recorded_plans()
    with tempfile.TemporaryDirectory(prefix="earthworks-old-site-") as folder:
        site = converted(ae, fixture, folder, built=False)
        plan, findings = plan_over(ae, site, original)
        assert findings == [], findings
        assert cells(plan), plan
        same_plan(plan, original)
        assert offered_by_the_next_solve(ae, site, original) == SOLVED_AGAIN


def check_repeat_and_rollback(ae, fixture):
    original, repeat = recorded_plans()
    with tempfile.TemporaryDirectory(prefix="earthworks-old-site-") as folder:
        site = converted(ae, fixture, folder, built=True)
        # Where the gates that carry a build into their next world look for it.
        kept = records(site)
        assert (kept["receipts"] / "r-000000000001/receipt.json").is_file(), kept
        assert (kept["ownership"] / "manifest.json").is_file(), kept

        plan, findings = plan_over(ae, site, repeat)
        assert [(f["code"], f["name"]) for f in findings] == [("AE5007", full("grade"))], findings
        assert cells(plan) == [], plan
        same_plan(plan, repeat)
        accepted = "sha256:" + sha((assembly(site) / "data/solved/grade.solved").read_bytes())
        assert offered_by_the_next_solve(ae, site, repeat) == accepted

        manifest = json.loads((repeat / "manifest.json").read_bytes())
        with scripted_mod() as mod:
            mod.registry = (
                state(site) / "registry" / (manifest["files"]["registry.json"][7:] + ".json")
            )
            mod.snapshot = state(site) / "snapshots" / (manifest["info"]["snapshot"][7:] + ".json")
            servers = {
                SERVER: {
                    "key": "sandbox-key",
                    "port": mod.server_address[1],
                    "sandbox": True,
                    "sites": [str(site)],
                }
            }
            (site / "servers.json").write_text(json.dumps(servers))
            run(
                ae,
                site,
                "rollback",
                "r-000000000001",
                "--server",
                SERVER,
                "--servers",
                "servers.json",
            )
        (sent,) = mod.sent
        assert json.loads(sent) == json.loads((OLD / "rollback.json").read_bytes())


def main(runtime, fixture):
    ae, fixture = runtime / "ae", fixture.resolve()
    check_plan(ae, fixture)
    check_repeat_and_rollback(ae, fixture)
    print("converted old site: plan, unchanged repeat, rollback and next solve match")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
