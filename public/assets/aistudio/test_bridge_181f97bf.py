import importlib.util
import unittest
from pathlib import Path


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


class RoomPresenceTests(unittest.TestCase):
    def test_presence_is_snapshotted_and_removed_when_connection_closes(self):
        room = server.Room()
        client = object()
        room.add(client)

        events = room.update_presence(client, {
            "name": "hermes-home",
            "host": "laptop",
        })
        self.assertEqual([True], [event["online"] for event in events])
        self.assertEqual(["hermes-home"], [p["name"] for p in room.presence_snapshot()])

        disconnected = room.remove(client)
        self.assertEqual("hermes-home", disconnected["name"])
        self.assertEqual([], room.presence_snapshot())

    def test_renaming_a_connection_announces_old_name_offline(self):
        room = server.Room()
        client = object()
        room.add(client)
        room.update_presence(client, {"name": "old-name"})

        events = room.update_presence(client, {"name": "new-name"})
        self.assertEqual(
            [("old-name", False), ("new-name", True)],
            [(event["name"], event["online"]) for event in events],
        )

    def test_restored_history_excludes_presence_and_keeps_chat_order(self):
        room = server.Room()
        restored = room.restore_history([
            {"type": "presence", "name": "hermes-home"},
            {"type": "chat", "sender": "operator", "body": "first"},
            {"type": "reply", "sender": "hermes-home", "body": "second"},
        ])
        self.assertEqual(2, restored)
        self.assertEqual(["first", "second"], [m["body"] for m in room.snapshot()])


if __name__ == "__main__":
    unittest.main()
