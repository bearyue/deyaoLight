# AquaLight — macOS 菜单栏水族灯控制

把「万物亿联」小程序的水族灯控制搬到 macOS 顶部菜单栏。

## 构建与运行

```bash
cd AquaLight
chmod +x build.sh
./build.sh
open build/AquaLight.app
```

无需 Xcode 工程：用系统 `swiftc` 直接编译 4 个 Swift 文件并组装 `.app`，ad-hoc 签名。
产物 `build/AquaLight.app`，运行日志 `/tmp/aqualight_app.log`。

首次启动如果弹出「想要使用蓝牙」，点「允许」（macOS TCC 要求；App 的 Info.plist 已声明
`NSBluetoothAlwaysUsageDescription`）。

## 界面

菜单栏面板宽 **356 pt**，高度随内容计算。浅蓝磨砂底上的圆形电源键和细轨亮度滑块位于同一行，下方是场景、RGB 和定时。自定义帧位于底部「⋯」弹层。

## 交互

- 菜单栏灯泡图标 → 点击弹出面板，点击外部自动收起
- 面板：电源开关、11 个场景 + 手动颜色、亮度 1–10、R/G/B 滑块、定时、自定义帧、刷新 / 重扫 / 断开 / 退出
- 定时选择器确认后立即写入完整的开灯和关灯时间。
- 面板顶部显示扫描、连接、读取状态和刷新结果。扫描、连接和刷新超时后可以重新操作。
- 场景卡片带独立色标；选中场景后设备 `3202` 状态里的 RGB 会同步到颜色卡片
- 点击「手动」可取消场景选中，再用 RGB 滑块直接调色
- 连接后订阅通知特征，按 `FE 01 + LEN` 拼接分片回包，解析 `3202` 状态帧同步开关、亮度、场景、颜色和定时 UI

## 兼容性

本机是 **macOS 12.7.6**，SwiftUI `MenuBarExtra` 需要 macOS 13+，
因此用 AppKit `NSStatusItem` + `NSPopover` + `NSHostingController` 承载 SwiftUI 面板。

## 协议来源

完整实测结论见 [协议文档](../docs/protocol.md)：

- 帧：`FE 01 | LEN(2B) | CMD(2B) | DATA`，`sendCMD(cmd,data)`
- 设备 `LBY003`，Service `FA879AF4-…`，写入 `B02EAEAA-…`，通知 `10E2FDE2-…`
- **全部经真机探测验证**（写入后查询 `3004`，对比 `3202` 状态帧字节变化）：
  - 开关 `3203 A1 01/00`
  - 亮度 `3203 D1 NN`（NN = **1...10**）
  - 场景 `3203 C1 NN`（NN = 1...11，切换后设备会连带改变 RGB）
  - RGB `3203 D6 RR GG BB`
  - 连接后通过 `5001` 同步灯具时钟，数据为本地时间 `yyyyMMddHHmmss` 的 ASCII 字节。
  - 定时 `3203 D2 <开时><开分><关时><关分>`，关闭用 `3203 D2 00 00 00 00`。

**3202 状态帧 DATA（11 字节）**：`电源 / 保留 / 场景 / 亮度 / 开时 / 开分 / 关时 / 关分 / R / G / B`。
App 每次操作后自动查询并把这些值同步回面板，所以点「鹦鹉灯」「溪流灯」时 RGB 滑块会实时跟着变。

面板仍保留**自定义帧**输入框，可直接发送任意 hex 帧做进一步验证。

## 注意

- BLE 单连接：Mac 连着灯时，手机上的小程序会连不上；面板里有「断开」。
- 灯的状态靠 `3202` 上报，App 每次连接会发 `3004` 主动同步一次。
