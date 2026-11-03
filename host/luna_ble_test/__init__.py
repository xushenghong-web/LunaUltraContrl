"""Luna Ultra BLE bootstrap verification tool.

Verifies on real hardware that the camera supports BLE-guided Wi-Fi
provisioning: scan (service BE80) -> GATT -> scheme-3 key exchange ->
owner authorization -> encrypted GetOptions read of the Wi-Fi credentials.

Protocol adapted from OpenInstaCine lab tools (Apache-2.0),
https://github.com/erik-sutton95/OpenInstaCine — reproduced on Luna Ultra
fw 1.0.288 per its research ledger.
"""

__version__ = "1.0.0"
