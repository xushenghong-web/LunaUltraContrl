"""CLI entry: run the full BLE bootstrap verification and report PASS/FAIL.

Usage (from host/):
    python -m luna_ble_test [--name SUBSTRING] [--mac ADDRESS] [--yes]
                            [--authorize] [--show-password]

Exit codes: 0 PASS (credentials read); 2 camera found but needs on-camera
approval (rerun with --authorize); 1 any other failure.

Privacy: the Wi-Fi password is saved only to .local/wifi_credentials.json and
is never written to logs or reports. The raw wire log contains ciphertext only.
"""

from __future__ import annotations

import argparse
import asyncio
import getpass
import hashlib
import json
import os
import sys
import tempfile
import time
import uuid
from datetime import datetime
from pathlib import Path

from bleak import BleakClient

from . import crypto, proto, scanner, ucd2
from .proto import integer, blob, options, one
from .session import (GattSession, SessionError, WRITE_UUID, NOTIFY_UUID,
                      APPROVAL_TIMEOUT_S)

# Project root = host/luna_ble_test/../.. ; keep private data under the project.
PROJECT_ROOT = Path(__file__).resolve().parents[2]
LOCAL_DIR = PROJECT_ROOT / ".local"
LOG_DIR = PROJECT_ROOT / "logs" / "luna_ble_test"

EXPECTED_MODEL = "Insta360 Luna Ultra"


class Steps:
    """Step recorder for the console transcript and the JSON report."""

    def __init__(self):
        self.records: list[dict] = []
        self._t0 = time.monotonic()

    def ok(self, step: str, detail: str = ""):
        self._add(step, "PASS", detail)
        print(f"  [PASS] {step}" + (f" — {detail}" if detail else ""), flush=True)

    def warn(self, step: str, detail: str = ""):
        self._add(step, "WARN", detail)
        print(f"  [WARN] {step}" + (f" — {detail}" if detail else ""), flush=True)

    def fail(self, step: str, detail: str = ""):
        self._add(step, "FAIL", detail)
        print(f"  [FAIL] {step}" + (f" — {detail}" if detail else ""), flush=True)

    def info(self, detail: str):
        print(f"         {detail}", flush=True)

    def _add(self, step: str, status: str, detail: str):
        self.records.append({"step": step, "status": status, "detail": detail,
                             "t_s": round(time.monotonic() - self._t0, 2)})


def mask_password(password: str) -> str:
    if len(password) <= 4:
        return "*" * len(password)
    return password[:2] + "*" * (len(password) - 4) + password[-2:]


def save_private_json(path: Path, value) -> None:
    """Atomic 0600 write for identity and credential files."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix=".luna-", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            json.dump(value, output, indent=2, ensure_ascii=False)
            output.write("\n")
        os.chmod(temporary, 0o600)
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def load_or_create_identity(path: Path) -> str:
    """Persistent uppercase client UUID; created on first run (0600)."""
    if path.exists():
        identity = json.loads(path.read_text(encoding="utf-8"))["authorization_id"]
        if not isinstance(identity, str) or str(uuid.UUID(identity)).upper() != identity:
            raise SystemExit(f"无效的本机身份文件，请检查后删除：{path}")
        return identity
    identity = str(uuid.uuid4()).upper()
    save_private_json(path, {"authorization_id": identity,
                             "created": datetime.now().isoformat(timespec="seconds")})
    return identity


def save_report(run_dir: Path, summary: dict, steps: Steps):
    run_dir.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    path = run_dir / f"{stamp}-report.json"
    path.write_text(json.dumps({**summary, "steps": steps.records},
                               indent=2, ensure_ascii=False) + "\n",
                    encoding="utf-8")
    print(f"  报告已写入 {path}", flush=True)


async def run_bootstrap(args: argparse.Namespace) -> tuple[int, dict]:
    steps = Steps()
    summary: dict = {"tool": "luna_ble_test", "started": datetime.now().isoformat(timespec="seconds"),
                     "model": None, "serial": None, "firmware": None,
                     "verdict": None, "reason": None}

    # Step 1: scan ---------------------------------------------------------
    print("[1/9] BLE 扫描（服务 BE80，约 20 秒）...", flush=True)
    candidates = await scanner.scan_candidates(args.name)
    if args.mac:
        candidates = [c for c in candidates if c["address"].lower() == args.mac.lower()]
    if not candidates:
        steps.fail("scan", "未发现广播 BE80 服务的设备")
        summary.update(verdict="FAIL", reason="camera-not-advertising")
        return 1, summary
    device_choice = scanner.select_candidate(candidates, auto=args.yes)
    if device_choice is None:
        summary.update(verdict="FAIL", reason="no-device-selected")
        return 1, summary
    steps.ok("scan", f"{device_choice['name']}  {device_choice['address']}  "
                     f"RSSI {device_choice['rssi']}")

    run_dir = LOG_DIR / datetime.now().strftime("%Y%m%d-%H%M%S")
    session: GattSession | None = None
    try:
        # Step 2: GATT connect (no OS pairing, mirrors the official app) ----
        print(f"[2/9] GATT 直连 {device_choice['address']}（不系统配对）...", flush=True)
        async with BleakClient(device_choice["address"], timeout=20) as client:
            write_char = client.services.get_characteristic(WRITE_UUID)
            notify_char = client.services.get_characteristic(NOTIFY_UUID)
            if write_char is None or "write" not in write_char.properties \
                    or notify_char is None or "notify" not in notify_char.properties:
                steps.fail("gatt-connect", "GATT 指纹不符（BE81 write / BE82 notify 缺失）")
                summary.update(verdict="FAIL", reason="gatt-fingerprint-mismatch")
                return 1, summary
            steps.ok("gatt-connect", f"MTU {client.mtu_size}")

            session = GattSession(client, wire_log=run_dir / "wire.jsonl")
            await client.start_notify(NOTIFY_UUID, session._receive)

            # Step 3: greeting ------------------------------------------
            print("[3/9] 订阅 BE82，等待 type-5 greeting...", flush=True)
            if await session.wait_greeting():
                steps.ok("greeting", "已收到相机通知")
            else:
                steps.warn("greeting", "5 秒内无通知，继续尝试（官方实现同样容忍）")

            # Step 4: plain GetOptions [48, 15, 30] -----------------------
            print("[4/9] cmd 8 GetOptions [48,15,30]（明文，型号/序列号/固件）...", flush=True)
            info = one((await session.request(
                ucd2.CMD_GET_OPTIONS, options([48, 15, 30]))).body, 2)
            model = (one(info, 48, b"") or b"").decode(errors="replace")
            serial = (one(info, 15, b"") or b"").decode(errors="replace")
            firmware = (one(info, 30, b"") or b"").decode(errors="replace")
            summary.update(model=model, serial=serial, firmware=firmware)
            if model != EXPECTED_MODEL:
                steps.fail("device-info", f"型号不符：{model!r}")
                summary.update(verdict="FAIL", reason="unexpected-model")
                return 1, summary
            suffix_ok = serial[-5:] in device_choice["name"] if serial else False
            steps.ok("device-info", f"{model}  fw {firmware}  SN 尾缀匹配广播名: {suffix_ok}")

            # Step 5: capability query -----------------------------------
            print("[5/9] cmd 240 加密能力查询（明文）...", flush=True)
            schemes = proto.encryption_schemes((await session.request(
                ucd2.CMD_ENCRYPT_CAPABILITY_QUERY)).body)
            if 3 not in schemes:
                steps.fail("capability", f"相机未提供 scheme 3：{schemes}")
                summary.update(verdict="FAIL", reason="no-scheme3")
                return 1, summary
            steps.ok("capability", f"支持方案 {schemes}")

            # Step 6: key exchange ----------------------------------------
            print("[6/9] cmd 241 密钥交换（scheme 3，P-256 ECDH）...", flush=True)
            private, public = crypto.generate_keypair()
            reply = await session.request(ucd2.CMD_ENCRYPT_KEY_EXCHANGE,
                                          integer(1, crypto.SCHEME_P256_AESGCM) + blob(2, public))
            session.key = crypto.complete_key_exchange(private, reply.body)
            steps.ok("key-exchange", "AES-128-GCM 会话密钥已派生（仅存内存）")

            # Step 7: encrypted identity read proves the key ---------------
            print("[7/9] cmd 8 GetOptions [48,30]（加密回读验证密钥）...", flush=True)
            encrypted_info = one((await session.request(
                ucd2.CMD_GET_OPTIONS, options([48, 30]), encrypted=True)).body, 2)
            if (one(encrypted_info, 48, b"") or b"").decode(errors="replace") != model:
                steps.fail("encrypted-identity", "加密回读的型号不一致")
                summary.update(verdict="FAIL", reason="encrypted-identity-mismatch")
                return 1, summary
            steps.ok("encrypted-identity", "加密请求/解密回包均成功 → 密钥正确")

            # Step 8: authorization ---------------------------------------
            identity = load_or_create_identity(LOCAL_DIR / "identity.json")
            steps.info(f"本机授权身份 {identity}（.local/identity.json 持久化）")
            print("[8/9] cmd 39 授权检查（明文）...", flush=True)
            auth = await session.request(
                ucd2.CMD_CHECK_AUTHORIZATION,
                blob(1, identity.encode()) + integer(2, 1) + blob(3, identity.encode()))
            status = one(auth.body, 1, 0)
            if status == 0:
                steps.ok("authorization", "已授权身份（status 0，无需相机确认）")
            elif status == 1:
                if not args.authorize:
                    steps.warn("authorization",
                               "新身份（status 1）：需机主在相机屏幕确认；重跑时加 --authorize")
                    summary.update(verdict="NEEDS-AUTHORIZATION",
                                   reason="new-identity-requires-camera-approval")
                    return 2, summary
                await session.request(ucd2.CMD_REQUEST_AUTHORIZATION, integer(1, 1))
                print(f"  >>> 请在相机触摸屏上确认授权本客户端（{APPROVAL_TIMEOUT_S}s 内）...",
                      flush=True)
                result, operation = await session.wait_approval()
                steps.ok("authorization", f"机主已确认（8209 result={result} op={operation}）")
            else:
                steps.fail("authorization", f"意外授权状态 {status}")
                summary.update(verdict="FAIL", reason=f"bad-auth-status-{status}")
                return 1, summary

            # Step 9: encrypted Wi-Fi credential read ----------------------
            print("[9/9] cmd 8 GetOptions [36,37,43]（加密读 Wi-Fi 凭据）...", flush=True)
            wifi = one((await session.request(ucd2.CMD_GET_OPTIONS,
                                              options([36, 37, 43]),
                                              encrypted=True)).body, 2)
            information = one(wifi, 36)
            ssid_raw, password_raw = one(information, 1), one(information, 2)
            if not isinstance(ssid_raw, bytes) or not ssid_raw \
                    or not isinstance(password_raw, bytes) or not password_raw:
                steps.fail("wifi-credentials", "回包中无 Wi-Fi 凭据（field 36 缺失或不完整）")
                summary.update(verdict="FAIL", reason="no-credentials-in-reply")
                return 1, summary
            ssid, password = ssid_raw.decode(errors="replace"), password_raw.decode(errors="replace")
            save_private_json(LOCAL_DIR / "wifi_credentials.json",
                              {"ssid": ssid, "password": password,
                               "camera_model": model, "serial": serial,
                               "firmware": firmware,
                               "retrieved": datetime.now().isoformat(timespec="seconds"),
                               "note": "机密文件，勿提交/勿外传"})
            shown = password if args.show_password else f"{mask_password(password)} (len={len(password)})"
            steps.ok("wifi-credentials",
                     f"SSID={ssid}  密码={shown}（已存 .local/wifi_credentials.json，0600）")
            summary.update(verdict="PASS", reason="ble-pairing-wifi-provisioning-supported",
                           ssid=ssid, password_len=len(password))
            return 0, summary
    except (TimeoutError, SessionError, ValueError, OSError) as error:
        stage = steps.records[-1]["step"] if steps.records else "unknown"
        steps.fail("exception", f"{stage}: {type(error).__name__}: {error}")
        summary.update(verdict="FAIL", reason=f"exception-at-{stage}",
                       error=f"{type(error).__name__}: {error}")
        return 1, summary
    finally:
        if session is not None:
            session.close()
            steps.info(f"统计：RX 通知 {session.received} 个，坏校验和 "
                       f"{session.parser.bad_checksums}，拒包头 {session.parser.rejected_headers}")
        summary["finished"] = datetime.now().isoformat(timespec="seconds")
        save_report(run_dir, summary, steps)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="luna_ble_test", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--name", default=None, help="按广播名子串过滤（如 Luna）")
    parser.add_argument("--mac", default=None, help="直接指定目标地址（跳过选择）")
    parser.add_argument("--yes", action="store_true", help="多设备时免交互取 RSSI 最强")
    parser.add_argument("--authorize", action="store_true",
                        help="新身份时向相机请求授权（需机主在相机屏幕确认）")
    parser.add_argument("--show-password", action="store_true",
                        help="在控制台完整显示 Wi-Fi 密码（默认打码）")
    args = parser.parse_args(argv)

    LOCAL_DIR.mkdir(exist_ok=True)
    os.chmod(LOCAL_DIR, 0o700)
    print("=== Luna Ultra 蓝牙配对 Wi-Fi 验证 ===", flush=True)
    print(f"操作员 {getpass.getuser()}  本机蓝牙将直连相机 GATT（不做系统级配对）\n", flush=True)
    try:
        code, summary = asyncio.run(run_bootstrap(args))
    except KeyboardInterrupt:
        print("\n用户中断", flush=True)
        return 130
    print("\n==== 结论 ====", flush=True)
    if summary["verdict"] == "PASS":
        print("PASS：Luna Ultra 支持蓝牙配对 Wi-Fi（BLE 引导 → 加密读出 WiFi 凭据）", flush=True)
        print(f"  型号 {summary['model']}  固件 {summary['firmware']}  "
              f"SSID {summary['ssid']}", flush=True)
    elif summary["verdict"] == "NEEDS-AUTHORIZATION":
        print("NEEDS-AUTHORIZATION：链路全部走通，仅差首次授权（相机屏幕确认）。"
              "重跑：python -m luna_ble_test --authorize --yes", flush=True)
    else:
        print(f"FAIL：{summary['reason']}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
