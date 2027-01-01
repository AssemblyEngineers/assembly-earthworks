"""Exercise interrupted fixture installs with disposable worlds and a controlled loader."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import fcntl
from io import BytesIO
import json
from pathlib import Path
import shutil
import tempfile
from threading import Event
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import fixture
import fixture_publication


# The last unmarked public template, a site from before worlds, independent of the fixture source.
LEGACY_TEMPLATE = b'''site earthworks_gate {
  language = 1
  uses = ["earthworks"]
  dimension = "minecraft:overworld"
  bounds = { min = [0, -64, 0] max = [15, 8, 15] }
}
'''
STUDIO_ENTRY = "fixture.StudioModule"


class FixturePublicationTest(unittest.TestCase):
    def setUp(self):
        stack = ExitStack()
        self.addCleanup(stack.close)
        self.root = Path(stack.enter_context(tempfile.TemporaryDirectory())).resolve()
        self.jar = self.root / "earthworks.jar"
        self.write_component(STUDIO_ENTRY)
        self.target = self.root / "build/fixture"
        self.target.parent.mkdir()
        self.backup = self.target.with_name(".fixture.previous")
        self.marker = self.target / fixture_publication.OWNERSHIP_MARKER
        self.templates = self.root / "templates"
        shutil.copytree(fixture.FIXTURE, self.templates)
        self.template = self.templates / "world.ae"
        stack.enter_context(patch.object(fixture, "FIXTURE", self.templates))
        self.pack = b"pinned test pack"
        stack.enter_context(patch.object(fixture, "PACK_DIGEST", fixture.sha(self.pack)))
        self.components = {
            "earthworks": "sha256:" + fixture.sha(self.jar.read_bytes()),
            "vanilla_1_20_1": "sha256:" + fixture.PACK_DIGEST,
        }
        stack.enter_context(patch.object(fixture, "ROOT", self.root))
        stack.enter_context(patch.object(fixture, "validate_runtime"))
        stack.enter_context(
            patch.object(fixture, "physics_pack", return_value=self.root / "pack.jar")
        )
        stack.enter_context(patch.object(fixture, "run", self.load))
        self.seed = stack.enter_context(
            patch.object(fixture, "seed_example", side_effect=self.solve)
        )

    def write_component(self, entry):
        """The controlled loader needs only the archive structure checked during publication."""
        nested = BytesIO()
        with ZipFile(nested, "w") as studio:
            studio.writestr("fixture/StudioModule.class", b"test entry")
        descriptor = {"studio": {} if entry is None else {"entry": entry}}
        with ZipFile(self.jar, "w") as component:
            component.writestr("component.json", json.dumps(descriptor))
            component.writestr("META-INF/assembly/studio.jar", nested.getvalue())

    def load(self, ae, site, *args):
        (site / "world.lock").write_text(json.dumps({"components": self.components}))
        jars = site / ".ae-world/components"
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

    def previous_site(self, header=LEGACY_TEMPLATE, marked=False):
        """A fixture as it was published before worlds."""
        self.target.mkdir()
        (self.target / "site.ae").write_bytes(header)
        (self.target / "ae.lock").write_text(json.dumps({"components": self.components}))
        (self.target / "solution").write_text("previous")
        if marked:
            self.marker.write_text(f"earthworks-fixture-v1 {fixture.sha(header)}\n")

    def assert_replaced_by_a_world(self):
        self.assertEqual((self.target / "world.ae").read_bytes(), self.template.read_bytes())
        self.assertFalse((self.target / "site.ae").exists())
        self.assertTrue(self.marker.is_file())
        self.assertFalse(self.backup.exists())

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

    def test_a_reader_between_renames_verifies_one_complete_generation(self):
        self.previous()
        hidden = Event()
        resume = Event()
        reader_waiting = Event()
        rename = Path.rename
        lock = fcntl.flock

        def pause_writer(source, destination):
            result = rename(source, destination)
            if destination == self.backup:
                hidden.set()
                if not resume.wait(10):
                    raise RuntimeError("Reader did not reach the publication lock")
            return result

        def observe_lock(handle, operation):
            if operation == fcntl.LOCK_SH:
                reader_waiting.set()
            return lock(handle, operation)

        def read_site():
            with fixture_publication.private_site(self.target) as site:
                self.assertNotEqual(site, self.target)
                self.assertTrue((site / "world.lock").is_file())
                return (site / "solution").read_text()

        with patch.object(Path, "rename", pause_writer), patch.object(fcntl, "flock", observe_lock):
            with ThreadPoolExecutor(max_workers=2) as pool:
                publisher = pool.submit(self.install)
                try:
                    self.assertTrue(hidden.wait(5))
                    self.assertFalse(self.target.exists())
                    reader = pool.submit(read_site)
                    self.assertTrue(reader_waiting.wait(5))
                    self.assertFalse(reader.done())
                finally:
                    resume.set()
                publisher.result()
                self.assertEqual(reader.result(), "verified")

    def test_a_verification_copy_can_be_changed_while_another_generation_installs(self):
        self.previous()
        with fixture_publication.private_site(self.target) as site:
            (site / "solution").write_text("test edit")
            self.assertEqual((self.target / "solution").read_text(), "previous")
            with self.target.with_name(".fixture.lock").open("r+b") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.install()
            self.assertEqual((site / "solution").read_text(), "test edit")
            self.assertEqual((self.target / "solution").read_text(), "verified")
        self.assertFalse(site.exists())

    def test_a_refused_publication_restores_the_previous_directory(self):
        self.previous()
        previous_inode = self.target.stat().st_ino
        rename = Path.rename

        def refuse_staged_site(source, target):
            if target == self.target and source != self.backup:
                raise OSError("refused publication")
            return rename(source, target)

        with (
            patch.object(Path, "rename", refuse_staged_site),
            patch.object(shutil, "copytree", side_effect=OSError("refused publication")),
        ):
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

    def test_replaces_a_marked_fixture_after_the_template_changes(self):
        self.previous()
        updated = self.template.read_bytes() + b"\n"
        self.template.write_bytes(updated)

        self.install()

        self.assertEqual((self.target / "world.ae").read_bytes(), updated)
        self.assertEqual((self.target / "solution").read_text(), "verified")
        self.assertFalse(self.backup.exists())

    def test_replaces_a_marked_site_with_a_world(self):
        self.previous_site(LEGACY_TEMPLATE + b"\n", marked=True)
        self.install()
        self.assert_replaced_by_a_world()

    def test_replaces_an_unmarked_fixture_from_the_public_template(self):
        self.previous_site()
        self.install()
        self.assert_replaced_by_a_world()

    def test_recovers_an_unmarked_backup_before_installing_a_new_template(self):
        self.previous_site()
        self.target.rename(self.backup)
        self.seed.side_effect = RuntimeError("solver stopped")

        with self.assertRaisesRegex(RuntimeError, "solver stopped"):
            self.install()

        self.assertEqual((self.target / "site.ae").read_bytes(), LEGACY_TEMPLATE)
        self.assertEqual((self.target / "solution").read_text(), "previous")
        self.assertFalse(self.backup.exists())

        self.seed.side_effect = self.solve
        self.install()
        self.assert_replaced_by_a_world()

    def test_refuses_a_staged_world_that_differs_from_the_requested_template(self):
        self.previous()

        for name in ("world.ae", "bay/assembly.ae"):
            with self.subTest(name=name):
                previous = (self.target / name).read_bytes()

                def change_world(ae, site, name=name):
                    (site / name).write_bytes((self.templates / name).read_bytes() + b"\n")

                self.seed.side_effect = change_world
                with self.assertRaisesRegex(ValueError, "requested template"):
                    self.install()
                self.assertEqual((self.target / name).read_bytes(), previous)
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

    def test_an_unmarked_site_with_a_different_header_does_not_prove_ownership(self):
        self.previous_site(LEGACY_TEMPLATE + b"\n")

        with self.assertRaisesRegex(ValueError, "unrelated directory"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_an_unmarked_world_does_not_prove_ownership(self):
        self.previous()
        self.marker.unlink()

        with self.assertRaisesRegex(ValueError, "unrelated directory"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_a_marker_cannot_authorize_a_modified_world_header(self):
        self.previous()

        for name in ("world.ae", "bay/assembly.ae"):
            with self.subTest(name=name):
                original = (self.target / name).read_bytes()
                (self.target / name).write_bytes(original + b"\n")
                with self.assertRaisesRegex(ValueError, "unrelated directory"):
                    self.install()
                self.assertEqual((self.target / name).read_bytes(), original + b"\n")
                (self.target / name).write_bytes(original)

    def test_a_linked_assembly_folder_is_not_part_of_the_fixture(self):
        self.previous()
        outside = (self.target / "bay").rename(self.root / "outside")
        (self.target / "bay").symlink_to(outside, target_is_directory=True)

        with self.assertRaisesRegex(ValueError, "unrelated directory"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_a_symbolic_link_cannot_supply_the_ownership_record(self):
        self.previous_site(marked=True)
        outside = self.marker.rename(self.root / "publication-record")
        self.marker.symlink_to(outside)

        with self.assertRaisesRegex(ValueError, "symbolic link"):
            self.install()
        self.assertEqual(self.marker.resolve(), outside)

    def test_an_unsupported_marker_cannot_fall_back_to_the_public_template(self):
        self.previous_site()
        self.marker.write_text(f"earthworks-fixture-v2 {fixture.sha(LEGACY_TEMPLATE)}\n")

        with self.assertRaisesRegex(ValueError, "unrelated directory"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_refuses_an_unrecognized_backup_even_with_a_valid_current_site(self):
        self.previous()
        self.backup.mkdir()
        (self.backup / "other").write_text("keep")
        with self.assertRaises(ValueError):
            self.install()
        self.assertEqual((self.backup / "other").read_text(), "keep")
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_refuses_a_symbolic_link_in_the_recovery_slot(self):
        self.previous()
        displaced = self.target.rename(self.root / "displaced")
        self.backup.symlink_to(displaced, target_is_directory=True)

        with self.assertRaisesRegex(ValueError, "symbolic link"):
            self.install()
        self.assertFalse(self.target.exists())
        self.assertEqual((displaced / "solution").read_text(), "previous")

    def test_bad_component_lock_keeps_the_previous_site(self):
        self.previous()
        self.components.pop("earthworks")
        with self.assertRaisesRegex(ValueError, "lock"):
            self.install()
        self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_bad_studio_entry_keeps_the_previous_site(self):
        self.previous()
        self.seed.reset_mock()

        for entry, reason in (
            (None, "missing studio.entry"),
            ("fixture.MisspelledEntry", "absent from the nested Studio jar"),
        ):
            with self.subTest(entry=entry):
                self.write_component(entry)
                self.components["earthworks"] = "sha256:" + fixture.sha(self.jar.read_bytes())
                with self.assertRaisesRegex(ValueError, reason):
                    self.install()
                self.seed.assert_not_called()
                self.assertEqual((self.target / "solution").read_text(), "previous")

    def test_both_installed_jars_must_match_before_running_the_solver(self):
        self.previous()
        self.seed.reset_mock()
        load = self.load

        def corrupt_pack(ae, site, *args):
            load(ae, site, *args)
            (site / ".ae-world/components" / (fixture.PACK_DIGEST + ".jar")).write_bytes(b"wrong pack")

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
