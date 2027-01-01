"""Publish a verified fixture while retaining a usable fixture if replacement fails."""

from contextlib import contextmanager
import fcntl
import json
import os
from pathlib import Path
import shutil
import tempfile

from fixture_runtime import sha
from fixture_world import ASSEMBLY, LOCK, declaration_files


OWNERSHIP_MARKER = ".earthworks-fixture"
# Exact site.ae fingerprints from releases that published without an ownership marker.
LEGACY_SITE_DIGESTS = frozenset({
    "f3bcbac4a3a945400b49c212688a8422ef80f862acbbc9f2a92c6499ad564ee8",
})


def _layout(directory):
    """A fixture is a world. One published before worlds is a site and may still be replaced."""
    world = declaration_files(directory)
    if os.path.lexists(world[0]):
        return world, directory / LOCK
    return (directory / "site.ae",), directory / "ae.lock"


def _header(directory):
    """Recognize the fixture layout without requiring the previous component versions."""
    if directory.is_symlink():
        raise ValueError(f"Refusing to replace a symbolic link: {directory}")
    declared, lock = _layout(directory)
    try:
        if (
            directory.is_dir()
            and not (directory / ASSEMBLY).is_symlink()
            and all(path.is_file() and not path.is_symlink() for path in (*declared, lock))
        ):
            components = json.loads(lock.read_text())["components"]
            if (
                isinstance(components, dict)
                and set(components) == {"earthworks", "vanilla_1_20_1"}
            ):
                return b"".join(path.read_bytes() for path in declared)
    except (OSError, ValueError, TypeError, KeyError) as error:
        raise ValueError(f"Cannot identify the fixture at {directory}") from error
    raise ValueError(f"Refusing to replace an unrelated directory: {directory}")


def _ownership_record(header_digest):
    return f"earthworks-fixture-v1 {header_digest}\n".encode("ascii")


def _fixture_identity(directory):
    """Only a recognized generation may be retired or recovered, regardless of the next template."""
    if not directory.exists() and not directory.is_symlink():
        return None
    digest = sha(_header(directory))
    marker = directory / OWNERSHIP_MARKER
    if marker.is_symlink():
        raise ValueError(f"Refusing a symbolic link for fixture ownership: {marker}")
    if marker.exists():
        owned = marker.is_file() and marker.read_bytes() == _ownership_record(digest)
    else:
        owned = digest in LEGACY_SITE_DIGESTS
    if not owned:
        raise ValueError(f"Refusing to replace an unrelated directory: {directory}")
    stat = directory.stat()
    return stat.st_dev, stat.st_ino


def _recover(target, previous):
    """After a stopped process either rename may have been the last completed operation."""
    current = _fixture_identity(target)
    backup = _fixture_identity(previous)
    if backup is None:
        return current
    if current is None:
        previous.rename(target)
        return backup
    shutil.rmtree(previous)
    return current


@contextmanager
def _publication_lock(target, mode):
    lock = target.with_name(f".{target.name}.lock")
    flags = os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW
    with os.fdopen(os.open(lock, flags, 0o600), "r+b") as held:
        fcntl.flock(held, mode)
        yield


@contextmanager
def private_site(target):
    """Pin one published generation while copying. Probes can then run concurrently."""
    with tempfile.TemporaryDirectory() as folder:
        site = Path(folder) / "site"
        with _publication_lock(target, fcntl.LOCK_SH):
            if target.is_symlink() or not target.is_dir():
                raise ValueError(f"Expected a fixture directory at {target}")
            shutil.copytree(target, site)
        yield site


@contextmanager
def staging_site(target, generated, header):
    """Build on the target filesystem and hold a per-site lock through both renames.

    Callers may name a new output directory. Only the build's own fixture supports
    replacement. The previous directory stays intact until the new one is visible.
    """
    target = Path(os.path.abspath(target))
    replaceable = target == generated
    if target.is_symlink() or (replaceable and target.resolve() != generated):
        raise ValueError(f"Refusing redirected fixture output: {target}")
    target.parent.mkdir(parents=True, exist_ok=True)
    previous = target.with_name(f".{target.name}.previous")
    with _publication_lock(target, fcntl.LOCK_EX):
        if not replaceable and target.exists():
            raise ValueError("Only build/fixture can be replaced")
        current = _recover(target, previous) if replaceable else None
        with tempfile.TemporaryDirectory(prefix=f".{target.name}.", dir=target.parent) as folder:
            site = Path(folder) / "site"
            site.mkdir()
            yield site
            if _header(site) != header:
                raise ValueError("The prepared fixture does not match the requested template")
            # The record travels with the verified directory through either publication rename.
            with (site / OWNERSHIP_MARKER).open("xb") as marker:
                marker.write(_ownership_record(sha(header)))
            if _fixture_identity(target) != current:
                raise ValueError("The fixture directory changed during installation")
            if current is None:
                site.rename(target)
                return
            if previous.exists() or previous.is_symlink():
                raise ValueError("The previous fixture directory is in use")
            target.rename(previous)
            try:
                site.rename(target)
            except BaseException:
                if not target.exists() and not target.is_symlink():
                    previous.rename(target)
                raise
            if _fixture_identity(previous) == current:
                shutil.rmtree(previous)
