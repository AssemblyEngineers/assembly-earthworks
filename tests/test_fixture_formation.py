"""Checks which inputs compile the README example and which outputs get packaged."""

import json
import os
import unittest
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from zipfile import ZipFile

from fixture import build_formation_example
from fixture_runtime import sha


class FormationExampleTest(unittest.TestCase):
    def test_packages_classes_from_isolated_api_classpaths(self):
        with TemporaryDirectory() as directory:
            scratch = Path(directory)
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
                entry, bytecode = compiled[command[-1].stem]
                output = scratch / entry
                output.parent.mkdir(parents=True, exist_ok=True)
                output.write_bytes(bytecode)

            with patch("fixture.subprocess.run", side_effect=compile_source) as compiler:
                example = build_formation_example(javac, site, scratch, extension_api, authoring_api)

            classpaths = []
            for invocation in compiler.call_args_list:
                (command,) = invocation.args
                self.assertEqual(javac, command[0])
                classpaths.append(command[command.index("-cp") + 1].split(os.pathsep))
            self.assertEqual(
                [
                    [str(extension_api)],
                    [str(extension_api), str(authoring_api), str(scratch / "authoring.jar")],
                ],
                classpaths,
            )
            self.assertEqual(authoring_jar, (scratch / "authoring.jar").read_bytes())
            with ZipFile(example) as archive:
                self.assertEqual(compiled["MarkerKind"][1], archive.read(kind_class))
                nested = archive.read("META-INF/assembly/authoring.jar")
            with ZipFile(BytesIO(nested)) as authoring:
                self.assertEqual(compiled["MarkerAuthor"][1], authoring.read(author_class))
