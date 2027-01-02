"""Tests for the runtime that the plan checks use."""

from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from fixture import run
from fixture_java import CLEARED, light_runtime


class LightRuntimeTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.on("refs/heads/a-branch")
        self.runtime = Path(folder.name)
        (self.runtime / "lib").mkdir()
        (self.runtime / "lib/cli.jar").write_text("the engine")

    def on(self, ref):
        self.enterContext(patch.dict("os.environ", {"GITHUB_REF": ref}))

    def launcher(self, text):
        (self.runtime / "ae").write_text(text)
        (self.runtime / "ae").chmod(0o755)

    def test_the_launcher_sets_the_light_compiler_after_it_cleared_the_options(self):
        self.launcher(f'#!/bin/sh\n{CLEARED}echo "$JDK_JAVA_OPTIONS|$_JAVA_OPTIONS|$1"\n')
        with light_runtime(self.runtime) as light:
            said = subprocess.run(
                [str(light / "ae"), "plan"],
                env={"JDK_JAVA_OPTIONS": "-Xint", "_JAVA_OPTIONS": "-Xint"},
                capture_output=True, text=True, check=True,
            )
        self.assertEqual("-XX:TieredStopAtLevel=1||plan\n", said.stdout)

    def test_the_checks_leave_the_log_of_whoever_runs_them_alone(self):
        self.launcher('#!/bin/sh\necho "{\\"log\\":\\"$AE_LOG\\"}"\n')
        self.assertEqual([{"log": "off"}], run(self.runtime / "ae", self.runtime, "plan"))

    def test_everything_else_is_the_runtimes_own_and_stays_after_the_checks(self):
        self.launcher(f"#!/bin/sh\n{CLEARED}")
        with light_runtime(self.runtime) as light:
            self.assertTrue((light / "lib/cli.jar").samefile(self.runtime / "lib/cli.jar"))
        self.assertFalse(light.exists())
        self.assertEqual("the engine", (self.runtime / "lib/cli.jar").read_text())
        self.assertEqual(f"#!/bin/sh\n{CLEARED}", (self.runtime / "ae").read_text())

    def test_githubs_run_of_main_uses_the_runtime_itself(self):
        self.on("refs/heads/main")
        with light_runtime(self.runtime) as light:
            self.assertEqual(self.runtime, light)

    def test_a_launcher_that_clears_the_options_differently_is_refused(self):
        self.launcher("#!/bin/sh\nexec java\n")
        with self.assertRaisesRegex(AssertionError, "no longer clears"):
            with light_runtime(self.runtime):
                self.fail("the checks would run without the setting")


if __name__ == "__main__":
    unittest.main()
