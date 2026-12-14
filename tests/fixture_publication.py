"""Publish a verified site while retaining a usable fixture if replacement fails."""

from contextlib import contextmanager
import fcntl
import json
import os
from pathlib import Path
import shutil
import tempfile


def _fixture_identity(directory, site_text):
    """Only the generated Earthworks fixture may be retired or recovered."""
    if directory.is_symlink():
        raise ValueError(f"Refusing to replace a symbolic link: {directory}")
    if not directory.exists():
        return None
    site = directory / "site.ae"
    lock = directory / "ae.lock"
    try:
        if directory.is_dir() and all(
            path.is_file() and not path.is_symlink() for path in (site, lock)
        ):
            components = json.loads(lock.read_text())["components"]
            if (
                isinstance(components, dict)
                and set(components) == {"earthworks", "vanilla_1_20_1"}
                and site.read_bytes() == site_text
            ):
                stat = directory.stat()
                return stat.st_dev, stat.st_ino
    except (OSError, ValueError, TypeError, KeyError) as error:
        raise ValueError(f"Cannot identify the fixture at {directory}") from error
    raise ValueError(f"Refusing to replace an unrelated directory: {directory}")


def _recover(target, previous, site_text):
    """After a stopped process either rename may have been the last completed operation."""
    current = _fixture_identity(target, site_text)
    backup = _fixture_identity(previous, site_text)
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
def staging_site(target, generated, site_text):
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
        current = _recover(target, previous, site_text) if replaceable else None
        with tempfile.TemporaryDirectory(prefix=f".{target.name}.", dir=target.parent) as folder:
            site = Path(folder) / "site"
            site.mkdir()
            yield site
            if _fixture_identity(site, site_text) is None:
                raise ValueError("The prepared fixture is missing")
            if _fixture_identity(target, site_text) != current:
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
            if _fixture_identity(previous, site_text) == current:
                shutil.rmtree(previous)
