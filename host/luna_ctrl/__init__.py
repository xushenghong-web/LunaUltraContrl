"""Luna Ultra desktop controller: PySide6 UI over the TCP 6666 UCD2 session.

One-click connect: read saved BLE-provisioned credentials, join the camera AP
(netsh WLAN profile, BLE wake when the AP is asleep), then run the control
session (preface / greeting / heartbeats / authorization / gimbal wake) with
auto-reconnect. Protocol codec is shared with luna_ble_test.
"""

__version__ = "1.0.0"
