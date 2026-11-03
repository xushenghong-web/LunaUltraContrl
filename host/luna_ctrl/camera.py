"""Camera control session over TCP 6666 (UCD2, all-plain messages).

Session spine per protocol/ucd2-transport.md: preface -> type-5 greeting ->
heartbeats (2 s) -> device info (cmd 8) -> authorization (cmd 39, the same
saved UUID as BLE) -> gimbal wake (cmd 118 {1:5}) -> capture-status poll
(cmd 15). Command bodies follow the hardware-verified Monitor/OpenInstaCine
encodings. The run() loop reconnects automatically until stopped.
"""

from __future__ import annotations

import asyncio
import contextlib
import socket
import struct

from luna_ble_test import proto, ucd2
from luna_ble_test.proto import blob, integer, one, options
from luna_ble_test.ucd2 import Reassembler, checksum, encode_frame

from .wlan import ensure_camera_wifi

HOST = "192.168.42.1"
PORT = 6666
PREFIX = bytes.fromhex("11000000060000affaaffaaffaaffaaffa")

CMD_GET_INFO = 8
CMD_CHECK_AUTH = 39
CMD_GET_STATUS = 15
CMD_FILE_STATE = 118
CMD_GIMBAL = 226
NOTIFY_CAPTURE = 8208

REC_START_BODY = b"\x08\x01"          # cmd 4, field 1 = 1
REC_STOP_BODY = b"\x10\x01"           # cmd 5, field 2 = 1
WAKE_GIMBAL_BODY = integer(1, 5)      # cmd 118 {1:5}, shooting view
RECENTER_BODY = integer(1, 2)         # cmd 226 action 2

GREETING_TIMEOUT_S = 8
REQUEST_TIMEOUT_S = 8
HEARTBEAT_INTERVAL_S = 2.0
MOVE_STREAM_HZ = 10
SPEED_LIMIT = 99  # sint32, hardware-verified range


def heartbeat_packet(sequence: int) -> bytes:
    """Empty type-5 frame."""
    packet = b"UCD2" + bytes([1, 12, 5, sequence]) + b"\x00" * 4
    return packet + checksum(packet).to_bytes(4, "little")


def zigzag32(value: int) -> int:
    if not -0x80000000 <= value <= 0x7FFFFFFF:
        raise ValueError("Expected signed 32-bit value")
    return ((value << 1) ^ (value >> 31)) & 0xFFFFFFFF


def clamp_speed(value: int) -> int:
    return max(-SPEED_LIMIT, min(SPEED_LIMIT, value))


def gimbal_move_body(up_down: int, left_right: int) -> bytes:
    """cmd 226 action 1: field 1 = sint32 vertical, field 2 = sint32 horizontal."""
    remote = b""
    if up_down:
        remote += integer(1, zigzag32(clamp_speed(up_down)))
    if left_right:
        remote += integer(2, zigzag32(clamp_speed(left_right)))
    return integer(1, 1) + blob(2, remote)


def parse_capture_status(body: bytes) -> dict | None:
    """cmd 15 reply / 8208 notification: field 1 = nested {1: state, 2: seconds}.

    State 0 and 8 are idle; anything else means recording (Monitor's rule).
    """
    nested = one(body, 1)
    if not isinstance(nested, bytes):
        return None
    state = one(nested, 1, 0)
    seconds = one(nested, 2, 0)
    return {"state": state, "seconds": seconds, "recording": state not in (0, 8)}


class CameraSession:
    """One long-lived control session with auto-reconnect; runs in one loop."""

    def __init__(self, ssid: str, password: str, identity: str,
                 log=print, on_link=None, on_status=None, on_info=None):
        self.ssid = ssid
        self.password = password
        self.identity = identity
        self._log = log
        self._on_link = on_link or (lambda ok, msg: None)
        self._on_status = on_status or (lambda status: None)
        self._on_info = on_info or (lambda text: None)
        self.connected = False
        self.model = ""
        self.firmware = ""
        self._stop = asyncio.Event()
        self._writer: asyncio.StreamWriter | None = None
        self._parser = Reassembler()
        self._pending: dict[int, asyncio.Future] = {}
        self._message_id = 0
        self._sequence = 0
        self._failure: Exception | None = None
        self._greeting = asyncio.Event()
        self._tasks: list[asyncio.Task] = []

    # -- lifecycle ---------------------------------------------------------

    def _set_link(self, ok: bool, message: str):
        self._on_link(ok, message)

    def stop(self):
        self._stop.set()
        self._fail(ConnectionError("closed by user"))

    async def run(self):
        """Reconnect loop; returns once stop() is called."""
        backoff = 3.0
        while not self._stop.is_set():
            try:
                await self._session_once()
                backoff = 3.0
            except asyncio.CancelledError:
                raise
            except Exception as error:
                self._log(f"会话中断：{type(error).__name__}: {error}")
            self._set_link(False, "重连中…")
            await self._teardown()
            try:
                await asyncio.wait_for(self._stop.wait(), backoff)
                return
            except TimeoutError:
                pass
            backoff = min(backoff + 2.0, 15.0)

    async def _session_once(self):
        self._set_link(False, "检查相机网络…")
        joined = await asyncio.to_thread(
            ensure_camera_wifi, self.ssid, self.password, self._log)
        if not joined:
            raise ConnectionError("无法加入相机 Wi-Fi（相机是否开机？官方 app 是否已关闭？）")

        self._set_link(False, "TCP 连接…")
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(HOST, PORT), 6)
        sock = writer.get_extra_info("socket")
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self._writer = writer

        await self._send_raw(PREFIX)
        receive = asyncio.create_task(self._receive_loop(reader))
        self._tasks.append(receive)
        try:
            await asyncio.wait_for(self._greeting.wait(), GREETING_TIMEOUT_S)
            if self._failure:
                raise self._failure
            heart = asyncio.create_task(self._beat_loop())
            self._tasks.append(heart)

            info = one((await self._request(CMD_GET_INFO, options([48, 30]))), 2)
            self.model = (one(info, 48, b"") or b"").decode(errors="replace")
            self.firmware = (one(info, 30, b"") or b"").decode(errors="replace")
            if "Luna Ultra" not in self.model:
                raise ConnectionError(f"型号不符：{self.model!r}")
            encoded = self.identity.encode()
            auth = await self._request(
                ucd2.CMD_CHECK_AUTHORIZATION,
                blob(1, encoded) + integer(2, 1) + blob(3, encoded))
            status = one(auth, 1, 0)
            if status != 0:
                raise ConnectionError(
                    f"TCP 授权未通过（status {status}）；先用 luna_ble_test 完成 BLE 授权")
            await self._request(CMD_FILE_STATE, WAKE_GIMBAL_BODY)  # wake the gimbal

            self.connected = True
            self._set_link(True, f"{self.model}  {self.firmware}")
            await self._poll_status_loop()
        finally:
            await self._teardown()

    async def _teardown(self):
        self.connected = False
        self._failure = None
        self._greeting.clear()
        self._parser = Reassembler()
        for task in self._tasks:
            task.cancel()
        await asyncio.gather(*self._tasks, return_exceptions=True)
        self._tasks.clear()
        for future in self._pending.values():
            if not future.done():
                future.set_exception(ConnectionError("session closed"))
        self._pending.clear()
        if self._writer is not None:
            self._writer.close()
            with contextlib.suppress(Exception):
                await asyncio.wait_for(self._writer.wait_closed(), 3)
            self._writer = None

    # -- wire --------------------------------------------------------------

    def _fail(self, error: Exception):
        if self._failure is None:
            self._failure = error
        self._greeting.set()  # unblock startup so EOF is not a greeting timeout
        for future in self._pending.values():
            if not future.done():
                future.set_exception(error)
        self._pending.clear()

    def _next_sequence(self) -> int:
        self._sequence = (self._sequence + 1) & 255
        return self._sequence

    async def _send_raw(self, packet: bytes):
        if self._writer is None:
            raise ConnectionError("socket closed")
        self._writer.write(packet)
        await asyncio.wait_for(self._writer.drain(), 8)

    def _send_only(self, code: int, body: bytes = b""):
        """Fire-and-forget message (MOVE streaming; heartbeats)."""
        self._message_id += 1
        payload = struct.pack("<HBIH", code, 2, self._message_id | 0x80000000, 0) + body
        packet = encode_frame(self._next_sequence(), payload)
        task = asyncio.create_task(self._send_raw(packet))

        def _swallow(future):
            with contextlib.suppress(Exception):
                future.result()

        task.add_done_callback(_swallow)
        return task

    async def _request(self, code: int, body: bytes = b"") -> bytes:
        self._message_id += 1
        identifier = self._message_id
        payload = struct.pack("<HBIH", code, 2, identifier | 0x80000000, 0) + body
        future: asyncio.Future = asyncio.get_running_loop().create_future()
        self._pending[identifier] = future
        try:
            await self._send_raw(encode_frame(self._next_sequence(), payload))
            reply = await asyncio.wait_for(future, REQUEST_TIMEOUT_S)
            if reply.code != ucd2.REPLY_OK:
                raise RuntimeError(f"相机拒绝命令 {code}（code {reply.code}）")
            return reply.body
        finally:
            self._pending.pop(identifier, None)
            if future.done() and not future.cancelled():
                future.exception()
            elif not future.done():
                future.cancel()

    async def _receive_loop(self, reader: asyncio.StreamReader):
        try:
            while data := await reader.read(65536):
                for frame in self._parser.feed(data):
                    if frame.frame_type == 5:
                        self._greeting.set()
                    elif frame.frame_type == 4:
                        message = frame.plain_message()
                        if message is None:
                            continue
                        waiting = self._pending.get(message.identifier)
                        if waiting is not None and \
                                message.code in (ucd2.REPLY_OK, ucd2.REPLY_REJECTED) \
                                and not waiting.done():
                            waiting.set_result(message)
                        elif message.code == NOTIFY_CAPTURE:
                            status = parse_capture_status(message.body)
                            if status:
                                self._on_status(status)
            raise ConnectionError("相机关闭了 TCP 连接")
        except Exception as error:
            self._fail(error)

    async def _beat_loop(self):
        try:
            while True:
                await self._send_raw(heartbeat_packet(self._next_sequence()))
                await asyncio.sleep(HEARTBEAT_INTERVAL_S)
        except Exception as error:
            self._fail(error)

    async def _poll_status_loop(self):
        """Runs while connected; every heartbeat period, refresh capture status."""
        while self.connected and not self._stop.is_set():
            if self._failure:
                raise self._failure
            try:
                status = parse_capture_status(await self._request(CMD_GET_STATUS))
                if status:
                    self._on_status(status)
            except RuntimeError as error:  # camera rejected one poll; keep going
                self._log(f"状态轮询被拒：{error}")
            except asyncio.TimeoutError:
                self._log("状态轮询超时")
            await asyncio.sleep(HEARTBEAT_INTERVAL_S)

    # -- control surface (called once connected) ----------------------------

    def _require_connected(self):
        if not self.connected:
            raise ConnectionError("未连接")

    async def photo(self):
        self._require_connected()
        await self._request(3, b"")

    async def record_start(self):
        self._require_connected()
        await self._request(4, REC_START_BODY)
        status = parse_capture_status(await self._request(CMD_GET_STATUS))
        if status:
            self._on_status(status)

    async def record_stop(self):
        self._require_connected()
        await self._request(5, REC_STOP_BODY)
        status = parse_capture_status(await self._request(CMD_GET_STATUS))
        if status:
            self._on_status(status)

    async def recenter(self):
        self._require_connected()
        await self._request(CMD_GIMBAL, RECENTER_BODY)

    def move(self, up_down: int, left_right: int):
        """Stream a stick MOVE; fire-and-forget, safe while connected only."""
        if not self.connected:
            return
        self._send_only(CMD_GIMBAL, gimbal_move_body(up_down, left_right))
