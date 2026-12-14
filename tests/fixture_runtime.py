"""Resolve the pinned offline Engine, including the physics component used by plans."""

import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
PIN = json.loads((ROOT / "gradle/engine-runtime.json").read_text())
REVISION = PIN["revision"]
DEFAULT_RUNTIME = Path.home() / PIN["path"]
RUNTIME_MODULES = frozenset({
    "cli.jar", "engine.jar", "sync-protocol.jar", "canonical-json.jar",
    "extension-api.jar", "authoring.jar", "authoring-api.jar", "lsp.jar",
    "serve.jar", "workspace.jar", "world.jar",
})
API_JARS = {"extension-api.jar", "authoring-api.jar"}
PACK = Path("packs/vanilla-1.20.1/vanilla-1.20.1.jar")
PACK_DIGEST = PIN["vanillaSha256"]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def _jar_names(entries, prefix=""):
    """Both formats must describe flat module paths under the runtime's lib directory."""
    if not isinstance(entries, list):
        raise ValueError("Expected an Engine jar list")
    names = set()
    for entry in entries:
        if not isinstance(entry, str) or not entry.endswith(".jar"):
            raise ValueError("Invalid Engine jar name")
        name = Path(entry).name
        if name == ".jar" or entry != prefix + name or name in names:
            raise ValueError(f"Invalid or duplicate Engine jar: {entry}")
        names.add(name)
    missing = RUNTIME_MODULES - names
    if missing:
        raise ValueError(f"Missing Engine modules: {', '.join(sorted(missing))}")
    return names


def _candidate(runtime, manifest):
    if manifest.get("source_revision") != REVISION:
        raise ValueError("Engine candidate revision does not match the pinned revision")
    hashes = manifest.get("runtime_sha256")
    if not isinstance(hashes, dict) or not API_JARS.issubset(hashes):
        raise ValueError("Missing Engine API hashes")
    # Early candidates have no launch description. They still need the entire Engine.
    if "launch" not in manifest:
        return _jar_names([jar.name for jar in (runtime / "lib").glob("*.jar")])
    launch = manifest["launch"]
    if not isinstance(launch, dict):
        raise ValueError("Invalid Engine launch description")
    names = _jar_names(launch.get("module_path"), "lib/")
    if names != hashes.keys():
        raise ValueError("Engine candidate hashes do not cover its module path")
    return names


def _installed(manifest):
    if manifest.get("revision") != REVISION:
        raise ValueError("Installed Engine revision does not match the pinned revision")
    names = _jar_names(manifest.get("jars"))
    # Older Studio installations recorded the inventory without hashes.
    if "runtime_sha256" in manifest:
        hashes = manifest["runtime_sha256"]
        if not isinstance(hashes, dict) or names != hashes.keys():
            raise ValueError("Installed Engine hashes do not cover its jar inventory")
    return names


def validate_runtime(runtime):
    """Check a complete runtime before creating a site or invoking the launcher."""
    candidate = runtime / "candidate.json"
    is_candidate = candidate.exists()
    metadata = candidate if is_candidate else runtime / ".installed"
    manifest = json.loads(metadata.read_text())
    if not isinstance(manifest, dict):
        raise ValueError("Invalid Engine runtime record")
    names = _candidate(runtime, manifest) if is_candidate else _installed(manifest)
    hashes = manifest.get("runtime_sha256", {})
    if not names.issuperset(hashes):
        raise ValueError("Engine hashes reference jars outside the module path")
    for name in sorted(names):
        file = runtime / "lib" / name
        if not file.is_file():
            raise ValueError(f"Missing Engine jar: {name}")
        if name in hashes and sha(file.read_bytes()) != hashes[name]:
            raise ValueError(f"Engine hash mismatch: {name}")
    for name in ("ae", "jdk/bin/java", "jdk/bin/javac"):
        path = runtime / name
        if not path.is_file() or not os.access(path, os.X_OK):
            raise ValueError(f"Missing Engine executable: {name}")
    if "launcher_sha256" in manifest:
        if sha((runtime / "ae").read_bytes()) != manifest["launcher_sha256"]:
            raise ValueError("Engine launcher hash mismatch")
    if "vanilla_sha256" in manifest:
        if manifest["vanilla_sha256"] != PACK_DIGEST or not (runtime / PACK).is_file():
            raise ValueError("Missing or mismatched Engine physics pack")
        _checked_pack(runtime / PACK)
    return REVISION


def _checked_pack(path):
    if sha(path.read_bytes()) != PACK_DIGEST:
        raise ValueError(f"Vanilla 1.20.1 physics pack hash mismatch: {path}")
    return path


def physics_pack(runtime=None):
    """Prefer an explicit jar, then the runtime's pack, then a verified local copy."""
    override = os.environ.get("AE_VANILLA_PACK")
    if override:
        return _checked_pack(Path(override))
    if runtime is None:
        runtime = Path(os.environ.get("AE_RUNTIME", DEFAULT_RUNTIME))
    bundled = runtime / PACK
    if bundled.is_file():
        return _checked_pack(bundled)

    cache = ROOT / "build/packs" / f"vanilla-1.20.1-{REVISION[:9]}.jar"
    if cache.is_file() and sha(cache.read_bytes()) == PACK_DIGEST:
        return cache

    # Older installations lack the pack. Read the pinned commit even when the local
    # Engine working tree contains unpublished changes.
    engine = os.environ.get("AE_ENGINE_CLONE", ROOT.parent / "assembly-engine")
    try:
        data = subprocess.check_output(
            ["git", "-C", engine, "show", f"{REVISION}:engine/{PACK.as_posix()}"]
        )
    except (subprocess.CalledProcessError, OSError) as error:
        raise ValueError(
            f"Cannot read the physics pack for Engine {REVISION[:9]}. "
            "Set AE_VANILLA_PACK to the matching jar or AE_ENGINE_CLONE to its checkout."
        ) from error

    cache.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache.parent) as scratch:
        pending = Path(scratch) / cache.name
        pending.write_bytes(data)
        _checked_pack(pending).replace(cache)
    return cache
