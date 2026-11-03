"""Offline self-test against independent fixtures from the OpenInstaCine lab
(checksum vectors, Node/WebCrypto-generated HKDF and AES-GCM fixtures, and a
local Luna v1.0.288 greeting capture). Run: python -m luna_ble_test.selftest
"""

from __future__ import annotations

import asyncio
import unittest
from pathlib import Path
from unittest.mock import patch

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

from . import crypto, proto, ucd2
from .proto import blob, encryption_schemes, fields, integer, one, options, varint
from .session import GattSession
from .ucd2 import Reassembler, checksum, decode_message, encode_frame

# External captured fixture (OpenInstaCine test_ucd2.py; no identifiers/credentials).
GET_OPTIONS = bytes.fromhex(
    "55 43 44 32 01 0c 04 10 0f 00 00 00 "
    "08 00 02 01 00 00 80 00 00 08 30 08 0f 08 0b 7c 00 8e 7c".replace(" ", ""))

# Local Luna v1.0.288 capture frames (OpenInstaCine test_ucd2.py).
LUNA_GREETING = bytes.fromhex("55434432010c050100000000112834b2")
LUNA_LIVE_START = bytes.fromhex(
    "55434432010c0452150000000100024d000080000010012080f702382b500e6001e497c1ce")

# Synthetic/public bootstrap fixtures (OpenInstaCine test_luna_wire.py): the HKDF
# and AES-GCM vectors were independently generated with Node crypto / WebCrypto.
SHARED = bytes.fromhex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")
KEY = bytes.fromhex("25531003115702b3eb9e5327a35a97dd")
HEADER = bytes.fromhex("55434432012b04010d000000")
NONCE = bytes.fromhex("000102030405060708090a0b")
TAG = bytes.fromhex("7173624439c47060d937e9e93c8385a0")
CIPHERTEXT = bytes.fromhex("dd28d4cce260a45d70b8a9e399")
PAYLOAD = bytes.fromhex("c8000201000000000012020801")
PACKET = HEADER + bytes.fromhex("401d03") + NONCE + TAG + CIPHERTEXT


def validated(packet: bytes) -> ucd2.Frame:
    return Reassembler().feed(packet + checksum(packet).to_bytes(4, "little"))[0]


class ChecksumTests(unittest.TestCase):
    def test_stream_sized_vector(self):
        self.assertEqual(checksum(bytes(range(256)) * 256), 0x582A0F28)

    def test_captured_frame_vector(self):
        self.assertEqual(checksum(GET_OPTIONS[:-4]), 0x7C8E007C)


class FramingTests(unittest.TestCase):
    def test_luna_greeting_and_live_start(self):
        frames = Reassembler().feed(LUNA_GREETING + LUNA_LIVE_START)
        self.assertEqual([f.frame_type for f in frames], [5, 4])
        message = frames[1].plain_message()
        self.assertEqual((message.code, message.identifier), (1, 77))
        self.assertEqual(message.body, bytes.fromhex("10012080f702382b500e6001"))

    def test_captured_get_options_message(self):
        frame = Reassembler().feed(GET_OPTIONS)[0]
        message = frame.plain_message()
        self.assertEqual((message.code, message.identifier, message.identifier_flags),
                         (8, 1, 0x80000000))
        self.assertEqual(message.body, bytes.fromhex("0830080f080b"))

    def test_every_split_point(self):
        for split in range(1, len(GET_OPTIONS)):
            parser = Reassembler()
            self.assertEqual(parser.feed(GET_OPTIONS[:split]), [])
            frames = parser.feed(GET_OPTIONS[split:] + GET_OPTIONS)
            self.assertEqual([x.raw for x in frames], [GET_OPTIONS, GET_OPTIONS])
            self.assertFalse(parser.pending)

    def test_noise_and_corruption_recover(self):
        bad = bytearray(GET_OPTIONS)
        bad[21] ^= 1
        parser = Reassembler()
        frames = parser.feed(b"noise" + bytes(bad) + GET_OPTIONS)
        self.assertEqual([f.raw for f in frames], [GET_OPTIONS])
        self.assertEqual(parser.bad_checksums, 1)

    def test_roundtrip_plain(self):
        packet = encode_frame(9, PAYLOAD)
        frame = Reassembler().feed(packet)[0]
        message = decode_message(frame)
        self.assertEqual((message.code, message.identifier, message.body),
                         (200, 1, PAYLOAD[9:]))


class CryptoTests(unittest.TestCase):
    def test_independent_hkdf_vector(self):
        self.assertEqual(crypto.derive_key(SHARED), KEY)

    def test_p256_scalar_one_vector(self):
        private = ec.derive_private_key(1, ec.SECP256R1())
        public = private.public_key().public_bytes(Encoding.X962, PublicFormat.UncompressedPoint)
        self.assertEqual(
            crypto.complete_key_exchange(private, integer(1, 1) + blob(2, public)), KEY)

    def test_rejects_error_codes_and_bad_points(self):
        private = ec.derive_private_key(1, ec.SECP256R1())
        public = private.public_key().public_bytes(Encoding.X962, PublicFormat.UncompressedPoint)
        for status in (0, 2, 3, 4, 5, 100):
            with self.subTest(status=status):
                with self.assertRaises(ValueError):
                    crypto.complete_key_exchange(private, integer(1, status) + blob(2, public))
        for bad in (b"", b"\x04" + bytes(64), b"\x02" + bytes(32)):
            with self.assertRaises(ValueError):
                crypto.complete_key_exchange(private, integer(1, 1) + blob(2, bad))

    def test_envelope_fixture_both_directions(self):
        frame = validated(PACKET)
        self.assertTrue(frame.scheme3_encrypted)
        message = decode_message(frame, KEY)
        self.assertEqual((message.code, message.identifier, message.body),
                         (200, 1, bytes.fromhex("12020801")))
        with patch("luna_ble_test.ucd2.os.urandom", return_value=NONCE):
            self.assertEqual(encode_frame(1, PAYLOAD, KEY), frame.raw)

    def test_gcm_rejects_tampering(self):
        for offset in (7, 15, 27, 43):
            tampered = bytearray(PACKET)
            tampered[offset] ^= 1
            with self.subTest(offset=offset):
                with self.assertRaises(InvalidTag):
                    decode_message(validated(bytes(tampered)), KEY)
        with self.assertRaises(InvalidTag):
            decode_message(validated(PACKET), bytes(16))


class ProtoTests(unittest.TestCase):
    def test_bootstrap_shapes(self):
        self.assertEqual(options([36, 37, 43]), bytes.fromhex("08240825082b"))
        self.assertEqual(options([48, 15, 30]), bytes.fromhex("0830080f081e"))
        self.assertEqual(encryption_schemes(bytes.fromhex("0a03030201")), [3, 2, 1])
        self.assertEqual(encryption_schemes(bytes.fromhex("080308020801")), [3, 2, 1])
        self.assertEqual(one(b"", 1, 0), 0)

    def test_malformed_protobuf_rejected(self):
        for data in (b"\x08\x80", b"\x12\x05a", b"\x00", b"\x0b", b"\x09abc",
                     b"\x08" + b"\xff" * 9 + b"\x02"):
            with self.subTest(data=data):
                with self.assertRaises(ValueError):
                    fields(data)
        for value in (-1, 1 << 64):
            with self.assertRaises(ValueError):
                varint(value)


class SessionTests(unittest.IsolatedAsyncioTestCase):
    def make_session(self, reply: bytes) -> GattSession:
        session = GattSession(object(), wire_log=None)

        class Client:
            async def write_gatt_char(client, characteristic, chunk, response=True):
                session._receive(None, reply[:8])
                session._receive(None, reply[8:])

        session.client = Client()
        return session

    async def test_encrypted_request_needs_authenticated_response(self):
        session = self.make_session(validated(PACKET).raw)
        session.key = KEY
        message = await session.request(8, options([48]), encrypted=True)
        self.assertEqual(message.body, PAYLOAD[9:])
        self.assertFalse(session.pending)

    async def test_plain_reply_cannot_satisfy_encrypted_request(self):
        session = self.make_session(encode_frame(1, PAYLOAD))
        session.key = KEY
        with self.assertRaisesRegex(Exception, "encryption does not match"):
            await session.request(8, encrypted=True)

    async def test_camera_500_is_not_success(self):
        payload = (500).to_bytes(2, "little") + PAYLOAD[2:]
        session = self.make_session(encode_frame(1, payload))
        with self.assertRaisesRegex(Exception, "500 to command 8"):
            await session.request(8)


if __name__ == "__main__":
    unittest.main(verbosity=2)
