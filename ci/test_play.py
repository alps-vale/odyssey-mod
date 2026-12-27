import sys
import unittest
from collections import Counter
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).with_name("play")))

import scene


class Assertions(unittest.TestCase):
    def setUp(self) -> None:
        stage = scene.Stage.__new__(scene.Stage)
        stage.clients = ["scout"]
        stage.began = stage.started = stage.acted = stage.linked = 0.0
        stage.lines, stage.sent, stage.met = [], [], Counter()
        stage.until = lambda check, seconds, since=None: check()
        self.stage = stage

    def send(self, at: float, text: str = "Brannoc: gg") -> None:
        self.stage.started = self.stage.acted = at
        self.stage.sends(text)

    def arrive(self, at: float, text: str = "[Alps] [Warden] Brannoc: gg", origin: str = "discord") -> None:
        self.stage.lines.append((at, origin, text))

    def test_a_lost_second_line_is_caught(self) -> None:
        self.send(1)
        self.arrive(2)
        scene.expect(self.stage, "discord", "Brannoc: gg")
        self.send(3)
        with self.assertRaisesRegex(AssertionError, "sent 2 times but seen 1"):
            scene.expect(self.stage, "discord", "Brannoc: gg")
        self.arrive(4)
        scene.expect(self.stage, "discord", "Brannoc: gg")

    def test_a_late_first_line_does_not_stand_in_for_the_second(self) -> None:
        self.send(1)
        self.send(2)
        self.arrive(3)
        with self.assertRaises(AssertionError):
            scene.expect(self.stage, "discord", "Brannoc: gg")

    def test_a_doubled_first_line_does_not_stand_in_for_the_second(self) -> None:
        self.send(1)
        self.arrive(2)
        self.arrive(2.5)
        self.send(3)
        with self.assertRaises(AssertionError):
            scene.expect(self.stage, "discord", "Brannoc: gg")

    def test_refuse_ignores_lines_from_before_the_step(self) -> None:
        self.send(1)
        self.arrive(2)
        self.send(3)
        scene.refuse(self.stage, "discord", "Brannoc: gg")
        self.arrive(4)
        with self.assertRaises(AssertionError):
            scene.refuse(self.stage, "discord", "Brannoc: gg")

    def test_text_the_scene_did_not_send_needs_a_new_line_each_time(self) -> None:
        self.arrive(1, "Connection interrupted.", "game:scout")
        scene.expect(self.stage, "game", "interrupted")
        with self.assertRaises(AssertionError):
            scene.expect(self.stage, "game", "interrupted")


class Keys(unittest.TestCase):
    def test_chords_hold_plain_keys_and_flag_modifiers(self) -> None:
        with patch.object(scene, "client") as client:
            scene.press("scout", "f3+d")
            client.assert_called_with("scout", "key", keys=["f3", "d"], modifiers=0)
            scene.press("scout", "ctrl+a")
            client.assert_called_with("scout", "key", keys=["a"], modifiers=2)


if __name__ == "__main__":
    unittest.main()
