"""BLE bootstrap that powers the camera Wi-Fi up (notification 8215
CAM_WIFI_START follows the GATT bootstrap; see protocol/wifi.md).

Deliberately short: scan BE80, GATT connect, subscribe, one plain cmd 8,
hold a few seconds, disconnect. No crypto or authorization involved —
this mirrors the documented wake path, not a full provisioning run.
"""

from __future__ import annotations

import asyncio

from luna_ble_test import proto
from luna_ble_test.scanner import scan_candidates
from luna_ble_test.session import GattSession, NOTIFY_UUID
from bleak import BleakClient

HOLD_S = 4.0


async def wake_wifi(scan_timeout: float = 15.0, log=print) -> bool:
    """True if a BE80 advertiser was found and bootstrapped over GATT."""
    candidates = await scan_candidates()
    if not candidates:
        return False
    target = candidates[0]
    log(f"BLE 发现 {target['name']}（RSSI {target['rssi']}），连接唤醒…")
    async with BleakClient(target["address"], timeout=15) as client:
        session = GattSession(client, wire_log=None)
        await client.start_notify(NOTIFY_UUID, session._receive)
        await session.wait_greeting(5)
        try:
            await session.request(8, proto.options([48]))
        except Exception as error:  # wake does not depend on the reply
            log(f"cmd 8 未应答（不影响唤醒）：{type(error).__name__}")
        await asyncio.sleep(HOLD_S)
        session.close()
    return True
