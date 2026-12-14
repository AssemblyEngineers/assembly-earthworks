"""Checks the runtime evidence required before an offline fixture is installed."""
from contextlib import ExitStack
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import fixture_runtime as runtime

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
        self.jars = sorted(runtime.RUNTIME_MODULES | {'dependency.jar'})
        for name in self.jars:
            (self.runtime / 'lib' / name).write_bytes(name.encode())

    def marker(self, revision=runtime.REVISION, jars=None):
        (self.runtime / '.installed').write_text(json.dumps({
            'revision': revision, 'jars': self.jars if jars is None else jars,
        }))

    def candidate(self, revision=runtime.REVISION):
        hashes = {name: runtime.sha((self.runtime / 'lib' / name).read_bytes())
                  for name in ('extension-api.jar', 'authoring-api.jar')}
        (self.runtime / 'candidate.json').write_text(json.dumps({
            'source_revision': revision, 'runtime_sha256': hashes,
        }))

    def test_accepts_complete_studio_installation(self):
        self.marker()
        self.assertEqual(runtime.REVISION, runtime.validate_runtime(self.runtime))

    def test_rejects_missing_or_malformed_marker(self):
        with self.assertRaises(FileNotFoundError):
            runtime.validate_runtime(self.runtime)
        (self.runtime / '.installed').write_text('{')
        with self.assertRaises(json.JSONDecodeError):
            runtime.validate_runtime(self.runtime)

    def test_rejects_wrong_marker_revision(self):
        self.marker(revision='wrong')
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)

    def test_rejects_missing_required_or_listed_jars(self):
        self.marker(jars=[name for name in self.jars if name != 'authoring.jar'])
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)
        self.marker()
        (self.runtime / 'lib/dependency.jar').unlink()
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)

    def test_rejects_invalid_inventory_and_missing_executable(self):
        for jars in (None, ['../outside.jar'], self.jars + [self.jars[0]], [42]):
            (self.runtime / '.installed').write_text(json.dumps({
                'revision': runtime.REVISION, 'jars': jars,
            }))
            with self.subTest(jars=jars), self.assertRaises(ValueError):
                runtime.validate_runtime(self.runtime)
        self.marker()
        os.chmod(self.runtime / 'jdk/bin/javac', 0o644)
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)

    def test_candidate_hashes_and_revision_cannot_be_bypassed_by_marker(self):
        self.marker()
        self.candidate()
        self.assertEqual(runtime.REVISION, runtime.validate_runtime(self.runtime))
        (self.runtime / 'lib/authoring-api.jar').write_bytes(b'changed')
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)
        self.candidate(revision='wrong')
        with self.assertRaises(ValueError):
            runtime.validate_runtime(self.runtime)
        (self.runtime / 'candidate.json').write_text('{')
        with self.assertRaises(json.JSONDecodeError):
            runtime.validate_runtime(self.runtime)

    def test_candidate_must_load_the_engine_and_have_an_executable_launcher(self):
        self.candidate()
        (self.runtime / 'lib/engine.jar').unlink()
        with self.assertRaisesRegex(ValueError, 'engine.jar'):
            runtime.validate_runtime(self.runtime)
        (self.runtime / 'lib/engine.jar').write_bytes(b'engine.jar')
        (self.runtime / 'ae').chmod(0o644)
        with self.assertRaisesRegex(ValueError, 'executable'):
            runtime.validate_runtime(self.runtime)

    def test_runtime_verifies_all_declared_hashes_including_the_launcher(self):
        self.marker()
        marker = self.runtime / '.installed'
        data = json.loads(marker.read_text())
        data['runtime_sha256'] = {
            name: runtime.sha((self.runtime / 'lib' / name).read_bytes())
            for name in self.jars
        }
        data['launcher_sha256'] = runtime.sha((self.runtime / 'ae').read_bytes())
        marker.write_text(json.dumps(data))
        self.assertEqual(runtime.REVISION, runtime.validate_runtime(self.runtime))
        (self.runtime / 'lib/cli.jar').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'cli.jar'):
            runtime.validate_runtime(self.runtime)
        (self.runtime / 'lib/cli.jar').write_bytes(b'cli.jar')
        (self.runtime / 'ae').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'launcher'):
            runtime.validate_runtime(self.runtime)

    def test_candidate_checks_its_whole_module_path_and_each_recorded_hash(self):
        self.candidate()
        marker = self.runtime / 'candidate.json'
        data = json.loads(marker.read_text())
        data['launch'] = {'module_path': ['lib/' + name for name in self.jars]}
        data['runtime_sha256'] = {name: runtime.sha(name.encode()) for name in self.jars}
        data['runtime_sha256']['cli.jar'] = runtime.sha(b'other CLI')
        marker.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, 'cli.jar'):
            runtime.validate_runtime(self.runtime)
        data['runtime_sha256']['cli.jar'] = runtime.sha(b'cli.jar')
        data['launch']['module_path'].remove('lib/world.jar')
        marker.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, 'world.jar'):
            runtime.validate_runtime(self.runtime)

    def test_install_checks_runtime_before_fixture_work(self):
        self.marker(revision='wrong')
        with self.assertRaises(ValueError):
            fixture.install(self.runtime, self.runtime / 'unused.jar', self.runtime / 'site')
        self.assertFalse((self.runtime / 'site').exists())


    def test_a_candidate_with_a_launch_description_needs_hashes_for_all_its_jars(self):
        self.candidate()
        marker = self.runtime / "candidate.json"
        data = json.loads(marker.read_text())
        data["launch"] = {"module_path": ["lib/" + name for name in self.jars]}
        marker.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "hashes"):
            runtime.validate_runtime(self.runtime)

    def test_declared_pack_is_part_of_the_recorded_installation(self):
        self.marker()
        marker = self.runtime / ".installed"
        data = json.loads(marker.read_text())
        data["vanilla_sha256"] = runtime.PACK_DIGEST
        marker.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "physics pack"):
            runtime.validate_runtime(self.runtime)


class PhysicsPackTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.installation = self.root / "runtime"
        self.bundled = self.installation / runtime.PACK
        self.bundled.parent.mkdir(parents=True)
        self.jar = b"pack from the pinned release"
        stack = ExitStack()
        self.addCleanup(stack.close)
        stack.enter_context(patch.dict(os.environ, {"AE_VANILLA_PACK": ""}))
        stack.enter_context(patch.object(runtime, "ROOT", self.root))
        stack.enter_context(patch.object(runtime, "PACK_DIGEST", runtime.sha(self.jar)))

    def test_a_bundled_pack_works_without_an_engine_checkout(self):
        self.bundled.write_bytes(self.jar)
        with patch.object(runtime.subprocess, "check_output") as git:
            self.assertEqual(runtime.physics_pack(self.installation), self.bundled)
            git.assert_not_called()

    def test_an_explicit_path_wins_and_must_match_the_pin(self):
        self.bundled.write_bytes(self.jar)
        override = self.root / "override.jar"
        override.write_bytes(b"different")
        os.environ["AE_VANILLA_PACK"] = str(override)
        with self.assertRaisesRegex(ValueError, "hash mismatch"):
            runtime.physics_pack(self.installation)
        override.write_bytes(self.jar)
        self.assertEqual(runtime.physics_pack(self.installation), override)

    def test_a_failed_export_leaves_the_previous_cache_intact(self):
        with patch.object(runtime.subprocess, "check_output", return_value=self.jar) as git:
            cache = runtime.physics_pack(self.installation)
            self.assertEqual(git.call_args.args[0][-1],
                             f"{runtime.REVISION}:engine/{runtime.PACK.as_posix()}")
            self.assertEqual(runtime.physics_pack(self.installation), cache)
            git.assert_called_once()
        cache.write_bytes(b"original cached file")
        with patch.object(runtime.subprocess, "check_output", return_value=b"wrong revision"):
            with self.assertRaisesRegex(ValueError, "hash mismatch"):
                runtime.physics_pack(self.installation)
        self.assertEqual(cache.read_bytes(), b"original cached file")

    def test_missing_engine_checkout_explains_the_available_inputs(self):
        error = runtime.subprocess.CalledProcessError(128, "git")
        with patch.object(runtime.subprocess, "check_output", side_effect=error):
            with self.assertRaisesRegex(ValueError, "AE_VANILLA_PACK.*AE_ENGINE_CLONE"):
                runtime.physics_pack(self.installation)


if __name__ == '__main__':
    unittest.main()
