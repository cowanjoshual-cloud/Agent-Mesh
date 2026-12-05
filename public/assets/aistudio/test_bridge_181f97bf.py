import asyncio
import importlib.util
import json
import unittest
from pathlib import Path
from unittest.mock import patch


BRIDGE_PATH = Path(__file__).with_name("bridge_181f97bf.py")
SPEC = importlib.util.spec_from_file_location("hermes_mesh_bridge", BRIDGE_PATH)
bridge = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(bridge)
SERVER_PATH = Path(__file__).with_name("server_b59ebc72.py")
SERVER_SPEC = importlib.util.spec_from_file_location("hermes_mesh_server", SERVER_PATH)
server = importlib.util.module_from_spec(SERVER_SPEC)
SERVER_SPEC.loader.exec_module(server)


class BridgeTests(unittest.TestCase):
    def setUp(self):
        self.bridge = bridge.Bridge("hermes-greenhouse")

    def test_group_messages_are_answered(self):
        message = {
            "type": "chat",
            "sender": "operator",
            "target": "@all",
        }
        for name in ("hermes-home", "hermes-greenhouse", "hermes-desktop"):
            self.assertTrue(bridge.Bridge(name).should_respond(message))
        self.assertTrue(self.bridge.should_respond({
            "type": "chat",
            "sender": "operator",
            "target": "@room",
        }))

    def test_direct_and_multi_select_targets_are_answered_case_insensitively(self):
        self.assertTrue(self.bridge.should_respond({
            "type": "chat",
            "sender": "operator",
            "target": "HERmes-Greenhouse",
        }))
        self.assertTrue(self.bridge.should_respond({
            "type": "chat",
            "sender": "operator",
            "target": "hermes-home, @hermes-greenhouse",
        }))

    def test_unaddressed_and_agent_reply_messages_are_ignored(self):
        self.assertFalse(self.bridge.should_respond({
            "type": "chat",
            "sender": "operator",
            "target": "hermes-home",
        }))
        self.assertFalse(self.bridge.should_respond({
            "type": "reply",
            "sender": "hermes-home",
            "target": "@all",
        }))
        self.assertFalse(self.bridge.should_respond({
            "type": "chat",
            "sender": "hermes-greenhouse",
            "target": "@all",
        }))

    def test_context_includes_recent_chat_and_excludes_presence(self):
        context = bridge.format_room_context([
            {"type": "presence", "name": "hermes-home"},
            {"type": "chat", "sender": "operator", "body": "hello"},
            {"type": "reply", "sender": "hermes-home", "body": "Hi there"},
        ])
        self.assertIn("operator: hello", context)
        self.assertIn("hermes-home: Hi there", context)
        self.assertNotIn("presence", context)

    def test_default_model_is_not_overridden(self):
        prompt = "test prompt"
        self.assertEqual(
            [bridge.HERMES_BIN, "-z", prompt],
            bridge.hermes_command(prompt, model=""),
        )
        self.assertEqual(
            [bridge.HERMES_BIN, "-z", prompt, "-m", "configured-model"],
            bridge.hermes_command(prompt, model="configured-model"),
        )



class BridgeQueueTests(unittest.IsolatedAsyncioTestCase):
    async def test_unsent_reply_can_be_sent_on_reconnected_socket(self):
        client = bridge.Bridge("hermes-greenhouse")
        client.jobs = asyncio.Queue(2)
        client.outbox = asyncio.Queue(2)
        client.pending_reply = None
        received = []

        class DownSocket:
            async def send(self, raw):
                raise OSError("disconnected")

        class ReconnectedSocket:
            async def send(self, raw):
                received.append(json.loads(raw))

        with patch.object(bridge, "hermes_reply", return_value="answer"):
            worker = asyncio.create_task(client._answer())
            try:
                await client.jobs.put(({
                    "body": "question", "direct": True, "from_node": "home",
                    "sender": "operator", "threadId": "greenhouse-dm",
                }, ""))
                with self.assertRaises(OSError):
                    await asyncio.wait_for(client._send_replies(DownSocket()), 2)
                reply_id = client.pending_reply["id"]
                sender = asyncio.create_task(client._send_replies(ReconnectedSocket()))
                try:
                    await asyncio.wait_for(client.outbox.join(), 2)
                finally:
                    sender.cancel()
                    await asyncio.gather(sender, return_exceptions=True)
            finally:
                worker.cancel()
                await asyncio.gather(worker, return_exceptions=True)

        self.assertEqual(1, len(received))
        self.assertEqual(reply_id, received[0]["id"])
        self.assertEqual("greenhouse-dm", received[0]["threadId"])
        self.assertEqual("home", received[0]["to_node"])
        self.assertTrue(received[0]["direct"])


if __name__ == "__main__":
    unittest.main()
