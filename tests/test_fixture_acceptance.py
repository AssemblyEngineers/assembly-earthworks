"""Check the offline consumer's guards and the failure boundary between the two replacements."""

import os
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

from fixture_acceptance import accept_fixture, accept_review, digest, store_fingerprint
from fixture_runtime import sha
from fixture_world import assembly, state, within


class FixtureAcceptanceTest(unittest.TestCase):
    def setUp(self):
        workspace = TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.site = Path(workspace.name).resolve()
        self.solution = assembly(self.site) / "data/solved/grade.solved"
        self.store = assembly(self.site) / "data/stores/earthworks"
        self.ground = self.store / "grade/ground.aeground"
        job = "a" * 64
        self.stage = state(self.site) / "jobs" / job
        (self.stage / "store/grade").mkdir(parents=True)
        (self.stage / "solution").write_bytes(b"solution")
        (self.stage / "store/grade/ground.aeground").write_bytes(b"ground")
        (self.stage / "bindings.json").write_bytes(b"table")
        self.table = state(self.site) / "bindings/bay.json"
        assembly(self.site).mkdir()
        self.design = assembly(self.site) / "grade.ae"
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
            "directory": within("data/stores/earthworks"),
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
        self.bindings = {
            "kind": "solutionBindings",
            "oldUri": (self.stage / "bindings.json").as_uri(),
            "newUri": self.table.as_uri(),
            "previousFingerprint": None,
            "fingerprint": digest(b"table"),
        }
        self.guard = {"kind": "solveGuard", "version": 1, "job": job, "fingerprint": digest(b"guard")}
        self.result = {
            "outcome": "done",
            "refused": None,
            "job": job,
            "edit": {"documentChanges": [self.solved, self.offer, self.bindings, self.guard]},
        }

    def accept(self):
        return accept_fixture(self.site, self.result, "grade", "solved", "earthworks")

    def accept_formation(self, **offer):
        """Accept a formation whose solver read its component's store and wrote nothing there."""
        formation = assembly(self.site) / "data/solved/grade.formation"
        self.solved["newUri"] = formation.as_uri()
        empty = {**self.offer, "directory": within("data/stores/roadfixture"), "files": [], **offer}
        self.result["edit"]["documentChanges"] = [self.solved, empty, self.bindings, self.guard]
        return accept_fixture(self.site, self.result, "grade", "formation", "roadfixture")

    def test_formation_leaves_the_store_that_its_solver_read(self):
        self.assertEqual(sha(b"solution"), self.accept_formation())
        self.assertEqual(b"solution", (assembly(self.site) / "data/solved/grade.formation").read_bytes())
        self.assertFalse((assembly(self.site) / "data/stores").exists())

    def test_formation_offer_is_guarded_like_a_store_offer(self):
        for field, value in (
            ("kind", "solvedFile"),
            ("directory", within("data/stores/earthworks")),
            ("fingerprint", digest(b"changed store")),
            ("solutionFingerprint", digest(b"another solve")),
            ("designFingerprint", digest(b"older design")),
            ("files", self.offer["files"]),
        ):
            with self.subTest(field=field):
                with self.assertRaises(ValueError):
                    self.accept_formation(**{field: value})
                self.assertFalse((assembly(self.site) / "data").exists())

    def seed_previous(self):
        self.solution.parent.mkdir(parents=True)
        self.solution.write_bytes(b"old solution")
        self.ground.parent.mkdir(parents=True)
        self.ground.write_bytes(b"old ground")
        self.table.parent.mkdir(parents=True)
        self.table.write_bytes(b"old table")
        self.solved["previousFingerprint"] = digest(b"old solution")
        self.bindings["previousFingerprint"] = digest(b"old table")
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
        self.assertEqual(b"table", self.table.read_bytes())

    def second_job(self, table):
        """The other result of a review set, for an earthwork beside the first."""
        job = "b" * 64
        stage = state(self.site) / "jobs" / job
        stage.mkdir(parents=True)
        (stage / "solution").write_bytes(b"yard solution")
        (stage / "bindings.json").write_bytes(table)
        design = assembly(self.site) / "yard.ae"
        design.write_bytes(b"yard design")
        solved = {
            **self.solved,
            "designUri": design.as_uri(),
            "designFingerprint": digest(b"yard design"),
            "oldUri": (stage / "solution").as_uri(),
            "newUri": (assembly(self.site) / "data/solved/yard.formation").as_uri(),
            "solutionFingerprint": digest(b"yard solution"),
        }
        bindings = {
            **self.bindings,
            "oldUri": (stage / "bindings.json").as_uri(),
            "fingerprint": digest(table),
        }
        changes = [solved, bindings, {**self.guard, "job": job}]
        return {**self.result, "job": job, "edit": {"documentChanges": changes}}

    def accept_both(self, second):
        first = (self.result, "grade", "solved", "earthworks")
        return accept_review(self.site, [first, (second, "yard", "formation", "roadfixture")])

    def test_accepts_a_review_set_against_one_earlier_table(self):
        accepted = self.accept_both(self.second_job(b"table"))
        self.assertEqual([sha(b"solution"), sha(b"yard solution")], accepted)
        self.assertEqual(b"solution", self.solution.read_bytes())
        self.assertEqual(b"table", self.table.read_bytes())

    def test_accepts_a_store_that_the_earlier_offer_of_the_set_leaves(self):
        second = self.second_job(b"table")
        yard = self.store / "yard/ground.aeground"
        stage = state(self.site) / "jobs" / second["job"]
        (stage / "store/yard").mkdir(parents=True)
        (stage / "store/yard/ground.aeground").write_bytes(b"yard ground")
        entries = (
            f'[["grade/",null],["grade/ground.aeground","{digest(b"ground")}"]]'
        )
        store = {
            **self.offer,
            "solutionFingerprint": digest(b"yard solution"),
            "designFingerprint": digest(b"yard design"),
            "fingerprint": digest(entries.encode()),
            "files": [
                {
                    "path": "yard/ground.aeground",
                    "oldUri": (stage / "store/yard/ground.aeground").as_uri(),
                    "newUri": yard.as_uri(),
                    "fingerprint": digest(b"yard ground"),
                }
            ],
        }
        changes = second["edit"]["documentChanges"]
        changes[0]["newUri"] = (assembly(self.site) / "data/solved/yard.solved").as_uri()
        changes.insert(1, store)
        accept_review(
            self.site,
            [(self.result, "grade", "solved", "earthworks"), (second, "yard", "solved", "earthworks")],
        )
        self.assertEqual(b"ground", self.ground.read_bytes())
        self.assertEqual(b"yard ground", yard.read_bytes())

    def test_refuses_a_review_set_that_disagrees_on_the_table(self):
        with self.assertRaisesRegex(ValueError, "disagree on the solution bindings"):
            self.accept_both(self.second_job(b"other table"))
        self.assertFalse(self.solution.exists())
        self.assertFalse(self.table.exists())

    def test_changed_bindings_keep_every_file(self):
        self.seed_previous()
        self.table.write_bytes(b"newer table")
        with self.assertRaisesRegex(ValueError, "bindings changed"):
            self.accept()
        self.assertEqual(b"old solution", self.solution.read_bytes())
        self.assertEqual(b"old ground", self.ground.read_bytes())
        self.assertEqual(b"newer table", self.table.read_bytes())

    def test_refuses_an_offer_without_one_binding_table_and_then_one_guard(self):
        solved, store, table, guard = self.solved, self.offer, self.bindings, self.guard
        for name, changes in (
            ("no table", [solved, store, guard]),
            ("no guard", [solved, store, table]),
            ("two tables", [solved, store, table, table, guard]),
            ("two guards", [solved, store, table, guard, guard]),
            ("misplaced table", [solved, table, store, guard]),
        ):
            with self.subTest(name):
                self.result["edit"]["documentChanges"] = changes
                with self.assertRaises(ValueError):
                    self.accept()
                self.assertFalse((assembly(self.site) / "data").exists())
                self.assertFalse(self.table.exists())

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
            (self.bindings, "newUri", self.design.as_uri()),
            (self.bindings, "oldUri", (self.stage / "solution").as_uri()),
            (self.bindings, "fingerprint", digest(b"another table")),
            (self.bindings, "previousFingerprint", digest(b"older table")),
            (self.guard, "job", "b" * 64),
            (self.guard, "version", 2),
        ):
            with self.subTest(field=field), patch.dict(offer, {field: value}):
                with self.assertRaises(ValueError):
                    self.accept()
                self.assertFalse((assembly(self.site) / "data").exists())
                self.assertEqual(b"design", self.design.read_bytes())

    def test_refuses_a_redirected_destination(self):
        (assembly(self.site) / "data").symlink_to(self.stage, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "direct path"):
            self.accept()
        self.assertFalse((self.stage / "solved").exists())

    def test_pending_recovery_keeps_the_pair_untouched(self):
        (self.site / ".ae").mkdir()
        (self.site / ".ae/solver-store-accept.pending").touch()
        with self.assertRaisesRegex(ValueError, "recovery"):
            self.accept()
        self.assertFalse((assembly(self.site) / "data").exists())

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
        self.assertFalse((assembly(self.site) / "data").exists())
        self.assertFalse(self.table.exists())

    def test_failed_second_move_restores_previous_solution(self):
        self.seed_previous()
        self.fail_second_move()
        self.assertEqual(b"old solution", self.solution.read_bytes())
        self.assertEqual(b"old ground", self.ground.read_bytes())
        self.assertEqual(b"old table", self.table.read_bytes())
