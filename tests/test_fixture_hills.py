"""Exercise the hills forwarder and server folder on synthetic seeds without starting a container."""
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import call, patch

import start_hills
from start_hills import prepare_forwarder


class ForwarderTest(unittest.TestCase):
    def test_loopback_is_selected_where_the_forwarder_runs(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            source = folder / 'SyncForward.java'
            source.write_text('''
class SyncForward {
    public static void main(String[] args) {
        System.out.print("127.0.0.1");
    }
}
''')
            self.assertTrue(prepare_forwarder(folder))
            patched = source.read_bytes()
            self.assertFalse(prepare_forwarder(folder))
            self.assertEqual(patched, source.read_bytes())

            # Each call names a port of this test, so no server on the usual one is asked.
            def host(port, *options):
                return subprocess.check_output(
                    ['java', f'-Dsync.port={port}', *options, '-cp', folder, 'SyncForward'], text=True
                )

            with socket.create_server(('127.0.0.1', 0)) as listener:
                self.assertEqual('127.0.0.1', host(listener.getsockname()[1]))
            try:
                listener = socket.create_server(('::1', 0), family=socket.AF_INET6)
            except OSError:
                return
            with listener:
                port = listener.getsockname()[1]
                self.assertEqual('::1', host(port))
                self.assertEqual('127.0.0.1', host(port, '-Djava.net.preferIPv4Stack=true'))

    def test_a_forwarder_with_an_earlier_choice_is_written_again(self):
        with tempfile.TemporaryDirectory() as directory:
            folder = Path(directory)
            source = folder / 'SyncForward.java'
            main = '''
class SyncForward {
    public static void main(String[] args) {
        System.out.print(SyncLoopback.host());
    }
}
'''
            added = '\n// The mod is not meant here.\nfinal class Added {}\n'
            source.write_text(main + start_hills.EARLIER_LOOPBACK + added)
            (folder / 'SyncLoopback.class').touch()
            self.assertTrue(prepare_forwarder(folder))
            self.assertEqual(main + start_hills.LOOPBACK + added, source.read_text())
            self.assertFalse(prepare_forwarder(folder))
            with socket.create_server(('127.0.0.1', 0)) as listener:
                found = subprocess.check_output(
                    ['java', f'-Dsync.port={listener.getsockname()[1]}', '-cp', folder, 'SyncForward'],
                    text=True,
                )
            self.assertEqual('127.0.0.1', found)

    def test_a_choice_that_somebody_wrote_stays(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'SyncForward.java'
            own = 'class SyncForward { String host = SyncLoopback.host(); }\nclass SyncLoopback {}\n'
            source.write_text(own)
            (source.parent / 'SyncLoopback.class').touch()
            self.assertFalse(prepare_forwarder(source.parent))
            self.assertEqual(own, source.read_text())

    def test_only_a_running_forwarder_with_new_classes_restarts(self):
        for changed, running in ((True, True), (True, False), (False, True)):
            with self.subTest(changed=changed, running=running), tempfile.TemporaryDirectory() as tmp:
                folder = Path(tmp)
                (folder / 'compose.yaml').touch()
                name = f'{start_hills.HILLS_NAME}-sync'
                with (
                    patch.object(start_hills, 'HILLS', folder),
                    patch.object(start_hills, 'check_server'),
                    patch.object(start_hills, 'prepare_forwarder', return_value=changed),
                    patch.object(start_hills.subprocess, 'run') as run,
                ):
                    run.return_value.stdout = f'{name}\n' if running else ''
                    start_hills.start()

                restarts = [
                    item for item in run.call_args_list if item.args[0][:2] == ['docker', 'restart']
                ]
                expected = [call(['docker', 'restart', name], check=True)]
                self.assertEqual(expected if changed and running else [], restarts)


def flat_server(folder):
    """A made-up flat server with the names, ports and files that a hills server is copied from."""
    (folder / 'seed/config').mkdir(parents=True)
    (folder / 'seed/mods').mkdir()
    (folder / 'seed/config/assembly-sync.properties').write_text('key=flat\nport=28754\n')
    (folder / 'forwarder').mkdir()
    (folder / 'forwarder/SyncForward.java').write_text('class SyncForward { String host = "127.0.0.1"; }\n')
    (folder / 'compose.yaml').write_text("""name: earthworks-flat
services:
  minecraft:
    container_name: earthworks-flat
    ports:
      - '127.0.0.1:25574:25565'
      - '127.0.0.1:28754:28755'
    environment:
      LEVEL_TYPE: 'minecraft:flat'
      SEED: '0'
  sync-forward:
    container_name: earthworks-flat-sync
volumes:
  sandbox:
    name: earthworks-flat-data
""")


def environment(home, **settings):
    """This process's environment with another home folder and only the given server settings."""
    names = ('EARTHWORKS_SERVERS', 'EARTHWORKS_SERVER_OFFSET', 'EARTHWORKS_FLAT_SERVER')
    kept = {name: value for name, value in os.environ.items() if name not in names}
    return {**kept, 'HOME': str(home), **settings}


# Starts the server, reads its profile as the gates do, then starts it again without the profile.
# The audit hook sees every file that Python opens or changes. Commands are recorded and not run.
PROBE = """
import json, os, subprocess, sys
from unittest.mock import patch
tests, root, home, folder = sys.argv[1:]
EVENTS = {'open', 'os.mkdir', 'os.rmdir', 'os.remove', 'os.rename', 'os.chmod', 'os.listdir',
          'os.scandir', 'os.link', 'os.symlink'}
touched = []
def record(event, args):
    if event in EVENTS:
        touched.extend(os.path.abspath(os.fsdecode(a)) for a in args[:2]
                       if isinstance(a, (str, bytes, os.PathLike)))
sys.addaudithook(record)
sys.path.insert(0, tests)
commands = []
def run(command, **options):
    commands.append([str(part) for part in command])
    return subprocess.CompletedProcess(command, 0, stdout=start_hills.HILLS_NAME + '-sync')
import start_hills, hills_gate, berm_gate, landscape_gate, terrace_gate, water_gate, history_gate
import water_replay, civic_fixture, scale_gate, scale_benchmark, scale_profile, sandbox_gate
with patch.object(subprocess, 'run', run):
    start_hills.start()
    hills_gate.check_hills_profile(hills_gate.PROFILE, hills_gate.SITE)
    first = hills_gate.PROFILE.read_bytes()
    made = json.loads(first)
    for field, other in (('port', 1), ('sandbox', False), ('sites', ['/another/checkout'])):
        hills_gate.PROFILE.write_text(json.dumps({name: {**made[name], field: other} for name in made}))
        try:
            hills_gate.check_hills_profile(hills_gate.PROFILE, hills_gate.SITE)
        except AssertionError:
            continue
        raise SystemExit('the gates took a profile with another ' + field)
    hills_gate.PROFILE.unlink()
    start_hills.start()
assert hills_gate.PROFILE.read_bytes() == first
# The interpreter's own folders are reached through links on some systems.
inside = [os.path.realpath(top) for top in (folder, root, sys.prefix, sys.base_prefix)]
outside = [path for path in map(os.path.realpath, list(touched))
           if path.startswith(home) or not any(path == top or path.startswith(top + os.sep) for top in inside)]
print(json.dumps({'outside': outside, 'commands': commands, 'target': hills_gate.TARGET,
                  'flat': [str(sandbox_gate.PROFILE), sandbox_gate.SERVER]}))
"""


class ServerFolderTest(unittest.TestCase):
    def test_a_server_in_another_folder_touches_nothing_outside_it(self):
        tests = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp).resolve() / 'home'
            home.mkdir()
            home.chmod(0o500)
            folder = home.parent / 'servers'
            flat_server(folder / 'earthworks-flat')
            env = environment(home, EARTHWORKS_SERVERS=str(folder), EARTHWORKS_SERVER_OFFSET='100')

            probe = subprocess.run(
                [sys.executable, '-B', '-c', PROBE, str(tests), str(tests.parent), str(home), str(folder)],
                env=env, cwd=folder, capture_output=True, text=True,
            )

            self.assertEqual(0, probe.returncode, probe.stderr)
            found = json.loads(probe.stdout.splitlines()[-1])
            hills = folder / 'earthworks-100-hills'
            profile = json.loads((hills / 'servers.json').read_text())['earthworks-100-hills']
            compose = (hills / 'compose.yaml').read_text()
            self.assertEqual([], found['outside'])
            self.assertEqual(28856, profile['port'])
            self.assertNotIn(profile['key'], probe.stdout + probe.stderr)
            self.assertNotIn('earthworks-flat', compose)
            for line in ('name: earthworks-100-hills\n', "'127.0.0.1:25676:25565'",
                         "'127.0.0.1:28856:28755'", 'name: earthworks-100-hills-data'):
                self.assertIn(line, compose)
            composed = [command[3] for command in found['commands'] if command[:3] == ['docker', 'compose', '-f']]
            self.assertEqual([str(hills / 'compose.yaml')] * 2, composed)
            self.assertIn(['docker', 'restart', 'earthworks-100-hills-sync'], found['commands'])
            self.assertIn(['docker', 'exec', 'earthworks-100-hills', 'rcon-cli', 'weather clear'],
                          found['commands'])
            self.assertEqual(['--servers', str(hills / 'servers.json'), '--server', 'earthworks-100-hills'],
                             found['target'])
            self.assertEqual([str(folder / 'servers.json'), 'earthworks-100-flat'], found['flat'])

    def test_the_settings_keep_the_usual_names_and_refuse_to_share_them(self):
        tests = Path(__file__).resolve().parent
        show = ('import sandbox_servers as s; print(s.FOLDER, s.FLAT_NAME, s.HILLS_NAME, s.FLAT_GAME_PORT,'
                ' s.HILLS_GAME_PORT, s.FLAT_PORT, s.HILLS_PORT)')
        with tempfile.TemporaryDirectory() as home:
            def load(**settings):
                return subprocess.run([sys.executable, '-B', '-c', show], cwd=tests, capture_output=True,
                                      text=True, env=environment(home, **settings))

            usual = load()
            self.assertEqual(f'{home}/.config/assembly-run earthworks-flat earthworks-hills '
                             '25574 25576 28754 28756\n', usual.stdout, usual.stderr)
            # No offset, and offsets that put a port on one the usual servers hold.
            for offset in ('', '2', '3180', '-100', '40000'):
                with self.subTest(offset=offset):
                    refused = load(EARTHWORKS_SERVERS=f'{home}/other', EARTHWORKS_SERVER_OFFSET=offset)
                    self.assertNotEqual(0, refused.returncode)
                    self.assertIn('EARTHWORKS_SERVER_OFFSET', refused.stderr)

    def test_a_profile_that_names_something_else_stays_as_it_is(self):
        with tempfile.TemporaryDirectory() as tmp:
            hills = Path(tmp) / 'hills'
            flat_server(Path(tmp) / 'flat')
            with (
                patch.object(start_hills, 'HILLS', hills),
                patch.object(start_hills, 'FLAT_SERVER', Path(tmp) / 'flat'),
                patch.object(start_hills.subprocess, 'run') as run,
            ):
                start_hills.create()
                profile = hills / 'servers.json'
                name = start_hills.HILLS_NAME
                made = json.loads(profile.read_text())[name]
                key = made['key']
                for text, reason in (
                    (json.dumps({name: {**made, 'sites': ['/another/checkout']}}), 'another checkout;'),
                    (json.dumps({name: {**made, 'key': 'other'}}), 'another key;'),
                    (json.dumps({'other': made}), 'another server;'),
                    ('dummy ' + key, 'is not a profile;'),
                ):
                    with self.subTest(reason=reason):
                        profile.write_text(text)

                        with self.assertRaisesRegex(ValueError, reason) as refused:
                            start_hills.start()

                        self.assertEqual(text, profile.read_text())
                        self.assertNotIn(key, str(refused.exception))
                run.assert_not_called()

    def test_a_server_without_its_compose_file_is_not_written_over(self):
        with tempfile.TemporaryDirectory() as tmp:
            hills = Path(tmp) / 'hills'
            hills.mkdir()
            (hills / 'servers.json').write_text('kept')
            with patch.object(start_hills, 'HILLS', hills):

                with self.assertRaisesRegex(ValueError, 'nothing was changed'):
                    start_hills.start()

            self.assertEqual(['servers.json'], [path.name for path in hills.iterdir()])
            self.assertEqual('kept', (hills / 'servers.json').read_text())

    def test_a_file_that_is_there_is_not_replaced(self):
        with tempfile.TemporaryDirectory() as tmp:
            profile = Path(tmp) / 'servers.json'
            profile.write_text('kept')

            with self.assertRaises(FileExistsError):
                start_hills.write_new(profile, 'another')

            self.assertEqual('kept', profile.read_text())
