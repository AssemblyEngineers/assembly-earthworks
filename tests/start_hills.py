"""Provision a separate normal-generation sandbox from the existing flat sandbox binaries."""
import json
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile
from fixture import ROOT

BASE = Path.home() / '.config/assembly-run'
FLAT = BASE / 'earthworks-flat'
HILLS = BASE / 'earthworks-hills'
SITE = ROOT / 'build/hills-gate'
SEED = 8675309


def prepare_forwarder(folder):
    """Select loopback inside the container and report whether new classes were installed."""
    source = folder / 'SyncForward.java'
    text = source.read_text()
    if 'SyncLoopback.host()' not in text:
        address = '"127.0.0.1"'
        if address not in text:
            raise ValueError('Expected the seed forwarder to use IPv4 loopback')
        text = text.replace(address, 'SyncLoopback.host()')
        text += '''
// The mod binds to IPv6 loopback when the container has it, and to IPv4 otherwise.
final class SyncLoopback {
    static String host() {
        try {
            var ipv6 = java.net.InetAddress.getByName("::1");
            if (java.net.NetworkInterface.getByInetAddress(ipv6) != null) {
                return "::1";
            }
        } catch (java.io.IOException unavailable) {
            // An IPv4-only JVM may reject the IPv6 address itself.
        }
        return "127.0.0.1";
    }
}
'''
    elif (folder / 'SyncLoopback.class').is_file():
        return False

    # Compile first so a failed build leaves the previous forwarder intact.
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        staging = Path(tmp)
        candidate = staging / source.name
        candidate.write_text(text)
        subprocess.run(['javac', '--release', '17', '-d', staging, candidate], check=True)
        for compiled in staging.glob('*.class'):
            compiled.replace(folder / compiled.name)
        candidate.replace(source)
    return True


def reload_running_forwarder():
    """Only a running JVM can still have the old classes loaded."""
    name = 'earthworks-hills-sync'
    running = subprocess.run(
        ['docker', 'ps', '--filter', f'name=^/{name}$', '--format', '{{.Names}}'],
        check=True, capture_output=True, text=True,
    )
    if running.stdout.strip() == name:
        subprocess.run(['docker', 'restart', name], check=True)


def start():
    HILLS.mkdir(mode=0o700, exist_ok=True)
    if not (HILLS / 'compose.yaml').exists():
        for name in ('seed', 'forwarder'):
            shutil.copytree(FLAT / name, HILLS / name)
        key = secrets.token_hex(32)
        config = HILLS / 'seed/config/assembly-sync.properties'
        config.write_text('key=' + key + '\nport=28754\nbackup_schedule=none (disposable Earthworks sandbox)\n')
        (HILLS / 'rcon.env').write_text('RCON_PASSWORD=' + secrets.token_hex(24) + '\n')
        (HILLS / 'servers.json').write_text(json.dumps({'earthworks-hills': {'key': key, 'port': 28756, 'sandbox': True, 'sites': [str(SITE)]}}))
        for name in ('servers.json', 'rcon.env'): (HILLS / name).chmod(0o600)
        compose = (FLAT / 'compose.yaml').read_text().replace('earthworks-flat', 'earthworks-hills').replace('25574:', '25576:').replace('28754:', '28756:').replace("'minecraft:flat'", "'minecraft:normal'").replace("SEED: '0'", f"SEED: '{SEED}'")
        (HILLS / 'compose.yaml').write_text(compose)
    if prepare_forwarder(HILLS / 'forwarder'):
        reload_running_forwarder()
    subprocess.run(['docker','compose','-f',HILLS/'compose.yaml','up','-d','--pull','never','--wait','--wait-timeout','240'], check=True)
    for command in ('gamerule randomTickSpeed 0','gamerule doMobSpawning false','gamerule doWeatherCycle false','weather clear','save-all flush'):
        subprocess.run(['docker','exec','earthworks-hills','rcon-cli',command],check=True)

if __name__ == '__main__': start()
