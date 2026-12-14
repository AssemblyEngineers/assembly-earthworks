"""Exercise interrupted fixture installs with disposable sites and a controlled loader."""

from contextlib import ExitStack
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import fixture


class FixturePublicationTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory())).resolve()
        self.jar = self.root / "earthworks.jar"
        self.jar.write_bytes(b"component")
        self.target = self.root / "build/fixture"
        self.target.parent.mkdir()
        self.backup = self.target.with_name(".fixture.previous")
        self.pack = b"pinned test pack"
        stack.enter_context(patch.object(fixture, "PACK_DIGEST", fixture.sha(self.pack)))
        self.components = {
            "earthworks": "sha256:" + fixture.sha(self.jar.read_bytes()),
            "vanilla_1_20_1": "sha256:" + fixture.PACK_DIGEST,
        }
        stack.enter_context(patch.object(fixture, "ROOT", self.root))
        stack.enter_context(patch.object(fixture, "validate_runtime"))
        stack.enter_context(patch.object(fixture, "physics_pack", return_value=self.root / "pack.jar"))
        stack.enter_context(patch.object(fixture, "run", self.load))
        self.seed = stack.enter_context(patch.object(fixture, "seed_example", side_effect=self.solve))

    def load(self, ae, site, *args):
        (site / "ae.lock").write_text(json.dumps({"components": self.components}))
        jars = site / ".ae/components"
        jars.mkdir(parents=True)
        (jars / (fixture.PACK_DIGEST + ".jar")).write_bytes(self.pack)
        (jars / (fixture.sha(self.jar.read_bytes()) + ".jar")).write_bytes(self.jar.read_bytes())

    def solve(self, ae, site):
        (site / "solution").write_text("verified")

    def install(self, target=None):
        with patch.object(fixture, "print", create=True):
            fixture.install(self.root / "runtime", self.jar, target or self.target)

    def previous(self):
        self.install()
        (self.target / "solution").write_text("previous")

    def test_replaces_only_after_verification_and_on_the_same_filesystem(self):
        self.previous()

        def inspect(ae, site):
            self.assertEqual((self.target / "solution").read_text(), "previous")
            self.assertEqual(site.stat().st_dev, self.target.parent.stat().st_dev)
            self.solve(ae, site)

        self.seed.side_effect = inspect
        self.install()
        self.assertEqual((self.target / "solution").read_text(), "verified")
        self.assertFalse(self.backup.exists())

    def test_a_refused_publication_restores_the_previous_directory(self):
        self.previous()
        previous_inode = self.target.stat().st_ino
        rename = Path.rename

        def refuse_staged_site(source, target):
            if target == self.target and source != self.backup:
                raise OSError("refused publication")
            return rename(source, target)

        with patch.object(Path, "rename", refuse_staged_site), \
                patch.object(shutil, "copytree", side_effect=OSError("refused publication")):
            with self.assertRaisesRegex(OSError, "refused publication"):
                self.install()
        self.assertEqual(self.target.stat().st_ino, previous_inode)
        self.assertEqual((self.target / "solution").read_text(), "previous")
        self.assertFalse(self.backup.exists())

    def test_next_install_restores_a_missing_target_before_running_the_solver(self):
        self.previous()
        self.target.rename(self.backup)
        self.seed.side_effect = RuntimeError("solver stopped")
        with self.assertRaisesRegex(RuntimeError, "solver stopped"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_unrelated_directories_and_links_are_not_replaced(self):
        outside = self.root / "outside"
        outside.mkdir()
        (outside / "important").write_text("keep")
        self.target.symlink_to(outside, target_is_directory=True)
        with self.assertRaises(ValueError):
            self.install()
        self.target.unlink()
        with self.assertRaises(ValueError):
            self.install(outside)
        self.target.mkdir()
        (self.target / "unrelated").write_text("keep")
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual((self.target / "unrelated").read_text(), "keep")
        self.assertEqual((outside / "important").read_text(), "keep")

    def test_refuses_an_unrecognized_backup_even_with_a_valid_current_site(self):
        self.previous()
        self.backup.mkdir()
        (self.backup / "other").write_text("keep")
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual((self.backup / "other").read_text(), "keep")
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_bad_component_lock_keeps_the_previous_site(self):
        self.previous()
        self.components.pop("earthworks")
        with self.assertRaisesRegex(ValueError, "lock"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_both_installed_jars_must_match_before_running_the_solver(self):
        self.previous()
        self.seed.reset_mock()
        load = self.load

        def corrupt_pack(ae, site, *args):
            load(ae, site, *args)
            (site / ".ae/components" / (fixture.PACK_DIGEST + ".jar")).write_bytes(b"wrong pack")

        with patch.object(fixture, "run", corrupt_pack):
            with self.assertRaisesRegex(ValueError, "vanilla_1_20_1"):
                self.install()
        self.seed.assert_not_called()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_a_new_named_target_is_allowed_but_never_replaced(self):
        named = self.root / "separate/site"
        self.install(named)
        self.assertEqual((named / "solution").read_text(), "verified")
        with self.assertRaises(ValueError):
            self.install(named)
