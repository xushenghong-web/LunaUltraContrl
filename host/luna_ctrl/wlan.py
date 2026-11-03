"""Windows WLAN helpers for joining the camera AP via netsh (no extra deps).

The camera profile (WPA2PSK/AES) is added once per SSID and kept, so later
reconnects are fast. Join success is judged by reaching 192.168.42.1:6666,
mirroring the official apps' "has an address on the camera subnet" rule.
All functions are blocking; call through asyncio.to_thread.
"""

from __future__ import annotations

import socket
import subprocess
import tempfile
import time
from pathlib import Path

CAMERA_HOST = "192.168.42.1"
CAMERA_PORT = 6666

PROFILE_TEMPLATE = """<?xml version="1.0"?>
<WLANProfile xmlns="http://www.microsoft.com/networking/WLAN/profile/v1">
  <name>{ssid}</name>
  <SSIDConfig><SSID><name>{ssid}</name></SSID></SSIDConfig>
  <connectionType>ESS</connectionType>
  <connectionMode>manual</connectionMode>
  <MSM><security><authEncryption>
    <authentication>WPA2PSK</authentication><encryption>AES</encryption><useOneX>false</useOneX>
  </authEncryption>
  <sharedKey><keyType>passPhrase</keyType><protected>false</protected>
    <keyMaterial>{password}</keyMaterial></sharedKey>
  </security></MSM>
</WLANProfile>
"""


def _netsh(*args: str) -> str:
    result = subprocess.run(["netsh", *args], capture_output=True, text=True,
                            timeout=25, shell=False)
    return result.stdout + result.stderr


def add_profile(ssid: str, password: str) -> None:
    """Add (or refresh) the WPA2 profile for the camera SSID."""
    with tempfile.NamedTemporaryFile("w", suffix=".xml", delete=False,
                                     encoding="utf-8") as file:
        file.write(PROFILE_TEMPLATE.format(ssid=ssid, password=password))
        path = file.name
    try:
        _netsh("wlan", "add", "profile", f"filename={path}", "user=all")
    finally:
        Path(path).unlink(missing_ok=True)


def ssid_visible(ssid: str) -> bool:
    """True if the SSID appears in the current network scan (token 'SSID' is
    locale-independent in netsh output)."""
    return ssid in _netsh("wlan", "show", "networks")


def probe_camera(timeout: float = 3.0) -> bool:
    """True if 192.168.42.1:6666 accepts a TCP connection right now."""
    try:
        with socket.create_connection((CAMERA_HOST, CAMERA_PORT), timeout=timeout):
            return True
    except OSError:
        return False


def connect_profile(ssid: str) -> None:
    _netsh("wlan", "connect", f"name={ssid}")


def ensure_camera_wifi(ssid: str, password: str, log=print,
                       wait_s: float = 40.0) -> bool:
    """Make sure the camera AP is joined and its control port reachable.

    When the SSID is not on air, the BLE bootstrap (ble_wake) is run once to
    power the camera Wi-Fi up. Returns True when probe_camera() succeeds.
    """
    if probe_camera():
        return True
    log(f"相机网络不可达，尝试加入 AP：{ssid}")
    add_profile(ssid, password)
    deadline = time.monotonic() + wait_s
    attempted_wake = False
    while time.monotonic() < deadline:
        if not ssid_visible(ssid):
            if not attempted_wake:
                attempted_wake = True
                log("SSID 不在广播中，走 BLE 引导唤醒相机 Wi-Fi…")
                import asyncio

                import luna_ctrl.ble_wake as ble_wake

                if not asyncio.run(ble_wake.wake_wifi(log=log)):
                    log("未发现相机 BLE 广播；确认相机已开机、官方 app 已关闭")
                    time.sleep(3)
                    continue
            time.sleep(2)
            continue
        connect_profile(ssid)
        if probe_camera(timeout=4):
            log("相机 AP 已连接")
            return True
        time.sleep(3)
    return probe_camera()
