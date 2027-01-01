"""Provision a separate normal-generation sandbox from the existing flat sandbox binaries."""
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile
from fixture import ROOT
from sandbox_servers import FLAT_SERVER, HILLS, HILLS_GAME_PORT, HILLS_NAME, HILLS_PORT

SITE = ROOT / 'build/hills-gate'
SEED = 8675309

LOOPBACK = '''
// The mod listens on one loopback address, and which one depends on its version and the container.
final class SyncLoopback {
    static String host() {
        int port = Integer.getInteger("sync.port", 28754);
        try (var probe = new java.net.Socket("::1", port)) {
            return "::1";
        } catch (java.io.IOException silent) {
            // Nothing answers on IPv6, so the mod is on IPv4 or not up yet.
        }
        return "127.0.0.1";
    }
}
'''

# What this script gave a server before. It asked for the container's address, not for the mod.
EARLIER_LOOPBACK = '''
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


def prepare_forwarder(folder):
    """Make the forwarder find the mod inside the container and report whether new classes were installed."""
    source = folder / 'SyncForward.java'
    text = source.read_text()
    if 'SyncLoopback.host()' not in text:
        address = '"127.0.0.1"'
        if address not in text:
            raise ValueError('Expected the seed forwarder to use IPv4 loopback')
        text = text.replace(address, 'SyncLoopback.host()') + LOOPBACK
    elif EARLIER_LOOPBACK in text:
        # Only this script's own text gives way. Whatever somebody wrote beside it or in its place stays.
        text = text.replace(EARLIER_LOOPBACK, LOOPBACK)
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
    name = f'{HILLS_NAME}-sync'
    running = subprocess.run(
        ['docker', 'ps', '--filter', f'name=^/{name}$', '--format', '{{.Names}}'],
        check=True, capture_output=True, text=True,
    )
    if running.stdout.strip() == name:
        subprocess.run(['docker', 'restart', name], check=True)


def write_new(path, text, mode=0o600):
    """Create a file. One that is already there is never replaced."""
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, mode), 'w') as out:
        out.write(text)


def profile_of(key):
    return {HILLS_NAME: {'key': key, 'port': HILLS_PORT, 'sandbox': True, 'sites': [str(SITE)]}}


def hills_compose(flat):
    """The flat server's compose file under the hills names and ports."""
    for old, new in (
        ('earthworks-flat', HILLS_NAME),
        ('25574:', f'{HILLS_GAME_PORT}:'),
        ('28754:', f'{HILLS_PORT}:'),
        ("'minecraft:flat'", "'minecraft:normal'"),
        ("SEED: '0'", f"SEED: '{SEED}'"),
    ):
        # A value left as it was could be the name or the port of a server that is running.
        if old not in flat:
            raise ValueError(f'{FLAT_SERVER / "compose.yaml"} lacks {old}; nothing was changed')
        flat = flat.replace(old, new)
    return flat


def create():
    """Copy the flat server into a hills server with its own key, names and ports."""
    kept = [name for name in ('seed', 'forwarder', 'servers.json', 'rcon.env') if (HILLS / name).exists()]
    if kept:
        raise ValueError(f'{HILLS} holds {", ".join(kept)} but no compose.yaml; nothing was changed')
    compose = hills_compose((FLAT_SERVER / 'compose.yaml').read_text())
    HILLS.mkdir(mode=0o700, parents=True, exist_ok=True)
    for name in ('seed', 'forwarder'):
        shutil.copytree(FLAT_SERVER / name, HILLS / name)
    key = secrets.token_hex(32)
    # The copy still holds the flat server's key.
    config = HILLS / 'seed/config/assembly-sync.properties'
    config.write_text('key=' + key + '\nport=28754\nbackup_schedule=none (disposable Earthworks sandbox)\n')
    write_new(HILLS / 'rcon.env', 'RCON_PASSWORD=' + secrets.token_hex(24) + '\n')
    write_new(HILLS / 'servers.json', json.dumps(profile_of(key)))
    # Written last, since its presence marks a complete server.
    write_new(HILLS / 'compose.yaml', compose, 0o644)


def check_server():
    """Confirm that the folder holds the selected server, and write a missing profile again.

    A profile that is there is only read. The messages leave out the key.
    """
    compose = (HILLS / 'compose.yaml').read_text()
    if f'name: {HILLS_NAME}\n' not in compose or f':{HILLS_PORT}:28755' not in compose:
        raise ValueError(f'{HILLS / "compose.yaml"} is not for {HILLS_NAME} on port {HILLS_PORT}; '
                         'nothing was changed')
    config = HILLS / 'seed/config/assembly-sync.properties'
    keys = [line.removeprefix('key=') for line in config.read_text().splitlines() if line.startswith('key=')]
    if len(keys) != 1 or not keys[0]:
        raise ValueError(f'{config} does not name one key; nothing was changed')
    expected = profile_of(keys[0])

    path = HILLS / 'servers.json'
    if not path.exists():
        write_new(path, json.dumps(expected))
        return
    try:
        found = json.loads(path.read_bytes())
    except ValueError:
        # The parser's error would carry the file's text with it.
        raise ValueError(f'{path} is not a profile; nothing was changed') from None
    target = found[HILLS_NAME] if isinstance(found, dict) and list(found) == [HILLS_NAME] else None
    if not isinstance(target, dict):
        raise ValueError(f'{path} names another server; nothing was changed')
    differing = [
        label
        for label, field in (('checkout', 'sites'), ('key', 'key'), ('port', 'port'), ('sandbox setting', 'sandbox'))
        if target.get(field) != expected[HILLS_NAME][field]
    ]
    if differing:
        raise ValueError(f'{path} names another {" and ".join(differing)}; nothing was changed')


def start():
    if (HILLS / 'compose.yaml').exists():
        check_server()
    else:
        create()
    if prepare_forwarder(HILLS / 'forwarder'):
        reload_running_forwarder()
    subprocess.run(['docker','compose','-f',HILLS/'compose.yaml','up','-d','--pull','never','--wait','--wait-timeout','240'], check=True)
    for command in ('gamerule randomTickSpeed 0','gamerule doMobSpawning false','gamerule doWeatherCycle false','weather clear','save-all flush'):
        subprocess.run(['docker','exec',HILLS_NAME,'rcon-cli',command],check=True)

if __name__ == '__main__': start()
