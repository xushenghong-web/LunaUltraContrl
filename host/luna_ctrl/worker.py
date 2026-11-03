"""Qt bridge: runs the asyncio camera session in a background thread and
forwards its events to the UI thread via signals; control calls go back the
other way through run_coroutine_threadsafe.
"""

from __future__ import annotations

import asyncio
import json
import threading
from pathlib import Path

from PySide6.QtCore import QObject, Signal

from .camera import CameraSession

PROJECT_ROOT = Path(__file__).resolve().parents[2]
CREDENTIALS = PROJECT_ROOT / ".local" / "wifi_credentials.json"
IDENTITY = PROJECT_ROOT / ".local" / "identity.json"


class CameraWorker(QObject):
    linkChanged = Signal(bool, str)     # connected, message
    statusChanged = Signal(object)      # {"state", "seconds", "recording"}
    infoChanged = Signal(str)           # "model  firmware"
    logLine = Signal(str)

    def __init__(self):
        super().__init__()
        self._session: CameraSession | None = None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._thread: threading.Thread | None = None

    # -- lifecycle ---------------------------------------------------------

    def start(self):
        self._thread = threading.Thread(target=self._run_loop, daemon=True)
        self._thread.start()

    def _run_loop(self):
        self._loop = asyncio.new_event_loop()
        asyncio.set_event_loop(self._loop)
        try:
            self._loop.run_until_complete(self._main())
        finally:
            self._loop.close()

    async def _main(self):
        try:
            credentials = json.loads(CREDENTIALS.read_text(encoding="utf-8"))
            identity = json.loads(IDENTITY.read_text(encoding="utf-8"))["authorization_id"]
        except (OSError, ValueError, KeyError) as error:
            self.logLine.emit(f"缺少本地凭据/身份（{error}）。"
                              "先运行一次：python -m luna_ble_test --authorize --yes")
            return
        session = CameraSession(
            credentials["ssid"], credentials["password"], identity,
            log=self.logLine.emit,
            on_link=self.linkChanged.emit,
            on_status=self.statusChanged.emit,
            on_info=self.infoChanged.emit)
        self._session = session
        try:
            await session.run()
        finally:
            self._session = None

    def shutdown(self):
        session = self._session
        if session is not None and self._loop is not None and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(self._graceful_stop(session), self._loop)

    async def _graceful_stop(self, session: CameraSession):
        session.stop()
        await asyncio.sleep(0.2)

    # -- control surface ----------------------------------------------------

    def _dispatch(self, label, method, quiet=False):
        session = self._session
        if session is None or self._loop is None:
            return
        future = asyncio.run_coroutine_threadsafe(method(session), self._loop)

        def done(future):
            try:
                future.result()
                if not quiet:
                    self.logLine.emit(f"{label} ✓")
            except Exception as error:
                self.logLine.emit(f"{label} ✗ {type(error).__name__}: {error}")

        future.add_done_callback(done)

    def photo(self):
        self._dispatch("拍照", lambda s: s.photo())

    def record_start(self):
        self._dispatch("开始录像", lambda s: s.record_start())

    def record_stop(self):
        self._dispatch("停止录像", lambda s: s.record_stop())

    def recenter(self):
        self._dispatch("云台回中", lambda s: s.recenter())

    def move(self, up_down: int, left_right: int):
        session = self._session
        if session is not None and self._loop is not None:
            self._loop.call_soon_threadsafe(session.move, up_down, left_right)
