"""Verify byte counts, message correlation and bounded failure in the offline Inspector client."""

import io
import json
import unittest

from fixture_session import Session


def frame(message):
    body = json.dumps(message).encode()
    return f"Content-Length: {len(body)}\r\n\r\n".encode() + body


class SessionTest(unittest.TestCase):
    def test_receives_notifications_and_a_null_shutdown_response(self):
        status = frame({"method": "ae/status", "params": {}})
        bound = frame({"id": 1, "result": {"members": []}})
        stopped = frame({"id": 2, "result": None})
        channel = Session(io.BytesIO(status + bound + stopped), io.BytesIO())
        self.assertEqual({"members": []}, channel.call("ae/workspace/members"))
        self.assertIsNone(channel.call("shutdown"))

    def test_sends_a_byte_count_for_a_non_ascii_path(self):
        output = io.BytesIO()
        channel = Session(io.BytesIO(), output)
        channel.send("initialize", {"rootUri": "file:///café"})
        header, body = output.getvalue().split(b"\r\n\r\n")
        self.assertEqual(f"Content-Length: {len(body)}".encode(), header)
        self.assertEqual("file:///café", json.loads(body)["params"]["rootUri"])

    def test_refuses_a_wrong_reply_and_a_remote_error(self):
        for reply in ({"id": 2, "result": {}}, {"id": 1, "error": {"message": "stopped"}}):
            with self.subTest(reply=reply), self.assertRaisesRegex(ValueError, "initialize"):
                Session(io.BytesIO(frame(reply)), io.BytesIO()).call("initialize")

    def test_reports_a_missing_or_short_body(self):
        for reply in (b"", b"Content-Length: 12\r\n\r\n{}"):
            with self.subTest(reply=reply), self.assertRaises(EOFError):
                Session(io.BytesIO(reply), io.BytesIO()).call("initialize")

    def test_refuses_invalid_framing(self):
        for reply in (b"Content-Length: -1\r\n\r\n", b"Content-Length: 2\r\n{}"):
            with self.subTest(reply=reply), self.assertRaises(ValueError):
                Session(io.BytesIO(reply), io.BytesIO()).call("initialize")
