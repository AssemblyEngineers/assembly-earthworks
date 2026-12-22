"""Check the offline consumer's guards and the failure boundary between the two replacements."""

import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from fixture_acceptance import accept_fixture, digest, store_fingerprint
from fixture_runtime import sha


class FixtureAcceptanceTest(unittest.TestCase):
    def setUp(self):
        workspace = TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.site = Path(workspace.name).resolve()
        self.solution = self.site / "data/solved/grade.solved"
        self.store = self.site / "data/stores/earthworks"
        self.ground = self.store / "grade/ground.aeground"
        job = "a" * 64
        self.stage = self.site / ".ae/jobs" / job
        (self.stage / "store/grade").mkdir(parents=True)
        (self.stage / "solution").write_bytes(b"solution")
        (self.stage / "store/grade/ground.aeground").write_bytes(b"ground")
        self.design = self.site / "grade.ae"
        self.design.write_bytes(b"design")
        fingerprints = {
            "designFingerprint": digest(b"design"),
            "solutionFingerprint": digest(b"solution"),
        }
        self.solved = {
            **fingerprints,
            "kind": "solvedFile",
            "version": None,
            "designUri": self.design.as_uri(),
            "oldUri": (self.stage / "solution").as_uri(),
            "newUri": self.solution.as_uri(),
            "previousFingerprint": None,
        }
        self.offer = {
            **fingerprints,
            "kind": "solverStore",
            "directory": "data/stores/earthworks",
            "fingerprint": digest(b"[]"),
            "files": [
                {
                    "path": "grade/ground.aeground",
                    "oldUri": (self.stage / "store/grade/ground.aeground").as_uri(),
                    "newUri": self.ground.as_uri(),
                    "fingerprint": digest(b"ground"),
                }
            ],
        }
        self.result = {
            "outcome": "done",
            "refused": None,
            "job": job,
            "edit": {"documentChanges": [self.solved, self.offer]},
        }

    def accept(self):
        return accept_fixture(self.site, self.result, "grade", "solved", "earthworks")

    def accept_formation(self, **offer):
        """Accept a formation whose solver read its component's store and wrote nothing there."""
        formation = self.site / "data/solved/grade.formation"
        self.solved["newUri"] = formation.as_uri()
        empty = {**self.offer, "directory": "data/stores/roadfixture", "files": [], **offer}
        self.result["edit"]["documentChanges"] = [self.solved, empty]
        return accept_fixture(self.site, self.result, "grade", "formation", "roadfixture")

    def test_formation_leaves_the_store_that_its_solver_read(self):
        self.assertEqual(sha(b"solution"), self.accept_formation())
        self.assertEqual(b"solution", (self.site / "data/solved/grade.formation").read_bytes())
        self.assertFalse((self.site / "data/stores").exists())

    def test_formation_offer_is_guarded_like_a_store_offer(self):
        for field, value in (
            ("kind", "solvedFile"),
            ("directory", "data/stores/earthworks"),
            ("fingerprint", digest(b"changed store")),
            ("solutionFingerprint", digest(b"another solve")),
            ("designFingerprint", digest(b"older design")),
            ("files", self.offer["files"]),
        ):
            with self.subTest(field=field):
                with self.assertRaises(ValueError):
                    self.accept_formation(**{field: value})
                self.assertFalse((self.site / "data").exists())

    def seed_previous(self):
        self.solution.parent.mkdir(parents=True)
        self.solution.write_bytes(b"old solution")
        self.ground.parent.mkdir(parents=True)
        self.ground.write_bytes(b"old ground")
        self.solved["previousFingerprint"] = digest(b"old solution")
        self.offer["fingerprint"] = store_fingerprint(self.store)

    def test_directory_markers_include_empty_owners_and_sort_by_complete_name(self):
        self.seed_previous()
        (self.store / "grade2").mkdir()
        (self.store / "grade.txt").write_bytes(b"root file")
        expected = (
            f'[["grade.txt","{digest(b"root file")}"],["grade/",null],'
            f'["grade/ground.aeground","{digest(b"old ground")}"],["grade2/",null]]'
        )
        self.assertEqual(digest(expected.encode()), store_fingerprint(self.store))

    def test_replaces_a_matching_pair(self):
        self.seed_previous()
        self.assertEqual(sha(b"solution"), self.accept())
        self.assertEqual(b"solution", self.solution.read_bytes())
        self.assertEqual(b"ground", self.ground.read_bytes())

    def test_changed_store_keeps_both_files(self):
        self.seed_previous()
        (self.store / "empty").mkdir()
        with self.assertRaisesRegex(ValueError, "store changed"):
            self.accept()
        self.assertEqual(b"old solution", self.solution.read_bytes())
        self.assertEqual(b"old ground", self.ground.read_bytes())

    def test_changed_solution_keeps_both_files(self):
        self.seed_previous()
        self.solution.write_bytes(b"newer solution")
        with self.assertRaisesRegex(ValueError, "solution changed"):
            self.accept()
        self.assertEqual(b"newer solution", self.solution.read_bytes())
        self.assertEqual(b"old ground", self.ground.read_bytes())

    def test_guards_both_offers_before_creating_any_output(self):
        for offer, field, value in (
            (self.solved, "designFingerprint", digest(b"older design")),
            (self.solved, "version", 1),
            (self.solved, "newUri", self.design.as_uri()),
            (self.solved, "oldUri", "file://other/solution"),
            (self.offer, "solutionFingerprint", digest(b"another solve")),
            (self.offer["files"][0], "fingerprint", digest(b"another ground")),
            (self.offer["files"][0], "path", "../ground.aeground"),
        ):
            with self.subTest(field=field), patch.dict(offer, {field: value}):
                with self.assertRaises(ValueError):
                    self.accept()
                self.assertFalse((self.site / "data").exists())
                self.assertEqual(b"design", self.design.read_bytes())

    def test_refuses_a_redirected_destination(self):
        (self.site / "data").symlink_to(self.stage, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "direct path"):
            self.accept()
        self.assertFalse((self.stage / "solved").exists())

    def test_pending_recovery_keeps_the_pair_untouched(self):
        (self.site / ".ae/solver-store-accept.pending").touch()
        with self.assertRaisesRegex(ValueError, "recovery"):
            self.accept()
        self.assertFalse((self.site / "data").exists())

    def fail_second_move(self):
        replace = os.replace

        def fail_ground(source, target):
            if target == self.ground:
                self.assertEqual(b"solution", self.solution.read_bytes())
                raise OSError("Cannot install ground")
            replace(source, target)

        with (
            patch("fixture_acceptance.os.replace", side_effect=fail_ground),
            self.assertRaisesRegex(OSError, "install ground"),
        ):
            self.accept()

    def test_failed_second_move_removes_files_and_directories_created_by_first_offer(self):
        self.fail_second_move()
        self.assertFalse((self.site / "data").exists())

    def test_failed_second_move_restores_previous_solution(self):
        self.seed_previous()
        self.fail_second_move()
        self.assertEqual(b"old solution", self.solution.read_bytes())
        self.assertEqual(b"old ground", self.ground.read_bytes())
