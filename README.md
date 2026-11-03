# Luna Ultra 头追设备（ESP32-C3 + IMU）资料库

目标：用 ESP32-C3 + IMU 做 Insta360 Luna Ultra 云台相机的头追（head tracking）设备。

**结论：可行。** 走 Wi-Fi 控制路线：ESP32-C3 连相机 AP 后 TCP 连 `192.168.42.1:6666`，发 UCD2 帧 + protobuf 命令 226 控制云台，与手机 app 同一条通道，无专有硬件依赖。

## 一、两条路线对比

| 路线 | 可行性 | 原因 |
|---|---|---|
| **Wi-Fi 控制（推荐）** | ✅ 可行 | 协议已完全公开并实机验证（见 `gimbal/head-tracker-and-gimbal-angle.md`），绝对角度控制 SET_ANGLE 在固件 1.1.15 实测通过，30 Hz 可流式读取 |
| 模拟官方 POV 头追配件 | ❌ 不可行 | 官方头追是 BES1502P 芯片走 **BR/EDR 经典蓝牙**，tracker↔相机协议只存在于相机固件内，官方 app 从不中继姿态数据；ESP32-C3 只有 BLE 5.0，无经典蓝牙，模拟不了 |

注意：BLE（服务 BE80，特征 BE81/BE82）在官方 app 里只用于**引导配对**（密钥交换 → 机主授权 → 读取 Wi-Fi 密码），控制不走 BLE。ESP32-C3 可以跳过 BLE：手动把相机 Wi-Fi 密码写进固件（Luna-Ultra-Monitor 就是这么做的：系统设置手动连相机 Wi-Fi → 直连 TCP）。

## 二、会话建立流程（TCP 侧，见 protocol/ucd2-transport.md）

```
连相机 AP（192.168.42.1，手机/设备拿 192.168.42.x）
  → TCP connect 192.168.42.1:6666
  → 发 17 字节 preface: 11 00 00 00 06 00 00 af fa af fa af fa af fa af fa
  → 等相机回 type-5 greeting 帧
  → 心跳：空 type-5 帧每 2 秒一次（相机侧 1Hz 发 type-5）
  → 读设备信息（cmd 8）→ 授权检查（cmd 39，带客户端 UUID）
  → 读拍摄状态（cmd 15）→ 唤醒云台（cmd 118 {1:5}）
  → 开始控制/图传（cmd 1）
```

## 三、UCD2 帧格式（protocol/ucd2-frame.md）

```
"UCD2" | ver=01 | hdr_len=12(明文) | type | seq | payload_len:u32le | payload | checksum:u32le
```

- type：4=消息，1=媒体，5=心跳
- **校验和不是标准 CRC-32**：累加器初值 `FFFFFFFF`，每字节 XOR 进低字节后做 32 轮 MSB-first 多项式运算（多项式 `04C11DB7`），无最终异或
- type-4 的 payload 以 9 字节消息头开头：`code:u16le | content_type(2=protobuf) | identifier:u32le(30位请求ID+标志位, 0x80000000 置位) | reserved:u16`，之后是 protobuf 消息体
- TCP 会任意分片/粘连，接收端需要流式重组器（按校验和定位帧边界）

## 四、云台命令 226 GIMBAL_CONTROL（核心）

| 动作 | 含义 | 参数 |
|---|---|---|
| 1 | MOVE 相对速度移动 | protobuf: field1=垂直速度, field2=水平速度（zigzag varint，±60 限幅） |
| 2 | 回中 | 无 |
| 3 | flip 翻转 | 无 |
| 5 | **SET_ANGLE 绝对角度** | `{roll=1, pitch=2, yaw=3}` float，单位度 |
| 6 | **GET_ANGLE 读取角度** | 返回 `GimbalControlResp {grf=1, roll=2, pitch=3, yaw=4}` |

参考实现（手拼字节，无 protobuf 库依赖，可直接移植到 C）：
- `gimbal/monitor-GimbalProtocol.kt` — 最小实现：动作 1/2/3，含 zigzag varint 编码和 ±60 限幅
- `gimbal/openinstacine-LunaGimbalAim.kt` / `GimbalProgram.kt` — 含绝对角度（动作 5/6）
- 完整命令字典见 `enums/luna_message_codes.json`（447 条命令码）

**头追映射两种策略**：
1. IMU 角速度 → MOVE 速度闭环（简单，无累积误差问题，但要调增益和死区）
2. IMU 姿态角 → SET_ANGLE 绝对角度（更稳更准，直接把头部姿态映射为云台角度；注意 SET_ANGLE 官方 app 自己不用，但已实机验证）

## 五、配套命令（头追会用到）

- cmd 118 `SET_ACCESS_CAMERA_FILE_STATE`：`{1:5}` 拍摄视图（**唤醒云台**，每次连接后先发）；`{1:1}` 媒体库
- cmd 15 `GET_CURRENT_CAPTURE_STATUS`：录制状态 + 已录时长（防止头追时误触录像状态误判）
- cmd 39/86：授权检查 / 请求授权（首次连接需机主在相机屏幕上确认）
- cmd 3 拍照（field1=5 可拍云台全景）、cmd 4/5 开始/停止录像
- cmd 237/238：Deep Track 目标跟踪开/关

## 六、ESP32-C3 固件建议架构

```
main
├── wifi_sta.c          连相机 AP（SSID/密码写死或配网）
├── luna_session.c      TCP 6666 / preface / greeting / 心跳(2s) / 授权 / 唤醒云台
├── ucd2_frame.c        帧组包 + 自定义 CRC + 流式重组
├── luna_gimbal.c       命令 226 组包（MOVE / SET_ANGLE / GET_ANGLE）、118 唤醒
├── imu_mpu6050.c       I2C 读取 + Mahony/Madgwick 姿态解算
└── headtrack.c         姿态→云台映射（增益/死区/限幅/平滑）
```

要点：
- MOVE 建议以 30 Hz 持续发送（与官方头追流式频率一致），TCP 关 Nagle
- 断线重连：相机 Wi-Fi 空闲超时可能踢客户端，做自动重连 + 重新唤醒云台
- ESP32-C3 单核 160MHz 跑以上全部绰绰有余，protobuf 是十几个字节的静态帧，手拼即可

## 七、风险与待实测项

1. **授权（最大不确定项）**：cmd 39 需要一个已被批准的 UUID。官方流程首次授权走 BLE（机主在相机屏幕确认）。ESP32-C3 自造 UUID 直连 TCP 后发 cmd 86 请求授权是否被相机接受 → **需实测**；若不行，抓一次官方 app 授权流程对比
2. **与官方 app 互斥**：Luna-Ultra-Monitor 明确要求连接前关闭官方 app；推测 6666 同时只允许一个控制会话 → 头追设备连接时手机 app 会断，属预期行为
3. **延迟**：Wi-Fi 链路端到端一般 <20ms，云台跟随可接受，但高于官方蓝牙头追；增益调太高会震荡，MOVE 策略务必加死区（Monitor 的死区是模长 <0.10 视为 0）
4. **云台使能固件门槛**：Monitor 要求固件 ≥1.0.288 才启用云台移动（低版本相机不响应 MOVE）
5. 相机 AP 的 SSID/密码：从相机设置菜单查看，写进固件即可，无需 BLE 引导

## 八、资料索引

| 目录 | 内容 | 来源 |
|---|---|---|
| `protocol/` | 命令目录、UCD2 帧/传输、连接流程、Wi-Fi、图传、媒体、BLE、拆屏 UDP 链路 | OpenInstaCine handbook |
| `gimbal/` | 云台角度研究（含官方 app 反编译证据）、两套云台协议实现源码、会话层源码 | OpenInstaCine + Luna-Ultra-Monitor |
| `enums/` | 447 命令码 / 113 摄影参数 / 193 设备选项 / 68 功能模式 完整字典 | OpenInstaCine tools |
| `root/` | 相机 root、设备硬件配置、INSGUI 协议（端口 23456）——仅底层开发用 | insta360-luna-ultra-reverse-engineering |

原始仓库与关键文档链接见 [references.md](references.md)。
