"""Checks the runtime evidence required before an offline fixture is installed."""
import json
import os
from pathlib import Path
import tempfile
import unittest

import fixture


class RuntimeValidationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.runtime = Path(self.temp.name)
        (self.runtime / 'lib').mkdir()
        (self.runtime / 'jdk/bin').mkdir(parents=True)
        for path in ('ae', 'jdk/bin/java', 'jdk/bin/javac'):
            executable = self.runtime / path
            executable.write_text('executable')
            executable.chmod(0o755)
        self.jars = sorted(fixture.RUNTIME_MODULES | {'dependency.jar'})
        for name in self.jars:
            (self.runtime / 'lib' / name).write_bytes(name.encode())

    def marker(self, revision=fixture.REVISION, jars=None):
        (self.runtime / '.installed').write_text(json.dumps({
            'revision': revision, 'jars': self.jars if jars is None else jars,
        }))

    def candidate(self, revision=fixture.REVISION):
        hashes = {name: fixture.sha((self.runtime / 'lib' / name).read_bytes())
                  for name in ('extension-api.jar', 'authoring-api.jar')}
        (self.runtime / 'candidate.json').write_text(json.dumps({
            'source_revision': revision, 'runtime_sha256': hashes,
        }))

    def test_accepts_complete_studio_installation(self):
        self.marker()
        self.assertEqual(fixture.REVISION, fixture.validate_runtime(self.runtime))

    def test_rejects_missing_or_malformed_marker(self):
        with self.assertRaises(FileNotFoundError):
            fixture.validate_runtime(self.runtime)
        (self.runtime / '.installed').write_text('{')
        with self.assertRaises(json.JSONDecodeError):
            fixture.validate_runtime(self.runtime)

    def test_rejects_wrong_marker_revision(self):
        self.marker(revision='wrong')
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)

    def test_rejects_missing_required_or_listed_jars(self):
        self.marker(jars=[name for name in self.jars if name != 'authoring.jar'])
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)
        self.marker()
        (self.runtime / 'lib/dependency.jar').unlink()
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)

    def test_rejects_invalid_inventory_and_missing_executable(self):
        for jars in (None, ['../outside.jar'], self.jars + [self.jars[0]], [42]):
            (self.runtime / '.installed').write_text(json.dumps({
                'revision': fixture.REVISION, 'jars': jars,
            }))
            with self.subTest(jars=jars), self.assertRaises(ValueError):
                fixture.validate_runtime(self.runtime)
        self.marker()
        os.chmod(self.runtime / 'jdk/bin/javac', 0o644)
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)

    def test_candidate_hashes_and_revision_cannot_be_bypassed_by_marker(self):
        self.marker()
        self.candidate()
        self.assertEqual(fixture.REVISION, fixture.validate_runtime(self.runtime))
        (self.runtime / 'lib/authoring-api.jar').write_bytes(b'changed')
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)
        self.candidate(revision='wrong')
        with self.assertRaises(ValueError):
            fixture.validate_runtime(self.runtime)
        (self.runtime / 'candidate.json').write_text('{')
        with self.assertRaises(json.JSONDecodeError):
            fixture.validate_runtime(self.runtime)

    def test_install_checks_runtime_before_fixture_work(self):
        self.marker(revision='wrong')
        with self.assertRaises(ValueError):
            fixture.install(self.runtime, self.runtime / 'unused.jar', self.runtime / 'site')
        self.assertFalse((self.runtime / 'site').exists())


if __name__ == '__main__':
    unittest.main()
