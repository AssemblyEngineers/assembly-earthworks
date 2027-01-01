"""Check the formation sample's compile and packaging boundaries."""

import json
import os
import unittest
from io import BytesIO
from pathlib import Path
from shutil import copytree
from tempfile import TemporaryDirectory
from unittest.mock import patch
from zipfile import ZipFile

from fixture import build_formation_example
from fixture_runtime import ROOT, sha
from fixture_world import LOCK, state


def installed_site(scratch, authoring_jar):
    """Lock a component that ships the given authoring jar."""
    site = scratch / "site"
    installed = state(site) / "components"
    installed.mkdir(parents=True)
    component = BytesIO()
    with ZipFile(component, "w") as archive:
        archive.writestr("META-INF/assembly/authoring.jar", authoring_jar)
    packaged = component.getvalue()
    digest = sha(packaged)
    (installed / f"{digest}.jar").write_bytes(packaged)
    (site / LOCK).write_text(json.dumps({"components": {"earthworks": f"sha256:{digest}"}}))
    return site


class FormationExampleTest(unittest.TestCase):
    def test_refuses_a_published_jar_that_differs_from_the_installed_one(self):
        with TemporaryDirectory() as directory:
            scratch = Path(directory)
            site = installed_site(scratch, b"shipped Earthworks authoring jar")
            published = scratch / "published/earthworks-authoring.jar"
            published.parent.mkdir()
            published.write_bytes(b"some other authoring jar")

            with (
                patch("fixture.subprocess.run") as compiler,
                self.assertRaisesRegex(ValueError, "differs from the installed component"),
            ):
                build_formation_example(
                    scratch / "jdk/bin/javac",
                    site,
                    scratch,
                    scratch / "published/extension-api.jar",
                    scratch / "published/authoring-api.jar",
                    published,
                )

            compiler.assert_not_called()

    def test_builds_sample_with_separate_classpaths_without_a_readme(self):
        with TemporaryDirectory() as directory:
            scratch = Path(directory)
            checkout = scratch / "checkout"
            sample_path = "fixtures/grade-markers"
            sample = checkout / sample_path
            copytree(ROOT / sample_path, sample)

            authoring_jar = b"shipped Earthworks authoring jar"
            site = installed_site(scratch, authoring_jar)
            earthworks_authoring = scratch / "published/earthworks-authoring.jar"
            earthworks_authoring.parent.mkdir()
            earthworks_authoring.write_bytes(authoring_jar)

            javac = scratch / "jdk/bin/javac"
            extension_api = scratch / "published/extension-api.jar"
            authoring_api = scratch / "published/authoring-api.jar"
            kind_class = "markers/MarkerKind.class"
            author_class = "markers/authoring/MarkerAuthor.class"
            compiled = {
                "MarkerKind": (kind_class, b"compiled marker kind"),
                "MarkerAuthor": (author_class, b"compiled marker author"),
            }

            def compile_source(command, **_options):
                source = command[-1]
                self.assertTrue(source.is_file(), source)
                entry, bytecode = compiled[source.stem]
                output = scratch / entry
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_bytes(bytecode)

            with (
                patch("fixture.ROOT", checkout),
                patch("fixture.subprocess.run", side_effect=compile_source) as compiler,
            ):
                example = build_formation_example(
                    javac, site, scratch, extension_api, authoring_api, earthworks_authoring
                )

            sources = []
            classpaths = []
            for invocation in compiler.call_args_list:
                (command,) = invocation.args
                self.assertEqual(javac, command[0])
                sources.append(command[-1])
                classpaths.append(command[command.index("-cp") + 1].split(os.pathsep))
            self.assertEqual(
                [
                    sample / "engine/src/main/java/markers/MarkerKind.java",
                    sample / "authoring/src/main/java/markers/authoring/MarkerAuthor.java",
                ],
                sources,
            )
            self.assertEqual(
                [
                    [str(extension_api)],
                    [str(extension_api), str(authoring_api), str(earthworks_authoring)],
                ],
                classpaths,
            )
            with ZipFile(example) as archive:
                self.assertCountEqual(
                    ["component.json", kind_class, "META-INF/assembly/authoring.jar"],
                    archive.namelist(),
                )
                self.assertEqual(
                    (sample / "component.json").read_bytes(), archive.read("component.json")
                )
                self.assertEqual(compiled["MarkerKind"][1], archive.read(kind_class))
                nested = archive.read("META-INF/assembly/authoring.jar")
            with ZipFile(BytesIO(nested)) as authoring:
                self.assertEqual([author_class], authoring.namelist())
                self.assertEqual(compiled["MarkerAuthor"][1], authoring.read(author_class))
