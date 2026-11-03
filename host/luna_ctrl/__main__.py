"""Entry: `python -m luna_ctrl` opens the control window and auto-connects;
`python -m luna_ctrl --smoke` runs a headless connect + photo + status check.
"""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import json
import sys
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[2]
CREDENTIALS = PROJECT_ROOT / ".local" / "wifi_credentials.json"
IDENTITY = PROJECT_ROOT / ".local" / "identity.json"


def load_local() -> tuple[str, str, str]:
    credentials = json.loads(CREDENTIALS.read_text(encoding="utf-8"))
    identity = json.loads(IDENTITY.read_text(encoding="utf-8"))["authorization_id"]
    return credentials["ssid"], credentials["password"], identity


async def smoke() -> int:
    """Headless end-to-end: join Wi-Fi, open session, wake gimbal, take a
    photo, poll status twice, disconnect. Exit 0 on success."""
    from .camera import CameraSession, parse_capture_status

    ssid, password, identity = load_local()
    done = asyncio.Event()

    def on_link(ok, message):
        print(("已连接 " if ok else "未连接 ") + message, flush=True)
        if ok:
            done.set()

    session = CameraSession(ssid, password, identity, log=print,
                            on_link=on_link,
                            on_status=lambda s: print(
                                f"状态: {'录制中' if s['recording'] else '待机'} "
                                f"{s['seconds']}s", flush=True),
                            on_info=lambda t: print("相机:", t, flush=True))
    runner = asyncio.create_task(session.run())
    try:
        await asyncio.wait_for(done.wait(), 120)
        await asyncio.sleep(0.5)
        print("拍照…", flush=True)
        await session.photo()
        print("拍照命令已被相机接受", flush=True)
        await asyncio.sleep(2.5)
        return 0
    except TimeoutError:
        print("FAIL: 120s 内未能建立会话", flush=True)
        return 1
    except Exception as error:
        print(f"FAIL: {type(error).__name__}: {error}", flush=True)
        return 1
    finally:
        session.stop()
        with contextlib.suppress(Exception):
            await asyncio.wait_for(runner, 5)


def gui() -> int:
    from PySide6.QtWidgets import QApplication

    from .app import MainWindow, QSS

    app = QApplication(sys.argv)
    app.setStyleSheet(QSS)
    window = MainWindow()
    window.show()
    return app.exec()


def main() -> int:
    parser = argparse.ArgumentParser(prog="luna_ctrl", description=__doc__)
    parser.add_argument("--smoke", action="store_true",
                        help="无界面跑一遍：连接 → 拍照 → 状态 → 断开")
    args = parser.parse_args()
    if args.smoke:
        return asyncio.run(smoke())
    return gui()


if __name__ == "__main__":
    raise SystemExit(main())
