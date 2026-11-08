"""sample_yaw.py — 连续采样 P2 页 yaw/pitch 显示值，判定静止恒定性。
用法: python sample_yaw.py [次数] [间隔秒]
判定: 全部样本极差 <= 0.1 度 = PASS
"""
import re
import subprocess
import sys
import time

ADB = r"D:\Android\Sdk\platform-tools\adb.exe"
SERIAL = "2e304d68"
N = int(sys.argv[1]) if len(sys.argv) > 1 else 15
INTERVAL = float(sys.argv[2]) if len(sys.argv) > 2 else 2.0

YAW_RE = re.compile(r"([\-\d.]+)°?\s*$")


def dump_yaw_pitch():
    xml = subprocess.run(
        [ADB, "-s", SERIAL, "shell", "uiautomator", "dump", "/sdcard/ud.xml"],
        capture_output=True,
    )
    out = subprocess.run(
        [ADB, "-s", SERIAL, "shell", "cat", "/sdcard/ud.xml"],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    ).stdout
    yaw = pitch = None
    # angle_yaw / angle_pitch 节点文本形如 "-32.5°"
    m = re.search(r'resource-id="com.xsh.lunamotion:id/angle_yaw"[^>]*text="([^"]*)"', out)
    if not m:
        m = re.search(r'text="([\-\d.]+°)"[^>]*resource-id="com.xsh.lunamotion:id/angle_yaw"', out)
    if m:
        yaw = float(m.group(1).replace("°", ""))
    m = re.search(r'resource-id="com.xsh.lunamotion:id/angle_pitch"[^>]*text="([^"]*)"', out)
    if not m:
        m = re.search(r'text="([\-\d.]+°)"[^>]*resource-id="com.xsh.lunamotion:id/angle_pitch"', out)
    if m:
        pitch = float(m.group(1).replace("°", ""))
    return yaw, pitch


samples = []
for i in range(N):
    y, p = dump_yaw_pitch()
    t = time.strftime("%H:%M:%S")
    if y is None:
        print(f"[{i+1:2d}/{N}] {t}  READ-FAIL")
    else:
        samples.append((y, p))
        print(f"[{i+1:2d}/{N}] {t}  yaw={y:7.1f}  pitch={p:7.1f}")
    time.sleep(INTERVAL)

if len(samples) < 3:
    print("RESULT: INCONCLUSIVE (too few samples)")
    sys.exit(2)

yaws = [s[0] for s in samples]
pitches = [s[1] for s in samples]
yaw_range = max(yaws) - min(yaws)
pitch_range = max(pitches) - min(pitches)
print(f"\nyaw 极差:   {yaw_range:.2f}°   ({min(yaws):.1f} .. {max(yaws):.1f})")
print(f"pitch 极差: {pitch_range:.2f}°   ({min(pitches):.1f} .. {max(pitches):.1f})")
ok = yaw_range <= 0.1 and pitch_range <= 0.1
print("RESULT:", "PASS (静止恒定)" if ok else "FAIL (仍在漂移/变化)")
sys.exit(0 if ok else 1)
