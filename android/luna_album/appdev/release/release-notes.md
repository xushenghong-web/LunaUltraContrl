# Luna 相册 v1.0.1 Release Notes

- **版本**：`v1.0.1` (`versionCode = 2`)
- **包名**：`com.xsh.lunaalbum`
- **最低 / 目标系统**：Android 10 (API 29) / Android 15 (API 35)
- **需求基线**：R1.4（[requirement.md](../requirement.md)）
- **实机验证环境**：OPPO Ace2 (Android 13) + Insta360 Luna Ultra（固件 `v1.2.7`）
- **签名证书 SHA-256 指纹**：
  `E2:E5:19:DA:93:9B:87:9F:79:C6:32:9D:FD:51:73:14:0F:E7:9F:6F:D1:7E:91:7F:B5:C2:C2:50:D6:B8:30:5D`

## v1.0.1 更新内容

- **修复重装/换签名后无法识别已下载素材**：
  - 声明并按需申请 `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO`（Android 13+）及 `READ_EXTERNAL_STORAGE`（Android 10–12），即使用户拒绝媒体只读权限也不会阻塞相机连接。
  - `RealMediaMediator` 改为分块查询 `MediaStore.Video.Media`、`MediaStore.Images.Media` 与 `MediaStore.Files`，卸载重装或从 Debug 切换 Release 后可准确识别系统相册中既有素材，列表直接显示绿色已下载对勾，进入预览直接以「本地原片 / 本地原图」打开。
- **联机状态视觉统一**：联机步骤激活态圆点去掉橙色填充，统一为应用主青色（`#22D3EE`）。

## 覆盖安装提示

- 从 `v1.0.0` 正式 Release 版升级可直接覆盖安装，不丢配置；首次点击连接时会弹出系统媒体只读权限提示，授予后即可自动识别历史已下载素材。
- 从旧版 Debug 测试包切换请先卸载旧版再安装本正式签名包。

## 核心功能概览（继承自 v1.0.0）

- BLE 引导配网（Scheme3 密钥交换 → 机主相机屏确认授权 → 自动接入相机 Wi-Fi）+ TCP `6666` UCD2 会话。
- 实机标定 UCD2 `cmd 11`（NV12）缩略图与磁盘缓存；下载期间自动暂停新缩略图拉取。
- 长按 + X/Y 轴滑动连续勾选与回滑取消；HTTP `Range` 串行断点续传下载并原子写入 `MediaStore`；右上角绿色外环进度条 + 底部严格单行切换进度栏。
- P3 全屏预览：原图双指缩放/平移、视频内嵌 Media3 ExoPlayer 播放（已下载播本地原片，未下载优先 720p `.lrv` 代理并支持 `.mp4` 原片回退）。
