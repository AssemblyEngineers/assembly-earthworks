"""Accept a closed-document solve in an exclusively owned test site."""

import fcntl
import json
import os
import re
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

from fixture_runtime import sha


def digest(data):
    return "sha256:" + sha(data)


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def check_path(path):
    require(path == path.resolve(), f"Expected a direct path to {path}")
    return path


def offer_path(uri, expected):
    parsed = urlsplit(uri)
    require(
        parsed.scheme == "file" and not (parsed.netloc or parsed.query or parsed.fragment),
        f"Expected a local file URI for {expected}",
    )
    require(Path(unquote(parsed.path, errors="strict")) == expected, f"Expected {expected}")
    return check_path(expected)


def store_fingerprint(root):
    """Owners have an entry even when empty. Sort the complete names with their trailing slash."""
    entries = []
    if root.exists():
        for child in root.iterdir():
            check_path(child)
            if child.is_dir():
                entries.append([child.name + "/", None])
                files = child.iterdir()
            else:
                files = [child]
            for file in files:
                require(check_path(file).is_file(), f"Expected a store file at {file}")
                entries.append([file.relative_to(root).as_posix(), digest(file.read_bytes())])
    encoded = json.dumps(sorted(entries), separators=(",", ":"), ensure_ascii=False)
    return digest(encoded.encode())


@contextmanager
def acceptance_lock(directory):
    check_path(directory)
    path = directory / "solver-store-accept.lock"
    with os.fdopen(os.open(path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600), "r+b") as held:
        fcntl.lockf(held, fcntl.LOCK_EX)
        require(
            not os.path.lexists(directory / "solver-store-accept.pending"),
            "A previous acceptance still needs recovery",
        )
        yield


@dataclass(frozen=True)
class Replacement:
    target: Path
    content: bytes
    previous: bytes | None

    @classmethod
    def read(cls, change, source, target, fingerprint):
        payload = offer_path(change["oldUri"], source).read_bytes()
        require(digest(payload) == fingerprint, f"The staged file changed at {source}")
        offer_path(change["newUri"], target)
        return cls(target, payload, target.read_bytes() if target.exists() else None)


def solution_update(site, stage, solved, element, member):
    require(solved["kind"] == "solvedFile" and solved["version"] is None, "Expected a closed file")
    design = offer_path(solved["designUri"], site / (element + ".ae"))
    require(digest(design.read_bytes()) == solved["designFingerprint"], "The design changed")
    update = Replacement.read(
        solved,
        stage / "solution",
        site / "data/solved" / (element + "." + member),
        solved["solutionFingerprint"],
    )
    current = digest(update.previous) if update.previous is not None else None
    require(current == solved["previousFingerprint"], "The accepted solution changed")
    return update


def checked_store(site, solved, store, component):
    """Return the root of the offered store, which must be the one this solve read."""
    directory = "data/stores/" + component
    require(
        store["kind"] == "solverStore" and store["directory"] == directory,
        "Expected an Earthworks store" if component == "earthworks" else f"Expected a {component} store",
    )
    for key in ("solutionFingerprint", "designFingerprint"):
        require(store[key] == solved[key], f"The store and solution disagree on {key}")
    root = check_path(site / directory)
    require(store_fingerprint(root) == store["fingerprint"], "The accepted store changed")
    return root


def ground_update(site, stage, solved, store, element, component):
    root = checked_store(site, solved, store, component)
    (ground,) = store["files"]
    name = element + "/ground.aeground"
    require(ground["path"] == name, f"Expected {name}")
    return Replacement.read(ground, stage / "store" / name, root / name, ground["fingerprint"])


def replace_files(directory, updates):
    """Stage both sides before replacing either. Restore earlier moves if a later move fails."""
    with TemporaryDirectory(dir=directory) as folder:
        staging = Path(folder)
        created = []
        moved = []
        try:
            for index, update in enumerate(updates):
                (staging / f"next-{index}").write_bytes(update.content)
                if update.previous is not None:
                    (staging / f"old-{index}").write_bytes(update.previous)
                for parent in reversed(update.target.parents):
                    if not parent.exists():
                        parent.mkdir()
                        created.append(parent)
            for index, update in enumerate(updates):
                os.replace(staging / f"next-{index}", update.target)
                moved.append((index, update))
        except OSError:
            for index, update in reversed(moved):
                if update.previous is None:
                    update.target.unlink()
                else:
                    os.replace(staging / f"old-{index}", update.target)
            for parent in reversed(created):
                parent.rmdir()
            raise


def accept_fixture(site, result, element, member, component):
    """Verify the complete pair under the same store lock used by the Engine."""
    site = site.resolve(strict=True)
    require(result["outcome"] == "done" and result["refused"] is None, "Expected a completed solve")
    require(re.fullmatch("[a-f0-9]{64}", result["job"]), "Invalid job id")
    for name in (element, member):
        require(re.fullmatch("[a-z][a-z0-9_]*", name), "Invalid fixture name")
    stage = site / ".ae/jobs" / result["job"]
    solved, *stores = result["edit"]["documentChanges"]
    with acceptance_lock(site / ".ae"):
        solution = solution_update(site, stage, solved, element, member)
        updates = [solution]
        if (component, element) == ("roadfixture", "room"):
            require(not stores, "A clearance keeps no saved ground")
        elif component == "earthworks" or (component, member) == ("roadfixture", "solved"):
            (store,) = stores
            updates.append(ground_update(site, stage, solved, store, element, component))
        else:
            # A formation solver that reads its component's store is offered it with no file.
            require(
                component in {"roadfixture", "grade_markers"} and member == "formation",
                "Unexpected fixture offer",
            )
            for store in stores:
                checked_store(site, solved, store, component)
                require(not store["files"], "Unexpected fixture offer")
        replace_files(site / ".ae", updates)
    return sha(solution.content)
