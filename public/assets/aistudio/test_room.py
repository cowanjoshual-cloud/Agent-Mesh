"""Protocol and persistence tests for the Hermes Mesh room."""

import asyncio
import json
import tempfile
import unittest
from pathlib import Path

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosedError, InvalidStatus

from server_b59ebc72 import History, Room, Web, handshake

ORIGIN = "http://hub.example.ts.net:8123"
OWNER = {"Tailscale-User-Login": "owner@example.com"}


async def receive(socket):
    return json.loads(await asyncio.wait_for(socket.recv(), 3))


async def send(socket, **message):
    await socket.send(json.dumps(message))


class MeshTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        files = tempfile.TemporaryDirectory()
        self.addCleanup(files.cleanup)
        self.path = Path(files.name) / "room.sqlite"
        self.history = History(self.path)
        self.addCleanup(self.history.close)
        self.room = Room(self.history, ["Alpha", "Beta"])
        web = Web(self.history, b"", None)
        self.server = await serve(
            self.room.connect, "127.0.0.1", 0,
            process_request=handshake("127.0.0.1", 0, web, ORIGIN, OWNER["Tailscale-User-Login"]),
        )
        self.addAsyncCleanup(self.stop_server)
        self.url = f"ws://127.0.0.1:{self.server.sockets[0].getsockname()[1]}/ws"

    async def stop_server(self):
        self.server.close()
        await self.server.wait_closed()

    def browser(self):
        return connect(self.url, origin=ORIGIN, additional_headers=OWNER)

    def agent(self):
        return connect(self.url, additional_headers=OWNER)

    async def test_group_reply_and_direct_follow_up(self):
        async with self.browser() as browser, self.agent() as alpha, self.agent() as beta:
            snapshot = await receive(browser)
            self.assertEqual(snapshot["participants"], [
                {"name": "Alpha", "online": False}, {"name": "Beta", "online": False},
            ])
            await send(alpha, type="presence", name="Alpha")
            self.assertEqual((await receive(browser))["type"], "room_roster")
            await send(beta, type="presence", name="Beta")
            self.assertTrue(all(agent["online"] for agent in (await receive(browser))["participants"]))

            await send(browser, sender="Operator", target="@agents", body="First question")
            question = await receive(browser)
            first = question["id"]
            self.assertEqual(question["delivery"], {"Alpha": "waiting", "Beta": "waiting"})
            self.assertEqual((await receive(alpha))["id"], first)
            self.assertEqual((await receive(beta))["id"], first)

            await send(alpha, type="reply", reply_to=first, body="Alpha answer")
            self.assertEqual((await receive(browser))["sender"], "Alpha")
            self.assertEqual((await receive(browser))["status"], "replied")
            await send(beta, type="reply", reply_to=first, body="Beta answer")
            self.assertEqual((await receive(browser))["sender"], "Beta")
            self.assertEqual((await receive(browser))["status"], "replied")

            await send(browser, sender="Operator", target="Alpha", body="Follow-up")
            question = await receive(browser)
            request = await receive(alpha)
            self.assertEqual(request["target"], "Alpha")
            self.assertEqual(request["id"], question["id"])
            self.assertEqual(request["context"], [
                {"sender": "Operator", "body": "First question"},
                {"sender": "Alpha", "body": "Alpha answer"},
            ])
            with self.assertRaises(TimeoutError):
                await asyncio.wait_for(beta.recv(), 0.05)
            await alpha.close()
            self.assertEqual((await receive(browser))["status"], "interrupted")
            self.assertFalse((await receive(browser))["participants"][0]["online"])

        reopened = History(self.path)
        try:
            messages = reopened.snapshot()
            self.assertEqual(messages[0]["delivery"], {"Alpha": "replied", "Beta": "replied"})
            self.assertEqual(messages[-1]["delivery"], {"Alpha": "interrupted"})
        finally:
            reopened.close()

    async def test_identity_and_origin_are_required(self):
        for headers, origin in (({}, ORIGIN), (OWNER, "https://elsewhere.example")):
            with self.assertRaises(InvalidStatus) as blocked:
                async with connect(self.url, origin=origin, additional_headers=headers):
                    self.fail("unauthorized socket connected")
            self.assertEqual(blocked.exception.response.status_code, 403)

    async def test_android_socket_joins_the_same_room(self):
        android = self.url + "/android"
        with self.assertRaises(InvalidStatus) as blocked:
            async with connect(android):
                self.fail("unauthorized Android client connected")
        self.assertEqual(blocked.exception.response.status_code, 403)
        async with self.browser() as browser, self.agent() as alpha:
            await receive(browser)
            await send(alpha, type="presence", name="Alpha")
            await receive(browser)
            async with connect(android, additional_headers=OWNER) as mobile:
                snapshot = await receive(mobile)
                self.assertTrue(snapshot["participants"][0]["online"])
                await send(mobile, sender="Android", target="Alpha", body="Hello from Android")
                prompt = await receive(mobile)
                request = await receive(alpha)
                self.assertEqual(request["id"], prompt["id"])
                self.assertEqual((await receive(browser))["body"], "Hello from Android")
                await send(alpha, type="reply", reply_to=prompt["id"], body="Hello phone")
                reply = await receive(mobile)
                self.assertEqual(reply["reply_to"], prompt["id"])
                self.assertEqual(reply["body"], "Hello phone")
                self.assertEqual((await receive(mobile))["status"], "replied")

    async def test_duplicate_name_cannot_answer_for_the_agent(self):
        async with self.browser() as browser, self.agent() as alpha, self.agent() as duplicate:
            await receive(browser)
            await send(alpha, type="presence", name="Alpha")
            await receive(browser)
            await send(duplicate, type="presence", name="Alpha")
            with self.assertRaises(ConnectionClosedError) as rejected:
                await receive(duplicate)
            self.assertEqual(rejected.exception.rcvd.code, 1008)


if __name__ == "__main__":
    unittest.main()
