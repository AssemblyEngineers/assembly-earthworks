"""The runner of the plan checks: what it prints, and that no failure is lost."""

import contextlib
import functools
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest

from fixture_parallel import name_of, on_private_site, part_of, run_checks


def says(text):
    print("said", text)


def fails(text):
    raise AssertionError(f"wrong {text}")


def leaves():
    sys.exit(0)


def dies():
    os._exit(0)


def writes(path):
    Path(path).write_text("ran")


def of_a_site(runtime, site):
    raise NotImplementedError


class RunChecksTest(unittest.TestCase):
    def run_all(self, *checks):
        out, err, stopped = io.StringIO(), io.StringIO(), None
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            try:
                run_checks(checks, workers=2)
            except SystemExit as stop:
                stopped = stop.code
        return out.getvalue(), err.getvalue(), stopped

    def test_output_comes_in_the_order_given(self):
        out, _, stopped = self.run_all(*(functools.partial(says, str(n)) for n in range(4)))

        said = [line for line in out.splitlines() if line.startswith("said")]
        self.assertEqual(["said 0", "said 1", "said 2", "said 3"], said)
        self.assertIn("4 checks passed", out)
        self.assertIsNone(stopped)

    def test_a_failure_is_named_and_the_rest_still_runs(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "ran"
            out, err, stopped = self.run_all(
                functools.partial(fails, "first"), functools.partial(writes, str(path))
            )
            self.assertEqual("ran", path.read_text())

        self.assertIn("AssertionError: wrong first", err)
        self.assertEqual("1 of 2 checks failed: fails [first]", stopped)
        self.assertNotIn("checks passed", out)

    def test_a_check_that_exits_cleanly_has_not_passed(self):
        _, _, stopped = self.run_all(leaves)

        self.assertEqual("1 of 1 checks failed: leaves", stopped)

    def test_a_process_that_dies_fails_the_run(self):
        with self.assertRaises(Exception):
            self.run_all(dies)

    def test_a_check_on_a_site_goes_by_its_own_name(self):
        check = functools.partial(on_private_site, of_a_site, "runtime", "target")
        self.assertEqual("of_a_site", name_of(check))


class PartOfTest(unittest.TestCase):
    def test_the_parts_hold_every_check_once(self):
        checks = range(11)
        for count in (1, 2, 3, 12):
            parts = [part_of(checks, f"{number}/{count}") for number in range(1, count + 1)]
            self.assertEqual(sorted(checks), sorted(check for part in parts for check in part))

    def test_without_a_part_every_check_runs(self):
        self.assertEqual([0, 1, 2], part_of(range(3), None))

    def test_a_part_out_of_range_stops(self):
        for part in ("0/2", "3/2"):
            with self.assertRaises(ValueError):
                part_of(range(3), part)


if __name__ == "__main__":
    unittest.main()
