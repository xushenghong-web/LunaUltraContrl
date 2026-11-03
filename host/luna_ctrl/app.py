"""PySide6 control window: capture buttons, gimbal D-pad, status and log."""

from __future__ import annotations

from PySide6.QtCore import Qt, QTimer
from PySide6.QtWidgets import (QGridLayout, QGroupBox, QHBoxLayout, QLabel,
                               QPlainTextEdit, QPushButton, QSlider, QVBoxLayout,
                               QWidget)

from .worker import CameraWorker

MOVE_INTERVAL_MS = 100  # MOVE_STREAM_HZ
QSS = """
QWidget { background: #1e1f24; color: #d8dae0; font-size: 13px; }
QGroupBox { border: 1px solid #34363e; border-radius: 8px; margin-top: 10px;
            padding: 12px 8px 8px 8px; font-weight: bold; }
QGroupBox::title { subcontrol-origin: margin; left: 12px; padding: 0 4px; }
QPushButton { background: #2d2f36; border: 1px solid #3d4048; border-radius: 6px;
              padding: 9px 14px; }
QPushButton:hover { background: #35383f; }
QPushButton:pressed { background: #454952; }
QPushButton:disabled { color: #6a6d75; background: #26282e; }
QPushButton#record.recording { background: #5a1f24; border-color: #ef5350;
                               color: #ff8a80; font-weight: bold; }
QPlainTextEdit { background: #17181c; border: 1px solid #2c2e35; }
QSlider::groove:horizontal { height: 5px; background: #34363e; border-radius: 2px; }
QSlider::handle:horizontal { width: 14px; background: #7fb3ff; margin: -5px 0;
                             border-radius: 7px; }
"""


def seconds_text(seconds: int) -> str:
    return f"{seconds // 60:02d}:{seconds % 60:02d}"


class MainWindow(QWidget):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("Luna Ultra 控制台")
        self.resize(560, 480)
        self._held: set[str] = set()
        self._recording = False
        self._connected = False
        self._speed = 45

        self.worker = CameraWorker()

        root = QVBoxLayout(self)
        root.addWidget(self._build_header())

        body = QHBoxLayout()
        body.addWidget(self._build_capture_group(), 1)
        body.addWidget(self._build_gimbal_group(), 1)
        root.addLayout(body)

        self.log = QPlainTextEdit()
        self.log.setReadOnly(True)
        self.log.setMaximumBlockCount(400)
        root.addWidget(self.log, 1)

        self.worker.linkChanged.connect(self._on_link)
        self.worker.statusChanged.connect(self._on_status)
        self.worker.infoChanged.connect(self._on_info)
        self.worker.logLine.connect(self.log.appendPlainText)

        self._move_timer = QTimer(self)
        self._move_timer.setInterval(MOVE_INTERVAL_MS)
        self._move_timer.timeout.connect(self._stream_move)

        self.worker.start()

    # -- UI construction -----------------------------------------------------

    def _build_header(self) -> QWidget:
        bar = QWidget()
        layout = QHBoxLayout(bar)
        layout.setContentsMargins(0, 0, 0, 4)
        self.link_label = QLabel("● 未连接")
        self.link_label.setStyleSheet("color: #ef5350; font-size: 15px; font-weight: bold;")
        self.info_label = QLabel("")
        self.info_label.setStyleSheet("color: #9aa0aa;")
        layout.addWidget(self.link_label)
        layout.addSpacing(12)
        layout.addWidget(self.info_label, 1)
        self.status_label = QLabel("状态：—")
        self.status_label.setStyleSheet("font-size: 14px;")
        layout.addWidget(self.status_label)
        return bar

    def _build_capture_group(self) -> QWidget:
        group = QGroupBox("拍摄")
        layout = QVBoxLayout(group)
        self.photo_btn = QPushButton("◉ 拍照")
        self.photo_btn.clicked.connect(self.worker.photo)
        layout.addWidget(self.photo_btn)
        self.record_btn = QPushButton("● 开始录像")
        self.record_btn.setObjectName("record")
        self.record_btn.clicked.connect(self._toggle_record)
        layout.addWidget(self.record_btn)
        layout.addStretch()
        return group

    def _build_gimbal_group(self) -> QWidget:
        group = QGroupBox("云台")
        layout = QVBoxLayout(group)
        grid = QGridLayout()
        grid.setSpacing(6)
        pad: dict[str, tuple[int, int]] = {
            "up": (0, 1), "left": (1, 0), "recenter": (1, 1), "right": (1, 2), "down": (2, 1)}
        labels = {"up": "↑", "down": "↓", "left": "←", "right": "→", "recenter": "回中"}
        self._pad_buttons = {}
        for name, (row, col) in pad.items():
            button = QPushButton(labels[name])
            button.setMinimumSize(52, 40)
            if name == "recenter":
                button.clicked.connect(self.worker.recenter)
            else:
                button.pressed.connect(lambda n=name: self._hold(n, True))
                button.released.connect(lambda n=name: self._hold(n, False))
            grid.addWidget(button, row, col)
            self._pad_buttons[name] = button
        layout.addLayout(grid)

        speed_row = QHBoxLayout()
        speed_row.addWidget(QLabel("灵敏度"))
        self.speed_slider = QSlider(Qt.Horizontal)
        self.speed_slider.setRange(10, 99)
        self.speed_slider.setValue(self._speed)
        self.speed_slider.valueChanged.connect(
            lambda value: setattr(self, "_speed", value))
        self.speed_value = QLabel(str(self._speed))
        self.speed_slider.valueChanged.connect(self.speed_value.setNum)
        speed_row.addWidget(self.speed_slider, 1)
        speed_row.addWidget(self.speed_value)
        layout.addLayout(speed_row)
        return group

    # -- slots ---------------------------------------------------------------

    def _on_link(self, ok: bool, message: str):
        self._connected = ok
        color, state = ("#4caf50", "已连接") if ok else ("#ef5350", "未连接")
        self.link_label.setText(f"● {state}　{message if ok else ''}" if ok
                                else f"● {state}（{message}）")
        self.link_label.setStyleSheet(
            f"color: {color}; font-size: 15px; font-weight: bold;")
        if not ok:
            self.info_label.setText("")
            self.status_label.setText("状态：—")
            self._set_recording(False)
        for button in (self.photo_btn, self.record_btn, self._pad_buttons["recenter"]):
            button.setEnabled(ok)

    def _on_info(self, text: str):
        self.info_label.setText(text)

    def _on_status(self, status: dict):
        self._set_recording(bool(status["recording"]))
        state_text = f"● 录制中 {seconds_text(status['seconds'])}" if status["recording"] \
            else "待机"
        self.status_label.setText(f"状态：{state_text}")

    def _set_recording(self, recording: bool):
        if self._recording == recording:
            return
        self._recording = recording
        self.record_btn.setText("■ 停止录像" if recording else "● 开始录像")
        self.record_btn.setProperty("class", "recording" if recording else "")
        self.record_btn.style().unpolish(self.record_btn)
        self.record_btn.style().polish(self.record_btn)

    def _toggle_record(self):
        if not self._connected:
            return
        (self.worker.record_stop if self._recording else self.worker.record_start)()

    # -- gimbal hold-to-move ---------------------------------------------------

    def _hold(self, name: str, held: bool):
        if held:
            self._held.add(name)
        else:
            self._held.discard(name)
        if self._held:
            if not self._move_timer.isActive():
                self._move_timer.start()
                self._stream_move()  # immediate first pulse
        else:
            self._move_timer.stop()
            self.worker.move(0, 0)

    def _stream_move(self):
        vertical = (self._speed if "up" in self._held else 0) \
            + (-self._speed if "down" in self._held else 0)
        horizontal = (self._speed if "right" in self._held else 0) \
            + (-self._speed if "left" in self._held else 0)
        self.worker.move(vertical, horizontal)

    def closeEvent(self, event):
        self._move_timer.stop()
        self.worker.move(0, 0)
        self.worker.shutdown()
        super().closeEvent(event)
