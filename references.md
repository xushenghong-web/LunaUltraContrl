# 原始资料链接

## 核心仓库

| 仓库 | 说明 |
|---|---|
| [OpenInstaCine](https://github.com/erik-sutton95/OpenInstaCine) | 开源现场监视器（iOS/Android），**本资料库协议文档与枚举字典的来源**，Apache 2.0 |
| [Luna-Ultra-Monitor](https://github.com/song-pt/Luna-Ultra-Monitor) | 无线监看工具（Android/iOS），云台最小协议实现来源，协议基于固件 1.0.288/1.1.15 |
| [insta360-luna-ultra-reverse-engineering](https://github.com/derrickyau9/insta360-luna-ultra-reverse-engineering) | 逆向工程：root SSH/ADB、设备配置，固件 1.0.47 实测（root/ 目录来源） |

## 关键文档直链（OpenInstaCine）

- [命令目录 commands.md](https://github.com/erik-sutton95/OpenInstaCine/blob/main/handbook/src/content/docs/protocol/commands.md)
- [UCD2 帧格式](https://github.com/erik-sutton95/OpenInstaCine/blob/main/handbook/src/content/docs/protocol/ucd2-frame.md)
- [UCD2 传输层（TCP 6666 握手）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/handbook/src/content/docs/protocol/ucd2-transport.md)
- [连接流程（BLE 引导 → Wi-Fi → TCP）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/handbook/src/content/docs/protocol/connection.md)
- [头追配件与云台绝对角度研究（固件 1.1.15 实机验证）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/docs/research/luna-head-tracker-and-gimbal-angle.md)
- [拆屏 UDP/KCP 控制链路研究](https://github.com/erik-sutton95/OpenInstaCine/blob/main/docs/research/luna-screen-udp-control.md)

## 枚举字典（OpenInstaCine tools/）

- [luna_message_codes.json（447 命令码）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/tools/luna_message_codes.json)
- [luna_photography_options.json（113 摄影参数）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/tools/luna_photography_options.json)
- [luna_device_options.json（193 设备选项）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/tools/luna_device_options.json)
- [luna_function_modes.json（68 功能模式）](https://github.com/erik-sutton95/OpenInstaCine/blob/main/tools/luna_function_modes.json)

## 其他参考

- [insta360-luna-downloader](https://github.com/Excaliburcccc/insta360-luna-downloader)（⭐14）：Wi-Fi 媒体下载器，附 [protocol-notes.md](https://github.com/Excaliburcccc/insta360-luna-downloader/blob/main/docs/protocol-notes.md) 可与上面资料互证
- [cliptrack](https://github.com/kaikaiyang117/cliptrack)：华为 FreeClip 2 耳机做 Luna 头追（HarmonyOS），产品思路参考
- 官方 app（协议反编译来源）：`com.arashivision.insta360akiko` 2.34.5，商业壳（jiagu 1.5.1.3），需内存 dump 解包，方法见 gimbal/head-tracker-and-gimbal-angle.md
- 影石官方在 MakerWorld 开源 Luna Ultra 整机 3D 模型（2026-07）：https://post.smzdm.com/p/ae6kp4dk

> 整理日期：2026-11-01。协议以实机固件验证为准（OpenInstaCine：fw 1.1.15；Monitor：fw ≥1.0.288；逆向仓库：fw 1.0.47）。
