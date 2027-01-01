"""`ae apply` against a sync mod that writes whatever it is sent, for the checks that need a site's
receipts and ownership index: a solver is only told who built a block once an apply has said so.
"""

import hashlib
import json
import threading
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from fixture import run
from fixture_world import state

SERVER = "sandbox"
INFO = (
    b'{"dimensions":[{"height":384,"id":"minecraft:overworld","min_y":-64}],"game":"1.20.1",'
    b'"mod":"0.2.0","protection_version":3,"protocol":"0.2.0",'
    b'"scratch_box":{"dimension":"minecraft:overworld","max":[-29001,319,-29001],'
    b'"min":[-30000,-64,-30000]},'
    b'"settings":{"backup_schedule":"daily at 04:00",'
    b'"forceloaded":{"minecraft:overworld":[[0,0],[1,0],[0,1]]},"random_tick_speed":3,'
    b'"saving":true,"tile_drops":true,"transaction_item_drops":false},"tick":1728000}'
)


class Mod(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def answer(self, status, body):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = self.path.split("?")[0]
        stored = {"/v1/registry": self.server.registry, "/v1/snapshot": self.server.snapshot}
        if path == "/v1/info":
            self.answer(200, INFO)
        elif path in stored:
            self.answer(200, stored[path].read_bytes())
        else:
            self.answer(404, b"")

    def do_PUT(self):
        self.answer(200, self.rfile.read(int(self.headers["Content-Length"])))

    def do_POST(self):
        sent = self.rfile.read(int(self.headers["Content-Length"]))
        self.server.sent.append(sent)
        asked = json.loads(sent)
        cells = sum(len(unit) for unit in asked["units"])
        key = asked["key"]
        done = {
            "cells": cells,
            "finished_tick": 1728003,
            "id": "tx-" + hashlib.sha256(key.encode()).hexdigest(),
            "key": key,
            "request": "sha256:" + hashlib.sha256(sent).hexdigest(),
            "state": "done",
            "written": cells,
        }
        self.answer(202, json.dumps(done, separators=(",", ":"), sort_keys=True).encode())


@contextmanager
def scripted_mod():
    server = ThreadingHTTPServer(("127.0.0.1", 0), Mod)
    # What each apply or rollback sent, for a check that holds one to another.
    server.sent = []
    thread = threading.Thread(target=server.serve_forever)
    thread.start()
    try:
        yield server
    finally:
        server.shutdown()
        thread.join()
        server.server_close()


def apply(ae, site, registry, snapshot, plan_id):
    """Apply a plan that was made from the stored registry and snapshot. The caller puts the planned
    cells into its next capture.
    """
    site = site.resolve()
    with scripted_mod() as mod:
        mod.registry = state(site) / "registry" / (registry + ".json")
        mod.snapshot = state(site) / "snapshots" / (snapshot + ".json")
        servers = {
            SERVER: {
                "key": "sandbox-key",
                "port": mod.server_address[1],
                "sandbox": True,
                "sites": [str(site)],
            }
        }
        (site / "servers.json").write_text(json.dumps(servers))
        run(ae, site, "apply", plan_id, "--server", SERVER, "--servers", "servers.json")
