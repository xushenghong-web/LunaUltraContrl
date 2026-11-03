"""BLE scan for Luna Ultra advertisers: filter by service BE80, list
candidates with name/RSSI, and pick one (unique / --name / interactive).

No system-level pairing is performed — the GATT connect mirrors the official
app, which talks BE81/BE82 directly.
"""

from __future__ import annotations

import asyncio

from bleak import BleakScanner

from .session import SERVICE_UUID

SCAN_TIMEOUT_S = 20


async def scan_candidates(name_filter: str | None = None) -> list[dict]:
    """Scan for devices advertising service BE80; returns sorted candidates."""
    scanner = BleakScanner()
    await scanner.start()
    await asyncio.sleep(SCAN_TIMEOUT_S)
    await scanner.stop()
    seen: dict[str, dict] = {}
    for device, adv in scanner.discovered_devices_and_advertisement_data.values():
        if SERVICE_UUID not in adv.service_uuids:
            continue
        name = adv.local_name or device.name or "(unnamed)"
        if name_filter and name_filter.lower() not in name.lower():
            continue
        item = seen.setdefault(device.address, {"address": device.address, "name": name,
                                                "rssi": adv.rssi})
        if adv.rssi is not None:
            if item["rssi"] is None or adv.rssi > item["rssi"]:
                item["rssi"] = adv.rssi
            if name != "(unnamed)":
                item["name"] = name
    return sorted(seen.values(), key=lambda c: (c["rssi"] is None, -(c["rssi"] or -999)))


def select_candidate(candidates: list[dict], auto: bool = False) -> dict | None:
    """Pick one candidate: the strongest if unique or --yes, else interactive."""
    if not candidates:
        return None
    if len(candidates) == 1 or auto:
        return candidates[0]
    print("  发现多个 BE80 设备：")
    for index, item in enumerate(candidates):
        rssi = item["rssi"] if item["rssi"] is not None else "?"
        print(f"    [{index}] {item['name']}  {item['address']}  RSSI {rssi}")
    while True:
        raw = input(f"  选择设备序号 [0-{len(candidates) - 1}]（回车=0）: ").strip() or "0"
        if raw.isdigit() and int(raw) < len(candidates):
            return candidates[int(raw)]
        print("  无效输入，请重试")
