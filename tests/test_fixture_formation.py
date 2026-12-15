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


class FormationExampleTest(unittest.TestCase):
    def test_builds_sample_with_separate_classpaths_without_a_readme(self):
        with TemporaryDirectory() as directory:
            scratch = Path(directory)
            checkout = scratch / "checkout"
            sample_path = "fixtures/grade-markers"
            sample = checkout / sample_path
            copytree(ROOT / sample_path, sample)

            site = scratch / "site"
            installed = site / ".ae/components"
            installed.mkdir(parents=True)
            authoring_jar = b"shipped Earthworks authoring jar"
            component = BytesIO()
            with ZipFile(component, "w") as archive:
                archive.writestr("META-INF/assembly/authoring.jar", authoring_jar)
            packaged = component.getvalue()
            digest = sha(packaged)
            (installed / f"{digest}.jar").write_bytes(packaged)
            (site / "ae.lock").write_text(
                json.dumps({"components": {"earthworks": f"sha256:{digest}"}})
            )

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
                example = build_formation_example(javac, site, scratch, extension_api, authoring_api)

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
                    [str(extension_api), str(authoring_api), str(scratch / "authoring.jar")],
                ],
                classpaths,
            )
            self.assertEqual(authoring_jar, (scratch / "authoring.jar").read_bytes())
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
