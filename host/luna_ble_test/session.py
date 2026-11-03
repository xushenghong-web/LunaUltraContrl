"""BLE GATT session over UCD2: notification pump, correlated request/reply,
approval queue, and raw wire logging.

Adapted from OpenInstaCine tools/luna_ble.py (Apache-2.0); GATT layout per
protocol/ble.md: write BE81 with response, subscribe BE82, chunk writes at
206 bytes (conservative, source-backed).
"""

from __future__ import annotations

import asyncio
import json
import os
import time
from pathlib import Path

from bleak import BleakClient

from . import ucd2
from .ucd2 import Reassembler, encode_frame, decode_message

SERVICE_UUID = "0000be80-0000-1000-8000-00805f9b34fb"
WRITE_UUID = "0000be81-0000-1000-8000-00805f9b34fb"
NOTIFY_UUID = "0000be82-0000-1000-8000-00805f9b34fb"

WRITE_CHUNK = 206
WRITE_TIMEOUT_S = 10
REPLY_TIMEOUT_S = 15
GREETING_TIMEOUT_S = 5
APPROVAL_TIMEOUT_S = 120

APPROVAL_CODES = (ucd2.NOTIFY_AUTHORIZATION_RESULT, ucd2.NOTIFY_CHECK_AUTHORIZATION_RESULT)


class SessionError(RuntimeError):
    pass


class GattSession:
    """One BLE connection's UCD2 message exchange. One instance per connection."""

    def __init__(self, client: BleakClient, wire_log: Path | None = None):
        self.client = client
        self.parser = Reassembler()
        self.pending: dict[int, tuple[asyncio.Future, bool]] = {}
        self.approvals: asyncio.Queue = asyncio.Queue(maxsize=16)
        self.first_notify = asyncio.Event()
        self.key: bytes | None = None
        self.failure: Exception | None = None
        self.message_id = 0
        self.sequence = 0
        self.received = 0
        self.events: list[dict] = []
        self._wire_log = None
        if wire_log is not None:
            wire_log.parent.mkdir(parents=True, exist_ok=True)
            self._wire_log = wire_log.open("x", encoding="ascii")

    # -- wire logging -----------------------------------------------------

    def _record(self, direction: str, data: bytes):
        if self._wire_log is not None:
            self._wire_log.write(
                json.dumps({"t": time.time(), "dir": direction, "hex": data.hex()}) + "\n")
            self._wire_log.flush()

    def _event(self, direction: str, message, encrypted: bool):
        entry = {"t": time.time(), "dir": direction, "code": message.code,
                 "id": message.identifier, "body_bytes": len(message.body),
                 "encrypted": encrypted}
        self.events.append(entry)
        print(f"    {direction} code={message.code} id={message.identifier} "
              f"body={len(message.body)}B {'ENC' if encrypted else 'plain'}", flush=True)

    def close(self):
        if self._wire_log is not None:
            self._wire_log.close()
            self._wire_log = None

    # -- receive path -----------------------------------------------------

    def _receive(self, _characteristic, data: bytes):
        self.received += 1
        self._record("rx", data)
        self.first_notify.set()
        try:
            for frame in self.parser.feed(data):
                message = decode_message(frame, self.key)
                if message is None:
                    continue  # greeting (type 5) or other non-message frame
                if message.content_type != 2:
                    raise SessionError(f"Unexpected response content type {message.content_type}")
                self._event("RX", message, frame.scheme3_encrypted)
                waiting = self.pending.get(message.identifier)
                if waiting is not None and message.code in (ucd2.REPLY_OK, ucd2.REPLY_REJECTED):
                    future, encrypted = waiting
                    if frame.scheme3_encrypted != encrypted:
                        raise SessionError("Response encryption does not match request")
                    if not future.done():
                        future.set_result(message)
                elif message.code in APPROVAL_CODES:
                    self.approvals.put_nowait(message)
        except Exception as error:  # fail every in-flight request on receive error
            self.failure = error
            for future, _ in self.pending.values():
                if not future.done():
                    future.set_exception(error)

    # -- request path -----------------------------------------------------

    async def request(self, code: int, body: bytes = b"", encrypted: bool = False) \
            -> "ucd2.Message":
        """Send one command and await its correlated reply; raises on code != 200."""
        if self.failure is not None:
            raise self.failure
        if encrypted and self.key is None:
            raise SessionError("No negotiated key")
        self.message_id = self.message_id % 0x3FFFFFFE + 1
        self.sequence = (self.sequence + 1) & 255
        identifier = self.message_id
        payload = ucd2.pack_request(code, identifier, body)
        packet = encode_frame(self.sequence, payload, self.key if encrypted else None)
        future: asyncio.Future = asyncio.get_running_loop().create_future()
        self.pending[identifier] = (future, encrypted)
        self._event("TX", ucd2.Message(code, 2, identifier, 0x80000000, b"", body), encrypted)
        try:
            for offset in range(0, len(packet), WRITE_CHUNK):
                chunk = packet[offset:offset + WRITE_CHUNK]
                self._record("tx", chunk)
                await asyncio.wait_for(
                    self.client.write_gatt_char(WRITE_UUID, chunk, response=True),
                    WRITE_TIMEOUT_S)
            response = await asyncio.wait_for(future, REPLY_TIMEOUT_S)
            if response.code != ucd2.REPLY_OK:
                raise SessionError(f"Camera response {response.code} to command {code}")
            return response
        finally:
            self.pending.pop(identifier, None)
            if future.done() and not future.cancelled():
                future.exception()  # consume if the ATT write failed before the reply
            elif not future.done():
                future.cancel()

    async def wait_greeting(self, timeout: float = GREETING_TIMEOUT_S) -> bool:
        """Wait for the camera's first notification (type-5 greeting)."""
        try:
            await asyncio.wait_for(self.first_notify.wait(), timeout)
            return True
        except asyncio.TimeoutError:
            return False

    async def wait_approval(self, timeout: float = APPROVAL_TIMEOUT_S) -> tuple[int, int]:
        """Await the on-camera approval decision; returns (result, operation)."""
        from .proto import one

        deadline = asyncio.get_running_loop().time() + timeout
        while True:
            remaining = deadline - asyncio.get_running_loop().time()
            if remaining <= 0:
                raise TimeoutError("Camera approval timed out")
            message = await asyncio.wait_for(self.approvals.get(), remaining)
            result, operation = one(message.body, 1, 0), one(message.body, 2, 0)
            if operation not in (0, 1):
                continue  # not an approval decision; keep waiting
            if result != 0:
                raise SessionError(f"Camera authorization failed with result {result}")
            return result, operation
