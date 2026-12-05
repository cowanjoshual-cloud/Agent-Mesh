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



if __name__ == "__main__":
    unittest.main()
