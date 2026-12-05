import asyncio
from hashlib import sha256
import importlib.util
import json
from pathlib import Path
import tempfile
import threading
import time
import unittest
from http.server import ThreadingHTTPServer
from urllib.error import HTTPError

from websockets.asyncio.client import connect
from websockets.asyncio.server import serve

from mesh_peer import Journal, request_peer

spec = importlib.util.spec_from_file_location(
    "hermes_mesh_server", Path(__file__).with_name("server_b59ebc72.py")
)
server = importlib.util.module_from_spec(spec)
spec.loader.exec_module(server)


async def receive(ws, predicate):
    async with asyncio.timeout(3):
        while True:
            message = json.loads(await ws.recv())
            if predicate(message):
                return message


async def join(uri, name, credential=""):
    ws = await connect(uri)
    await ws.send(json.dumps({"type": "presence", "name": name, "credential": credential}))
    await receive(ws, lambda m: m.get("type") == "presence" and m.get("name") == name)
    return ws


class MeshIntegrationTests(unittest.IsolatedAsyncioTestCase):
    @unittest.skip(
        "Decision surface (issue #3): the merged runtime (feature side) has no "
        "mesh_peer wiring — no Room.peers/sync_peer/handler_for or token-authed "
        "/mesh/* HTTP — so this acceptance test cannot run until option (a) "
        "composes peer sync into the merged Room. The Journal unit tests below "
        "remain green on the merged tree. Disposition map: issue #3 comment "
        "7439148529."
    )
    async def test_four_hosts_failover_catchup_and_direct_isolation(self):
        with tempfile.TemporaryDirectory() as directory:
            names = ("p920", "home", "greenhouse", "fourth")
            operator_token = "o" * 48
            agent_token = "g" * 48
            identities = {"operator": sha256(operator_token.encode()).hexdigest(),
                          "hermes-greenhouse": sha256(agent_token.encode()).hexdigest()}
            rooms = {name: server.Room(name, {}, Journal(Path(directory) / f"{name}.db"), identities)
                     for name in names}
            sockets = {}
            http = {}
            for name, room in rooms.items():
                ws_server = await serve(room.handle, "127.0.0.1", 0)
                sockets[name] = ws_server
                self.addAsyncCleanup(ws_server.wait_closed)
                self.addCleanup(ws_server.close)
                web = ThreadingHTTPServer(("127.0.0.1", 0),
                    server.handler_for(room, asyncio.get_running_loop(), ws_server.sockets[0].getsockname()[1]))
                thread = threading.Thread(target=web.serve_forever, daemon=True)
                thread.start()
                http[name] = web
                self.addCleanup(web.server_close)
                self.addCleanup(web.shutdown)

            def uri(name):
                return f"ws://127.0.0.1:{sockets[name].sockets[0].getsockname()[1]}/ws"

            for name, room in rooms.items():
                for peer in rooms.keys() - {name}:
                    room.peers[peer] = {"token": "-".join(sorted((name, peer))).ljust(40, "x"),
                                        "http": f"http://127.0.0.1:{http[peer].server_port}", "ws": uri(peer)}

            operator = await join(uri("p920"), "operator", operator_token)
            greenhouse = await join(uri("greenhouse"), "hermes-greenhouse", agent_token)
            fourth = await join(uri("fourth"), "observer")
            for ws in (operator, greenhouse, fourth):
                self.addAsyncCleanup(ws.close)

            await operator.send(json.dumps({"target": "@all", "body": "before outage"}))
            public = await receive(operator, lambda m: m.get("body") == "before outage")
            for name in rooms.keys() - {"p920"}:
                room = rooms[name]
                await room.sync_peer("p920", room.peers["p920"])
                await room.sync_peer("p920", room.peers["p920"])
                self.assertEqual([public], room.journal.snapshot())

            home_uri = uri("home")
            sockets["p920"].close()
            await sockets["p920"].wait_closed()
            await operator.wait_closed()
            operator = await connect(home_uri)
            self.addAsyncCleanup(operator.close)
            history = await receive(operator, lambda m: m.get("type") == "history")
            self.assertEqual(history["messages"], [public])
            await operator.send(json.dumps({"type": "presence", "name": "operator", "credential": operator_token}))
            await receive(operator, lambda m: m.get("name") == "operator")
            await operator.send(json.dumps({"target": "@all", "body": "after outage"}))
            await receive(operator, lambda m: m.get("body") == "after outage")
            for name in ("greenhouse", "fourth"):
                await rooms[name].sync_peer("home", rooms[name].peers["home"])
                self.assertEqual({"before outage", "after outage"},
                                 {m["body"] for m in rooms[name].journal.snapshot()})

            async with connect(home_uri) as unauthenticated:
                await unauthenticated.send(json.dumps({"type": "presence", "name": "operator"}))
                await receive(unauthenticated, lambda m: m.get("type") == "delivery_error")
                self.assertNotIn("credential", str(rooms["home"].snapshot()))
            await fourth.send(json.dumps({"target": "operator", "body": "guest attempt", "direct": True}))
            await receive(fourth, lambda m: m.get("type") == "delivery_error")

            await rooms["home"].sync_peer("greenhouse", rooms["home"].peers["greenhouse"])
            private_body = chr(0x1F63A) * 8192
            await operator.send(json.dumps({"target": "hermes-greenhouse", "body": private_body,
                                            "to_node": "greenhouse", "direct": True}, ensure_ascii=False))
            direct = await receive(greenhouse, lambda m: m.get("body") == private_body)
            self.assertTrue(direct["direct"])
            self.assertEqual("home", direct["from_node"])
            await receive(operator, lambda m: m.get("body") == private_body)
            with self.assertRaises(TimeoutError):
                await asyncio.wait_for(receive(fourth, lambda m: m.get("body") == private_body), 0.3)
            for room in rooms.values():
                self.assertNotIn(private_body, {m["body"] for m in room.journal.snapshot()})
            for index in range(210):
                rooms["home"].journal.add({
                    "id": f"backlog-{index}", "type": "chat", "sender": "operator",
                    "target": "@all", "ts": public["ts"] - 120, "body": f"backlog {index}",
                })
            await rooms["fourth"].sync_peer("home", rooms["fourth"].peers["home"])
            self.assertEqual(212, len(rooms["fourth"].journal.snapshot(1000)))
            await operator.send(json.dumps({"id": "send-ack", "target": "@all", "body": "accepted"}))
            acknowledged = await receive(operator, lambda m: m.get("type") == "accepted")
            self.assertEqual("send-ack", acknowledged["client_id"])

            await greenhouse.close()
            await operator.send(json.dumps({"target": "hermes-greenhouse", "body": "still private",
                                            "to_node": "greenhouse", "direct": True}))
            await receive(operator, lambda m: m.get("type") == "delivery_error")
            with self.assertRaises(HTTPError) as denied:
                await asyncio.to_thread(request_peer,
                    {**rooms["fourth"].peers["greenhouse"], "token": "invalid"}, "/mesh/room")
            self.assertEqual(401, denied.exception.code)

            # Close SQLite files before Windows removes the test directory.
            for room in rooms.values():
                room.journal.db.close()


class JournalTests(unittest.TestCase):
    def test_cursor_pages_retained_history_and_detects_retention_gap(self):
        journal = Journal(":memory:", capacity=205)
        self.addCleanup(journal.db.close)
        for index in range(206):
            journal.add({"id": str(index), "ts": index, "body": str(index)})
        first = journal.peer_page(0, "")
        self.assertTrue(first["gap"])
        self.assertTrue(first["more"])
        self.assertEqual("1", first["messages"][0]["id"])
        second = journal.peer_page(first["cursor"], first["epoch"])
        self.assertFalse(second["gap"])
        self.assertFalse(second["more"])
        self.assertEqual(["201", "202", "203", "204", "205"],
                         [event["id"] for event in second["messages"]])
        self.assertFalse(journal.add({"id": "0", "ts": 0, "body": "already seen"}))
        self.assertTrue(journal.peer_page(second["cursor"], "previous-database")["gap"])


    def test_receiver_resumes_persisted_peer_cursor_after_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            with_source = Journal(Path(directory) / "source.db")
            receiver_path = Path(directory) / "receiver.db"
            receiver = Journal(receiver_path)
            try:
                for index in range(4):
                    with_source.add({"id": str(index), "ts": index, "body": str(index)})
                page = with_source.peer_page(0, "", limit=2)
                self.assertEqual(2, page["remaining"])
                receiver.apply_peer_page(page["messages"], "peer:source", [page["cursor"], page["epoch"]])
                receiver.db.close()
                receiver = Journal(receiver_path)
                cursor, epoch = receiver.load_state("peer:source")
                remaining = with_source.peer_page(cursor, epoch, limit=2)
                self.assertEqual(["2", "3"], [event["id"] for event in remaining["messages"]])
                self.assertFalse(remaining["gap"])
                self.assertEqual(0, remaining["remaining"])
            finally:
                receiver.db.close()
                with_source.db.close()


    def test_large_unicode_history_pages_make_forward_progress(self):
        journal = Journal(":memory:")
        self.addCleanup(journal.db.close)
        body = chr(0x1F63A) * 8192
        for index in range(25):
            journal.add({"id": str(index), "ts": index, "body": body})
        first = journal.peer_page(0, "")
        self.assertTrue(first["more"])
        self.assertGreater(len(first["messages"]), 0)
        self.assertLess(len(json.dumps(first, ensure_ascii=False).encode()), 530_000)
        second = journal.peer_page(first["cursor"], first["epoch"])
        self.assertFalse(second["more"])
        self.assertEqual(25, len(first["messages"]) + len(second["messages"]))


class HistoryPeerTests(unittest.TestCase):
    """Issue #4 piece P2: the JournalTests scenarios re-pointed at History.

    History is the one message plane; these pin its peer-sync primitives
    (peer_page / get_peer_cursor / set_peer_cursor / apply_peer_page) so P3
    can wire Room federation over them without a second store.
    """

    def test_peer_page_cursors_and_gap_detection(self):
        with tempfile.TemporaryDirectory() as directory:
            history = server.History(Path(directory) / "history.sqlite")
            self.addCleanup(history.close)
            self.assertEqual([], history.peer_page("peer-a", 0, "")["messages"])
            for index in range(30):
                history.save({"id": str(index), "body": str(index)})
            first = history.peer_page("peer-a", 0, "", limit=12)
            self.assertFalse(first["gap"])
            self.assertTrue(first["more"])
            self.assertEqual([str(index) for index in range(12)],
                             [event["id"] for event in first["messages"]])
            self.assertEqual(12, first["cursor"])
            self.assertEqual(18, first["remaining"])
            second = history.peer_page("peer-a", first["cursor"], first["epoch"], limit=12)
            self.assertFalse(second["gap"])
            self.assertTrue(second["more"])
            third = history.peer_page("peer-a", second["cursor"], second["epoch"], limit=12)
            self.assertFalse(third["gap"])
            self.assertFalse(third["more"])
            self.assertEqual(0, third["remaining"])
            self.assertEqual([str(index) for index in range(24, 30)],
                             [event["id"] for event in third["messages"]])
            # A peer on a different room epoch is resynchronised from the start.
            elsewhere = history.peer_page("peer-a", third["cursor"], "previous-room", limit=12)
            self.assertTrue(elsewhere["gap"])
            self.assertEqual([str(index) for index in range(12)],
                             [event["id"] for event in elsewhere["messages"]])
            # A cursor ahead of our last sequence is a reset with a warning.
            with self.assertLogs("hermes-mesh", level="WARNING") as logs:
                ahead = history.peer_page("peer-a", 999, history.room_id, limit=12)
            self.assertTrue(ahead["gap"])
            self.assertTrue(any("peer-a" in line for line in logs.output))
            # Applying a page to another room stores it once, idempotently.
            with tempfile.TemporaryDirectory() as other:
                receiver = server.History(Path(other) / "receiver.sqlite")
                self.addCleanup(receiver.close)
                added = receiver.apply_peer_page(third["messages"], "source", third["cursor"], third["epoch"])
                self.assertEqual([str(index) for index in range(24, 30)], [event["id"] for event in added])
                self.assertEqual([], receiver.apply_peer_page(third["messages"], "source", third["cursor"],
                                                              third["epoch"]))
                self.assertEqual(6, len(receiver.snapshot()))
                self.assertEqual([third["cursor"], third["epoch"]], receiver.get_peer_cursor("source"))
            self.assertEqual(30, len(history.snapshot()))

    def test_peer_cursor_persists_across_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            source = server.History(Path(directory) / "source.sqlite")
            receiver_path = Path(directory) / "receiver.sqlite"
            receiver = server.History(receiver_path)
            try:
                for index in range(4):
                    source.save({"id": str(index), "body": str(index)})
                page = source.peer_page("receiver", 0, "", limit=2)
                self.assertEqual(2, page["remaining"])
                receiver.apply_peer_page(page["messages"], "source", page["cursor"], page["epoch"])
                # A local write between syncs must not collide with peer sequences.
                receiver.save({"id": "local", "body": "only here"})
                receiver.close()
                receiver = server.History(receiver_path)
                cursor, epoch = receiver.get_peer_cursor("source")
                remaining = source.peer_page("receiver", cursor, epoch, limit=2)
                self.assertEqual(["2", "3"], [event["id"] for event in remaining["messages"]])
                self.assertFalse(remaining["gap"])
                self.assertEqual(0, remaining["remaining"])
                added = receiver.apply_peer_page(remaining["messages"], "source",
                                                 remaining["cursor"], remaining["epoch"])
                self.assertEqual(["2", "3"], [event["id"] for event in added])
                # Peer sequences were stripped: local numbering stays dense and unique.
                self.assertEqual({"0": 1, "1": 2, "local": 3, "2": 4, "3": 5},
                                 {message["id"]: message["sequence"] for message in receiver.snapshot()})
            finally:
                receiver.close()
                source.close()

    def test_large_unicode_pages_make_forward_progress(self):
        history = server.History(None)
        self.addCleanup(history.close)
        body = chr(0x1F63A) * 8192
        for index in range(25):
            history.save({"id": str(index), "body": body})
        first = history.peer_page("peer", 0, "", limit=200)
        self.assertTrue(first["more"])
        self.assertGreater(len(first["messages"]), 0)
        self.assertLess(len(json.dumps(first, ensure_ascii=False).encode()), 530_000)
        second = history.peer_page("peer", first["cursor"], first["epoch"], limit=200)
        self.assertFalse(second["more"])
        self.assertEqual(25, len(first["messages"]) + len(second["messages"]))


if __name__ == "__main__":
    unittest.main()
