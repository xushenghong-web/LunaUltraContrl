# Luna 体感 测试报告（Stage 4）

- 日期：2026-11-07
- 验收机：OPPO Ace2 (PDHM00)，Android 13 (SDK 33)，1080x2400 @480dpi，序列号 2e304d68
- 被测 APK：`LunaMotion-1.0.0-debug-105be52-20261107.apk`（debug 签名，git 105be52 + 滚动/内边距修复后构建）
- 需求基线：appdev/requirement.md R1.0
- 结论先行：**auto 类 FR 全部通过；相机联调类（体感/拍摄实机效果）待人工执行**（相机暂未接入本轮 adb 流程）

## 1. 静态检查门（硬性规则 8）

| 门 | 结果 |
|----|------|
| `./gradlew detekt` | **0 错误**（buildUponDefaultConfig + 本工程增减项，autoCorrect 已归一化格式） |
| `./gradlew :app:lintDebug` | **0 错误**（8 个 Error 全部修复：LunaApplication 挪根包、WifiNetworkSpecifier API 29 门、BluetoothStatusCodes.SUCCESS、COARSE 定位成对） |
| `./gradlew :app:testDebugUnitTest` | **44/44 通过**（UCD2 帧编解码含 golden 向量逐字节比对、protobuf 编解码、scheme-3 ECDH/AES-GCM、Luna 命令体含文档手拼字节比对、MotionEngine 标定/限速/平滑/钳制/换握重锚） |
| `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL |

## 2. 真机闭环（mock 模式，UI-SPEC 预言机）

启动方式：`am start -n com.xsh.lunamotion/.MainActivity --ez aad_mock true`

| TC | 步骤 | 结果 | 证据 |
|----|------|------|------|
| TC-MOCK-01 冷启动进 P1 | 启动 → P1 idle 态渲染 | PASS | test/shots/device_P1_v2.png（与设计稿一致：设备卡 + 5 步卡 + 开始连接） |
| TC-MOCK-02 权限门 | 点开始连接 → OPPO 权限弹窗（位置/附近设备）→ 逐项授权 | PASS | 弹窗截图流程（uidump 定位 + 三次 tap） |
| TC-MOCK-03 五步引导自动流转 | 授权后重按开始连接 → 5 步按 UI-SPEC mock 延时（900/800/1300/900/900ms）依次点亮 → 自动进 P2 | PASS | device_P2_mock.png（已连接 · Luna Ultra + fw v1.1.22） |
| TC-MOCK-04 录像 toggle | 点 ● 录像 → 按钮变暗红 ■ 停止 + toast「开始录制」+ REC pill 计时 | PASS | device_P2_recording.png；横屏图 REC 00:54 证明秒表持续走 |
| TC-MOCK-05 回正 | 点回正 → toast「已回正 · 零点已重置」+ 角度归 0.0/0.0 | PASS | device_P2_after_recenter.png |
| TC-MOCK-06 拍照 | 点拍照 → toast「已拍摄」 | PASS | device_P2_after_photo.png + 面包屑 btn_photo click |
| TC-MOCK-07 横屏自适应 P1/P2 | `cmd window user-rotation lock 1` → 两页无遮挡、内容可滚动到按钮、REC pill 正常 | PASS（修复后） | device_landscape_P1_scrolled.png（按钮完全可见）；初版按钮挤出屏已修（verticalScroll） |
| TC-MOCK-08 崩溃检查 | `logcat -b crash` 过滤 lunamotion | PASS（0 条） | — |
| TC-MOCK-09 面包屑链路 | L.breadcrumb 序列 page P1 → btn_connect → page P2 → btn_record → btn_recenter → btn_photo | PASS | logcat -s L BC 完整输出 |

## 3. AC-UI-01 逐页视觉复刻（覆盖率 100%）

| 页面 | SSIM（线索） | 低分区语义终判 | 判定 |
|------|-------------|----------------|------|
| P1 | 0.8704 | 设备卡/五步卡/按钮/提示文案一字不差、颜色与字号一致；低分来自真机挖孔状态栏（实际高于设计稿 24dp mock）导致的整体垂直偏移 + active 点光晕（box-shadow 无一等价物，平台豁免） | **PASS** |
| P2 | 0.8331 | 角度卡数值/分隔线/配色（青 yaw、橙 pitch）、2×2 按钮布局与配色、REC pill、提示行全部对齐；低分同因垂直偏移 | **PASS** |

产物：test/compare/P1|P2/{diff_heatmap,side_by_side,compare.json}；终版截图 device_P1_final.png / device_P2_final.png。

## 4. cutout/系统栏专项

- 真机打孔屏（POCO/OPPO 常见中央打孔）+ enableEdgeToEdge：首行元素（Luna 体感标题 / 已连接状态条）完整可见，无状态栏压盖（初版缺陷已修：statusBarsPadding + navigationBarsPadding）。
- 底部手势条：提示行与按钮距底边 ≥72dp，无遮挡。
- 密度拉档（wm density 兜底逻辑在 compare_ui 自动裁栏中体现）：compare 面积 1080x2256 正确裁切。
- 真机无法模拟 cutout overlay（ColorOS 无 root）→ 以真机真实打孔屏目检替代，结论同上。

## 5. 待人工执行（verify_method=manual，相机联调）

相机 + 真机在手边时按以下步骤执行（预计 10 分钟）：

1. 相机开机（确保固件 ≥1.0.288 云台可用），手机蓝牙开启，**官方 Insta360 app 完全退出**。
2. 真机打开「Luna 体感」→ 点开始连接 → 首次使用在相机屏幕上确认授权（120s 内）。
3. 观察 5 步流转 → 自动进 P2 且显示真实固件版本。
4. **体感**：手持手机指向不同方向，云台应平滑跟随（手机指哪云台打哪）；连接瞬间云台无跳动（FR-005 自动标定）。
5. **换握姿**：竖握 ↔ 横握切换，指向映射应保持正确、无跳变（FR-011）。
6. 回正：云台物理回中，手机无需转回（FR-006 偏移重置）。
7. 拍照/录像：相机实际出片/出视频；相机端手动停止录像后 app 的 REC 状态应在 2s 内同步消失（cmd 15 轮询）。
8. 断线重连：相机关 Wi-Fi 再开，app 显示「重连中…」遮罩，恢复后回到已连接（FR-013）。
9. 全程无崩溃：`adb logcat -b crash` 无 lunamotion 记录。

## 6. 已知限制

- OPPO 系统限制 `settings put system user_rotation`（shell 无 WRITE_SETTINGS），横屏验证改用 `cmd window user-rotation lock`，行为等价。
- release 打包需用户 keystore（keystore.properties 不入库）；当前 debug 签名仅用于测试。
