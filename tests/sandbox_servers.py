"""Where the sandbox servers keep their files, and the names and ports they answer to.

Two settings move them, so that a second server can run beside the usual one.
`EARTHWORKS_SERVERS` names another folder for the servers and their profiles.
`EARTHWORKS_SERVER_OFFSET` is added to every port and put into every container name.
"""
import json
import os
from pathlib import Path

USUAL = Path.home() / '.config/assembly-run'
FOLDER = Path(os.path.abspath(os.environ.get('EARTHWORKS_SERVERS') or USUAL))
OFFSET = int(os.environ.get('EARTHWORKS_SERVER_OFFSET') or 0)

# Docker knows containers and volumes by name, not by folder. Under the usual names, a server in
# another folder would take over the containers and the world of the usual one.
if FOLDER != USUAL and not OFFSET:
    raise ValueError('EARTHWORKS_SERVERS names another folder, so EARTHWORKS_SERVER_OFFSET must give '
                     'its servers their own names and ports')

USUAL_PORTS = (25574, 25576, 28754, 28756)
FLAT_GAME_PORT, HILLS_GAME_PORT, FLAT_PORT, HILLS_PORT = (port + OFFSET for port in USUAL_PORTS)
if OFFSET and (OFFSET < 0 or HILLS_PORT > 65535
               or {FLAT_GAME_PORT, HILLS_GAME_PORT, FLAT_PORT, HILLS_PORT} & set(USUAL_PORTS)):
    raise ValueError(f'EARTHWORKS_SERVER_OFFSET={OFFSET} gives no ports apart from the usual ones')

PREFIX = f'earthworks-{OFFSET}' if OFFSET else 'earthworks'
FLAT_NAME = PREFIX + '-flat'
HILLS_NAME = PREFIX + '-hills'

HILLS = FOLDER / HILLS_NAME
# The flat server that a new hills server is copied from. It may be outside the folder.
FLAT_SERVER = Path(os.path.abspath(os.environ.get('EARTHWORKS_FLAT_SERVER') or FOLDER / 'earthworks-flat'))


def check_hills_profile(path, site):
    """Refuse any server but the selected hills sandbox, opened to this checkout's gate site."""
    profile = json.loads(path.read_bytes())
    assert list(profile) == [HILLS_NAME]
    target = profile[HILLS_NAME]
    assert target['sites'] == [str(site)] and target['sandbox'] is True and target['port'] == HILLS_PORT
