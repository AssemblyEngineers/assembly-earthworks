"""Compare the pad picker with the offline solver in one JUnit-owned test site."""

import shutil
import sys
from pathlib import Path

from fixture_acceptance import accept_fixture
from fixture_capture import world
from fixture_publication import private_site
from fixture_runtime import ROOT
from fixture_session import presentation_replies

from fixture import run


def prepare(site):
    with private_site(ROOT / "build/fixture") as seed:
        shutil.copyfile(seed / "ae.lock", site / "ae.lock")
        shutil.copytree(seed / ".ae/components", site / ".ae/components")
    (site / "site.ae").write_text(
        'site pad_fixture { language = 1 uses = ["earthworks"]'
        ' dimension = "minecraft:overworld" bounds = { min = [0,-64,0] max = [15,12,15] } }\n'
    )


def settings(ae, site):
    replies, group = presentation_replies(ae, site, [("grade.ae", 0)])
    members = {field["name"]: field for field in replies["earthwork"]["members"]}
    for name in ("cut_slope", "fill_slope", "bench_every", "bench_width"):
        field = members[name]
        value = field.get("value")
        print(f"{name}={field['inheritedValue'] if value is None else value}")
    for field in group["members"]:
        if field["name"] in ("shore_hold", "shore_blend"):
            print(f"{field['name']}={field['effectiveValue']}")


def solve(ae, site, operation):
    if operation == "accept":
        prepare(site)
    registry, snapshot = world(site, "stone", ground_y=5, soil_depth=2)
    args = (
        "solve",
        "grade",
        "--component",
        "earthworks",
        "--solver",
        "earthwork",
        "--registry",
        registry,
        "--snapshot",
        snapshot,
    )
    result = run(ae, site, *args, expect=1 if operation == "stopped" else 0)[-1]["result"]
    if operation == "accept":
        accept_fixture(site, result, "grade", "solved", "earthworks")
    elif result["outcome"] != operation:
        raise AssertionError(result)
    elif operation == "stopped":
        for stop in result["report"]["stops"]:
            print(stop["reason"])


def main(operation, ae):
    site = Path.cwd()
    if site.parent != (ROOT / "build").resolve() or not site.name.startswith("pad-picker-"):
        raise ValueError("Expected the disposable pad picker test directory")
    if operation == "settings":
        settings(ae, site)
    elif operation in ("accept", "done", "stopped"):
        solve(ae, site, operation)
    else:
        raise ValueError(f"Unknown operation {operation}")


if __name__ == "__main__":
    main(*sys.argv[1:])
