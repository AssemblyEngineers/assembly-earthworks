"""Run the pinned Engine with less of Java's optimizing."""

import contextlib
import os
from pathlib import Path
import tempfile


# Clears what a person's environment holds, so that it can't change a solve.
CLEARED = "unset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH\n"
# An `ae` of the checks runs for seconds. Java's second compiler takes most of the processor time of
# such a run and doesn't end it sooner. What a program computes doesn't depend on the compiler.
LIGHT = "export JDK_JAVA_OPTIONS=-XX:TieredStopAtLevel=1\n"


@contextlib.contextmanager
def light_runtime(runtime):
    """A folder that stands for `runtime`: its own files, behind a launcher that sets `LIGHT`.

    The Engine starts its solvers as processes of their own, which take over the setting. GitHub's
    run of the main branch keeps the runtime as it is, since that is what a person runs.
    """
    if os.environ.get("GITHUB_REF") == "refs/heads/main":
        yield runtime
        return
    launcher = (runtime / "ae").read_text()
    if launcher.count(CLEARED) != 1:
        raise AssertionError(f"{runtime / 'ae'} no longer clears Java's options in one line")
    with tempfile.TemporaryDirectory(prefix="light-runtime-") as directory:
        light = Path(directory).resolve()
        for file in runtime.resolve().iterdir():
            if file.name != "ae":
                (light / file.name).symlink_to(file)
        (light / "ae").write_text(launcher.replace(CLEARED, CLEARED + LIGHT))
        (light / "ae").chmod(0o755)
        yield light
