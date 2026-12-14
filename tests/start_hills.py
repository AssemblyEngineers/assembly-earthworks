"""Provision a separate normal-generation sandbox from the existing flat sandbox binaries."""
import json
from pathlib import Path
import secrets
import shutil
import subprocess
from fixture import ROOT

BASE = Path.home() / '.config/assembly-run'
FLAT = BASE / 'earthworks-flat'
HILLS = BASE / 'earthworks-hills'
SITE = ROOT / 'build/hills-gate'
SEED = 8675309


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
    subprocess.run(['docker','compose','-f',HILLS/'compose.yaml','up','-d','--pull','never','--wait','--wait-timeout','240'], check=True)
    for command in ('gamerule randomTickSpeed 0','gamerule doMobSpawning false','gamerule doWeatherCycle false','weather clear','save-all flush'):
        subprocess.run(['docker','exec','earthworks-hills','rcon-cli',command],check=True)

if __name__ == '__main__': start()
