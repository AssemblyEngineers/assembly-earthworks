"""Exercise the hills forwarder on a synthetic seed without starting a container."""
from pathlib import Path
import socket
import subprocess
import tempfile
import unittest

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
            prepare_forwarder(folder)
            patched = source.read_bytes()
            prepare_forwarder(folder)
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
