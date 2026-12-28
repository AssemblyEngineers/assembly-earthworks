"""Exercise the hills forwarder on a synthetic seed without starting a container."""
from pathlib import Path
import socket
import subprocess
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

            def host(*options):
                return subprocess.check_output(
                    ['java', *options, '-cp', folder, 'SyncForward'], text=True
                )

            self.assertEqual('127.0.0.1', host('-Djava.net.preferIPv4Stack=true'))
            try:
                with socket.socket(socket.AF_INET6) as loopback:
                    loopback.bind(('::1', 0))
            except OSError:
                self.assertEqual('127.0.0.1', host())
            else:
                self.assertEqual('::1', host())

    def test_only_a_running_forwarder_with_new_classes_restarts(self):
        for changed, running in ((True, True), (True, False), (False, True)):
            with self.subTest(changed=changed, running=running), tempfile.TemporaryDirectory() as tmp:
                folder = Path(tmp)
                (folder / 'compose.yaml').touch()
                with (
                    patch.object(start_hills, 'HILLS', folder),
                    patch.object(start_hills, 'prepare_forwarder', return_value=changed),
                    patch.object(start_hills.subprocess, 'run') as run,
                ):
                    run.return_value.stdout = 'earthworks-hills-sync\n' if running else ''
                    start_hills.start()

                restarts = [
                    item for item in run.call_args_list if item.args[0][:2] == ['docker', 'restart']
                ]
                expected = [call(['docker', 'restart', 'earthworks-hills-sync'], check=True)]
                self.assertEqual(expected if changed and running else [], restarts)
