"""UCD2 framing: word-fed checksum, frame encoding, stream reassembly, message
header pack/unpack, and the scheme-3 encrypted envelope.

Adapted from OpenInstaCine tools/ucd2.py and tools/luna_wire.py (Apache-2.0),
https://github.com/erik-sutton95/OpenInstaCine — byte layout per the local
protocol notes: protocol/ucd2-frame.md.
"""

from __future__ import annotations

import os
import struct
from dataclasses import dataclass

MAGIC = b"UCD2"
VERSION = 1
HEADER_PLAIN = 12
HEADER_SCHEME3 = 43
TYPE_MESSAGE = 4
EXT_SCHEME3 = bytes.fromhex("401d03")

# Message codes used by the BLE bootstrap (enums/luna_message_codes.json).
CMD_GET_OPTIONS = 8
CMD_CHECK_AUTHORIZATION = 39
CMD_REQUEST_AUTHORIZATION = 86
CMD_ENCRYPT_CAPABILITY_QUERY = 240
CMD_ENCRYPT_KEY_EXCHANGE = 241
REPLY_OK = 200
REPLY_REJECTED = 500
NOTIFY_AUTHORIZATION_RESULT = 8209
NOTIFY_CHECK_AUTHORIZATION_RESULT = 8228


def _build_table() -> tuple[int, ...]:
    table = []
    for byte in range(256):
        value = byte << 24
        for _ in range(8):
            value = ((value << 1) ^ (0x04C11DB7 if value & 0x80000000 else 0)) & 0xFFFFFFFF
        table.append(value)
    return tuple(table)


_CHECKSUM_TABLE = _build_table()


def checksum(data: bytes) -> int:
    """UCD2 word-fed checksum: four byte-table rounds per input byte, not CRC-32."""
    value = 0xFFFFFFFF
    table = _CHECKSUM_TABLE
    for byte in data:
        value ^= byte
        for _ in range(4):
            value = ((value << 8) & 0xFFFFFFFF) ^ table[value >> 24]
    return value


@dataclass(frozen=True)
class Message:
    """One decoded type-4 message: 9-byte inner header plus protobuf body."""

    code: int
    content_type: int
    identifier: int
    identifier_flags: int
    reserved: bytes
    body: bytes


@dataclass(frozen=True)
class Frame:
    """One checksum-valid frame; payload may be plaintext or ciphertext."""

    raw: bytes

    @property
    def frame_type(self) -> int:
        return self.raw[6]

    @property
    def sequence(self) -> int:
        return self.raw[7]

    @property
    def header_length(self) -> int:
        return self.raw[5]

    @property
    def payload(self) -> bytes:
        return self.raw[self.header_length:-4]

    @property
    def scheme3_encrypted(self) -> bool:
        return self.header_length == HEADER_SCHEME3 and self.raw[12:15] == EXT_SCHEME3

    def plain_message(self) -> Message | None:
        if self.frame_type != TYPE_MESSAGE or self.header_length != HEADER_PLAIN:
            return None
        data = self.payload
        if len(data) < 9:
            raise ValueError("Plain MESSAGE is shorter than its nine-byte inner header.")
        tagged_id = int.from_bytes(data[3:7], "little")
        return Message(int.from_bytes(data[:2], "little"), data[2],
                       tagged_id & 0x3FFFFFFF, tagged_id & 0xC0000000,
                       data[7:9], data[9:])


def encode_frame(sequence: int, payload: bytes, key: bytes | None = None) -> bytes:
    """Build one frame; with a key, wrap the payload in a scheme-3 envelope.

    Wire layout of the envelope extension: "401d03" + nonce(12) + tag(16),
    ciphertext follows; AES-GCM AAD is the 12-byte outer header carrying the
    plaintext length.
    """
    if key is not None and len(key) != 16:
        raise ValueError("Scheme 3 requires a 128-bit key")
    header = MAGIC + bytes([VERSION, HEADER_SCHEME3 if key is not None else HEADER_PLAIN,
                            TYPE_MESSAGE, sequence])
    header += struct.pack("<I", len(payload))
    if key is None:
        packet = header + payload
    else:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        nonce = os.urandom(12)
        sealed = AESGCM(key).encrypt(nonce, payload, header)
        packet = header + EXT_SCHEME3 + nonce + sealed[-16:] + sealed[:-16]
    return packet + checksum(packet).to_bytes(4, "little")


def decode_message(frame: Frame, key: bytes | None = None) -> Message | None:
    """Decode a checksum-validated Frame supplied by Reassembler.

    Returns None for non-message frames (for example the type-5 greeting).
    """
    if frame.frame_type != TYPE_MESSAGE:
        return None
    if frame.header_length == HEADER_PLAIN:
        return frame.plain_message()
    if not frame.scheme3_encrypted:
        raise ValueError("Unknown UCD2 header extension")
    if key is None or len(key) != 16:
        raise ValueError("No negotiated scheme-3 key")
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    payload = AESGCM(key).decrypt(frame.raw[15:27], frame.payload + frame.raw[27:43],
                                  frame.raw[:12])
    if len(payload) < 9:
        raise ValueError("Short encrypted message")
    tagged_id = int.from_bytes(payload[3:7], "little")
    return Message(int.from_bytes(payload[:2], "little"), payload[2],
                   tagged_id & 0x3FFFFFFF, tagged_id & 0xC0000000,
                   payload[7:9], payload[9:])


def pack_request(code: int, identifier: int, body: bytes = b"") -> bytes:
    """Type-4 payload: 9-byte message header (content type 2 = protobuf)."""
    return struct.pack("<HBIH", code, 2, identifier | 0x80000000, 0) + body


class Reassembler:
    """Reassemble one ordered directional stream; reset per connection."""

    def __init__(self, max_frame_size: int = 1024 * 1024):
        if max_frame_size < 16:
            raise ValueError("Frame size limit must allow the minimum UCD2 frame.")
        self.max_frame_size = max_frame_size
        self.pending = bytearray()
        self.rejected_headers = 0
        self.bad_checksums = 0
        self.discarded_bytes = 0

    def _discard(self, count: int):
        del self.pending[:count]
        self.discarded_bytes += count

    def feed(self, chunk: bytes) -> list[Frame]:
        self.pending.extend(chunk)
        frames = []
        while len(self.pending) >= 4:
            start = self.pending.find(MAGIC)
            if start < 0:
                self._discard(len(self.pending) - 3)
                break
            if start:
                self._discard(start)
            if len(self.pending) < 12:
                break
            header_length = self.pending[5]
            payload_length = struct.unpack_from("<I", self.pending, 8)[0]
            total = header_length + payload_length + 4
            if self.pending[4] != VERSION or header_length < HEADER_PLAIN \
                    or total > self.max_frame_size:
                self.rejected_headers += 1
                self._discard(1)
                continue
            if len(self.pending) < total:
                break
            raw = bytes(self.pending[:total])
            if checksum(raw[:-4]) != int.from_bytes(raw[-4:], "little"):
                self.bad_checksums += 1
                self._discard(1)
                continue
            frames.append(Frame(raw))
            del self.pending[:total]
        return frames
