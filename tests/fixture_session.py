"""Read Inspector data from one retained design in an offline Engine session."""

import json
import subprocess
from threading import Event, Timer

from fixture_world import handshake


class Session:
    """Each call finishes before the next one starts. Notifications can arrive at any time."""

    def __init__(self, source, sink):
        self.source = source
        self.sink = sink
        self.sequence = 0

    def send(self, method, params=None, request=None):
        message = {"jsonrpc": "2.0", "method": method}
        if request is not None:
            message["id"] = request
        if params is not None:
            message["params"] = params
        body = json.dumps(message, separators=(",", ":"), ensure_ascii=False).encode()
        self.sink.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
        self.sink.flush()

    def receive(self):
        header = self.source.readline()
        if not header:
            raise EOFError("Engine closed the session before answering")
        name, _, value = header.partition(b":")
        if name.lower() != b"content-length" or not value.strip().isdigit():
            raise ValueError(f"Invalid Engine message header {header!r}")
        if self.source.readline() != b"\r\n":
            raise ValueError("Missing separator after Engine message header")
        size = int(value)
        body = self.source.read(size)
        if len(body) != size:
            raise EOFError(f"Engine returned {len(body)} of {size} bytes")
        return json.loads(body)

    def call(self, method, params=None):
        self.sequence += 1
        self.send(method, params, self.sequence)
        while True:
            message = self.receive()
            if "id" not in message and "method" in message:
                continue
            if message.get("id") != self.sequence or "result" not in message:
                raise ValueError(f"Unexpected reply to {method}: {message}")
            return message["result"]


def inspect_members(session, targets):
    results = {}
    for path, line in targets:
        result = session.call(
            "ae/workspace/members", {"path": path, "start": {"line": line, "character": 0}}
        )
        results[result["element"]["kind"]] = result
    settings = session.call("ae/workspace/settings", {"effective": True})
    (group,) = (entry for entry in settings["groups"] if entry["group"] == "earthworks")
    return results, group


def presentation_replies(ae, site, targets):
    """Use the same Engine session for member bindings and the site values they inherit."""
    with subprocess.Popen(
        [ae, "serve"], cwd=site, stdin=subprocess.PIPE, stdout=subprocess.PIPE
    ) as process:
        expired = Event()

        def stop():
            expired.set()
            process.kill()

        deadline = Timer(60, stop)
        deadline.start()
        try:
            session = Session(process.stdout, process.stdin)
            session.call(
                "initialize",
                {
                    "rootUri": site.resolve().as_uri(),
                    "capabilities": {},
                    "initializationOptions": handshake(site),
                },
            )
            session.send("initialized", {})
            results = inspect_members(session, targets)
            session.call("shutdown")
            session.send("exit")
            if process.wait(timeout=10) != 0:
                raise RuntimeError(f"Engine exited with status {process.returncode}")
            return results
        except (EOFError, OSError, RuntimeError) as error:
            if expired.is_set():
                raise TimeoutError("The Engine did not finish reading Inspector data") from error
            raise
        finally:
            deadline.cancel()
            deadline.join()
            if process.poll() is None:
                process.kill()
