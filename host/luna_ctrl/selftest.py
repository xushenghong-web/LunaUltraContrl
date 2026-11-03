"""Offline regressions for luna_ctrl: command bodies against the
hardware-verified OpenInstaCine vectors, capture-status parsing, heartbeat
framing, and the WLAN profile XML shape. Run: python -m luna_ctrl.selftest
"""

from __future__ import annotations

import unittest

from luna_ble_test.ucd2 import Reassembler

from .camera import (REC_START_BODY, REC_STOP_BODY, WAKE_GIMBAL_BODY, heartbeat_packet,
                     gimbal_move_body, parse_capture_status, zigzag32)
from .wlan import PROFILE_TEMPLATE

# OpenInstaCine hardware-verified vectors (test_luna_wire.py).
GIMBAL_LEFT_99 = bytes.fromhex("0801120310c601")   # action 1, horizontal +99
GIMBAL_UP_99 = bytes.fromhex("0801120308c601")     # action 1, vertical +99
GIMBAL_RECENTER = bytes.fromhex("08021200")        # action 2


class GimbalBodyTests(unittest.TestCase):
    """Vectors from OpenInstaCine test_luna_wire.py (hardware-verified)."""

    def test_move_matches_official_app(self):
        self.assertEqual(gimbal_move_body(0, 99), GIMBAL_LEFT_99)
        self.assertEqual(gimbal_move_body(99, 0), GIMBAL_UP_99)
        self.assertEqual(gimbal_move_body(0, 0), bytes.fromhex("08011200"))

    def test_clamped_speeds(self):
        self.assertEqual(gimbal_move_body(150, -150), gimbal_move_body(99, -99))

    def test_recenter_and_wake(self):
        self.assertEqual(GIMBAL_RECENTER, bytes.fromhex("08021200"))
        self.assertEqual(WAKE_GIMBAL_BODY, bytes.fromhex("0805"))

    def test_zigzag(self):
        self.assertEqual(zigzag32(99), 198)
        self.assertEqual(zigzag32(-99), 197)

    def test_record_bodies(self):
        self.assertEqual(REC_START_BODY, bytes.fromhex("0801"))
        self.assertEqual(REC_STOP_BODY, bytes.fromhex("1001"))


class CaptureStatusTests(unittest.TestCase):
    @staticmethod
    def body(state: int, seconds: int) -> bytes:
        from luna_ble_test.proto import blob, integer

        return blob(1, integer(1, state) + integer(2, seconds))

    def test_recording_states(self):
        self.assertTrue(parse_capture_status(self.body(1, 42))["recording"])
        self.assertFalse(parse_capture_status(self.body(0, 0))["recording"])
        self.assertFalse(parse_capture_status(self.body(8, 0))["recording"])

    def test_seconds_roundtrip(self):
        status = parse_capture_status(self.body(2, 75))
        self.assertEqual((status["state"], status["seconds"]), (2, 75))

    def test_malformed_is_none(self):
        self.assertIsNone(parse_capture_status(b""))
        self.assertIsNone(parse_capture_status(bytes.fromhex("0801")))


class HeartbeatTests(unittest.TestCase):
    def test_type5_frame_valid(self):
        packet = heartbeat_packet(7)
        frames = Reassembler().feed(packet)
        self.assertEqual(len(frames), 1)
        self.assertEqual(frames[0].frame_type, 5)


class WlanProfileTests(unittest.TestCase):
    def test_profile_contains_ssid_and_key(self):
        xml = PROFILE_TEMPLATE.format(ssid="Luna Test", password="secret1")
        self.assertIn("<name>Luna Test</name>", xml)
        self.assertIn("<keyMaterial>secret1</keyMaterial>", xml)
        self.assertIn("WPA2PSK", xml)


if __name__ == "__main__":
    unittest.main(verbosity=2)
