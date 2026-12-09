# LunaUltraContrl

围绕 **Insta360 Luna Ultra** 云台相机的开源控制、相册管理、协议资料与硬件方案合集，基于 Wi-Fi 控制链路（BLE 引导配网 → 相机 AP → TCP `192.168.42.1:6666` UCD2 协议 + HTTP 媒体服务），无需官方专有硬件即可实现云台体感控制、相册浏览下载、PC 端调试及嵌入式头追方案设计。

> 协议细节与枚举字典整理自开源社区（详见 [references.md](references.md)），并已在 **Luna Ultra 固件 v1.1.15 / v1.2.7** 实机验证。

---

## 一、仓库内容一览

| 目录 | 模块 | 说明 |
|---|---|---|
| [`android/luna_album/`](android/luna_album/) | **Luna 相册（Android）** | 独立原生 Android 相册 App（Kotlin + Jetpack Compose + Media3 ExoPlayer）：BLE 引导配网自动接入相机 Wi-Fi、UCD2 `cmd 11` NV12 缩略图与磁盘缓存、长按 XY 轴滑动连选、HTTP `Range` 断点续传下载并写入系统相册（MediaStore）、全屏原图双指缩放与内嵌视频播放（优先 720p `.lrv` 代理流，支持本地原片/原片回退） |
| [`android/luna_motion/`](android/luna_motion/) | **Luna 体感（Android）** | 手机 IMU 体感云台控制 App：RotationVector 姿态角经抗漂移与死区绕行算法映射为云台绝对角度（`cmd 226` `SET_ANGLE` 30 Hz），支持横竖屏握姿与拍照/录像控制 |
| [`host/luna_ctrl/`](host/luna_ctrl/) | **PC 控制台（Python / PySide6）** | 桌面端相机控制与调试界面，支持 BLE 唤醒、Wi-Fi 接入、云台方向控制与拍录指令 |
| [`host/luna_ble_test/`](host/luna_ble_test/) | **BLE 引导配网验证工具（Python）** | 验证 Luna Ultra BLE（BE80/BE81/BE82）Scheme3 密钥交换、机主授权与 Wi-Fi 凭据读取流程 |
| [`hardware/`](hardware/) | **ESP32-S3 头追硬件方案** | 基于 ESP32-S3-WROOM-1 + QMI8658A IMU + INMP441 麦克风 + ETA6003 电源路径的独立头追硬件设计（含系统框图、BOM 与低功耗预算） |
| [`protocol/`](protocol/) | **通信协议文档** | UCD2 帧格式、TCP 6666 会话、BLE 配网、Wi-Fi、图传、媒体下载与拆屏 UDP 链路 |
| [`gimbal/`](gimbal/) | **云台协议研究与参考代码** | 云台角度控制（MOVE / SET_ANGLE / GET_ANGLE）及参考实现源码 |
| [`enums/`](enums/) | **协议枚举字典** | 447 条命令码、113 项摄影参数、193 项设备选项、68 种功能模式 JSON 字典 |
| [`root/`](root/) | **底层硬件与系统参考** | 相机硬件配置与底层调试参考资料 |

---

## 二、快速开始

### 1. 直接安装 Android Release APK

前往本仓库 [Releases](https://github.com/xushenghong-web/LunaUltraContrl/releases) 页面下载最新签名包（如 `LunaAlbum-1.0.0-release-*.apk`）。

### 2. 从源码构建 Android App（以 `luna_album` 为例）

环境要求：JDK 17、Android SDK（compileSdk 35 / minSdk 29）。

```bash
cd android/luna_album

# 1) 运行单元测试、detekt 规范检查、Lint 与 Debug 构建
./gradlew testDebugUnitTest detekt lintDebug assembleDebug

# 2) 构建签名 Release 包（先在 android/luna_album/ 下创建 keystore.properties，勿提交到 Git）
# storeFile=/path/to/your.jks
# storePassword=your_store_password
# keyAlias=your_key_alias
# keyPassword=your_key_password
./gradlew assembleRelease
```

### 3. 运行 PC 控制台

```bash
python -m host.luna_ctrl
```

---

## 三、技术路线与协议要点

### 1. 两条头追路线对比

| 路线 | 可行性 | 原因 |
|---|---|---|
| **Wi-Fi 控制（推荐）** | ✅ 可行 | 协议已公开并实机验证（见 `gimbal/head-tracker-and-gimbal-angle.md`），绝对角度控制 `SET_ANGLE` 实测通过，30 Hz 可流式读取 |
| 模拟官方 POV 头追配件 | ❌ 不可行 | 官方头追走 BR/EDR 经典蓝牙，tracker↔相机协议位于固件内部；ESP32-C3/S3 仅支持 BLE |

BLE（服务 `BE80`，特征 `BE81`/`BE82`）在官方流程中仅用于**引导配对**（Scheme3 密钥交换 → 机主相机屏确认授权 → 读取相机 AP 的 SSID/密码）；实际控制与媒体传输全部走相机 Wi-Fi 局域网。

### 2. 会话建立流程（TCP 6666，见 `protocol/ucd2-transport.md`）

```text
连相机 AP（192.168.42.1，客户端获取 192.168.42.x）
  → TCP connect 192.168.42.1:6666
  → 发 17 字节 preface: 11 00 00 00 06 00 00 af fa af fa af fa af fa af fa
  → 等相机回 type-5 greeting 帧
  → 心跳：空 type-5 帧每 2 秒一次（相机侧 1Hz 发 type-5）
  → 读设备信息（cmd 8）→ 授权检查（cmd 39，带客户端 UUID）
  → 按场景切入工作态（cmd 118）：
      · {1:5} 拍摄视图 / 唤醒云台（体感控制、云台控制）
      · {1:1} 媒体库态（相册浏览、cmd 38 文件列表、cmd 11 缩略图、HTTP 下载）
```

### 3. UCD2 帧格式（`protocol/ucd2-frame.md`）

```text
"UCD2" | ver=01 | hdr_len=12(明文) | type | seq | payload_len:u32le | payload | checksum:u32le
```

- `type`：`4`=消息，`1`=媒体，`5`=心跳
- **校验和**：非标准 CRC-32（初值 `0xFFFFFFFF`，每字节 XOR 进低字节后 32 轮 MSB-first 多项式 `0x04C11DB7`，无最终异或）
- `type=4` 消息头（9 字节）：`code:u16le | content_type(2=protobuf) | identifier:u32le(0x80000000 置位) | reserved:u16`

### 4. 云台控制核心命令（`cmd 226` `GIMBAL_CONTROL`）

| 动作 | 含义 | 参数 |
|---|---|---|
| `1` | `MOVE` 相对速度移动 | protobuf：`field1`=垂直速度、`field2`=水平速度（zigzag varint，±60 限幅） |
| `2` | 回中 | 无 |
| `3` | `flip` 翻转 | 无 |
| `5` | `SET_ANGLE` 绝对角度 | `{roll=1, pitch=2, yaw=3}` float（度） |
| `6` | `GET_ANGLE` 读取角度 | 返回 `GimbalControlResp {grf=1, roll=2, pitch=3, yaw=4}` |

### 5. 实机校准补充（固件 `v1.2.7`）

- **缩略图（`cmd 11` `GET_FILE_EXTRA`）**：请求 `f1=uri, f2=2`；响应 `code=200, ct=1`，载荷为 `40 字节头 + NV12`（视频 1280×720 / 照片 1024×768，BT.709 有限色域），单帧约 1.18–1.38 MB（接收端帧上限需 ≥ 4 MB）。
- **HTTP 媒体服务**：目录索引默认返回 `403`（文件列表走 `cmd 38`）；`HEAD` 返回 `405`，断点续传需使用 `GET` + `Range`（以 HTTP `Content-Range` 为实际文件长度事实源）；视频代理文件命名规则为 `VID_<stamp>.mp4` → `LRV_<stamp>.lrv`。

---

## 四、开源协议与致谢

- 本仓库原创代码与硬件设计文档采用 **[Apache License 2.0](LICENSE)** 开源。
- 协议文档、枚举字典与部分参考实现来源及致谢见 [references.md](references.md)，包括但不限于：
  - [OpenInstaCine](https://github.com/erik-sutton95/OpenInstaCine)（Apache-2.0）
  - [Luna-Ultra-Monitor](https://github.com/song-pt/Luna-Ultra-Monitor)
  - [insta360-luna-ultra-reverse-engineering](https://github.com/derrickyau9/insta360-luna-ultra-reverse-engineering)

> 本项目为第三方开源学习与工具研究项目，与 Insta360 / 影石创新无官方关联。请自行遵守设备使用规范并注意数据备份。
