# 德垚水草灯 AquaLight — macOS + Android 水族灯控制

把「万物亿联」小程序控制的蓝牙水族灯（ID:0335）搬到 macOS 菜单栏和 Android App。

协议已经完成逆向并在真机验证；两个客户端都能控制电源、11 个场景、亮度、RGB 和定时。

## 协议抓包工具（保留）

```bash
# 1. 手机按手册开 HCI 日志并按清单点一圈（约 4-6 分钟）
open capture/GUIDE.md
python3 capture/mark.py --list

# 2. USB 连手机，导出日志
./capture/pull_log.sh

# 3. 一键出指令表
python3 capture/analyze.py --tshark
```

产出在 `capture/out/`：**`by_action.md`**（哪个动作发了哪条指令）、**`bytemap.md`**（帧结构与校验和推断）、`clusters.md`、`timeline.csv`、`commands.json`、`protocol_draft.md`。

## 目录

```
capture/
  GUIDE.md          手机端抓包手册（各品牌开关路径、节奏、排查表）
  actions.json      27 个按固定节奏点按的动作（单一数据源）
  pull_log.sh       adb 直取 / bugreport 提取 / 本地导入，含文件头校验
  mark.py           可选精确模式，逐动作打点 + 自动时钟对齐
  btsnoop.py        零依赖 btsnoop/H4/ACL/ATT 与 LE 事件解析
  analyze.py        过滤设备、自动分段、动作映射、校验和推断、生成报告
  selftest.py       合成日志端到端自测
  raw/              导出的原始日志（不入库）
  out/              分析报告（不入库）
docs/               协议和抓包分析结论
README.md
AquaLight/          macOS 菜单栏 App（SwiftUI + CoreBluetooth）
android/            Android App（原生 Java + BLE）
```

## 环境

抓包工具需要 Python 3 和 Android SDK 的 `adb`；`tshark` 仅用于可选的交叉核对。macOS 构建需要 Xcode 命令行工具；Android 构建需要 JDK、Gradle 和 Android SDK，详见 [Android 构建说明](android/README.md)。

```bash
python3 capture/selftest.py    # 随时验证工具链仍然可用
```

`capture/out/_selftest/` 是合成日志跑出来的示例报告，可以先看一眼产出长什么样；真实抓包结果会写到 `capture/out/` 根目录，不会互相覆盖。

## 后续路线

| 阶段 | 内容 | 状态 |
|---|---|---|
| 0 | HCI 抓包 → GATT 结构 | ✅ 完成（一加 snoop 空文件，改走文本日志 + 小程序包） |
| 1 | 解密 Mac 微信 wxapkg → 提取 BLE 协议 | ✅ 完成，见 `docs/protocol.md` |
| 2 | 取得 Service / Characteristic UUID | ✅ 完成（原生 App 直接枚举，无需 nRF Connect） |
| 3 | Mac 端重放指令，验证能开关灯 | ✅ 完成（状态位 00→01，见协议文档第四节） |
| 4 | macOS 菜单栏 App | ✅ 完成，见 `AquaLight/`（已构建并运行） |

## 菜单栏 App（最终交付）

`AquaLight/` 是最终成果：本机是 macOS 12.7.6，SwiftUI `MenuBarExtra` 需要 13+，
因此用 AppKit `NSStatusItem` + `NSPopover` + `NSHostingController` 承载 SwiftUI 面板。
CoreBluetooth 自动连接 `LBY003`、订阅通知、按 `FE 01 + LEN` 拼接分片回包、用 `3202` 同步开关状态。

```bash
./AquaLight/build.sh
open AquaLight/build/AquaLight.app
```

运行日志 `/tmp/aqualight_app.log`。面板含电源 / 11 场景 / 亮度 / RGB / 定时入口 / 自定义帧 / 重扫 / 断开。
亮度 1–10、11 个场景、RGB、定时均已由真机探测逐条验证（见 `docs/protocol.md`）。
点击场景后 RGB 由设备 `3202` 状态帧实时同步回面板，定时也可从设备回读。

实测确认：设备 `LBY003`，Service `FA879AF4-…`，写入特征 `B02EAEAA-…`（Write With Response），
通知特征 `10E2FDE2-…`。开关 `FE 01 00 04 32 03 A1 01/00` 生效。
验证程序是 `capture/AquaLightNative.swift`（Swift + CoreBluetooth，编译进 `AquaLightRunner.app`），
因为 macOS 12 的 TCC 要求蓝牙访问方必须是带 `NSBluetoothAlwaysUsageDescription` 的签名 App 包。

## Android App

`android/` 是功能对齐的 Android 版，原生 Java + 平台控件，无 AndroidX / 第三方运行时依赖。

```bash
cd android
./build.sh
adb install -r AquaLight-debug.apk
```

构建产物：`android/AquaLight-debug.apk`（不纳入仓库）（包名 `com.aqualight.app`，minSdk 23，targetSdk 35，Debug 签名）。
BLE 连接、分片组包和 `3202` 状态同步与 Mac 版共用同一套协议。实机测试清单见 `android/README.md`。

## 快速拿到协议（比手机抓包更可靠）

```bash
# 先在 Mac 微信里打开一次「万物亿联」小程序，让它缓存 wxapkg
python3 capture/unpack_wxapkg.py --scan --dir "$HOME/Library/Containers/com.tencent.xinWeChat/Data/Documents/app_data/radium/Applet/packages"
python3 capture/unpack_wxapkg.py --appid wxc909fb35091c2bbe --dir "$HOME/Library/Containers/com.tencent.xinWeChat/Data/Documents/app_data/radium/Applet/packages"
```

解包结果在 `capture/out/wxapkg/`，指令表见 `commands_from_pkg.md`，协议结论见 `docs/protocol.md`。

补充工具：`capture/analyze_stacklog.py` 分析 OPPO/一加协议栈文本日志（GATT 句柄、CCCD、写入时间线）。

灯端零改动、不依赖云端。BLE 单连接：Mac 控制时手机小程序要先断开。

## 仓库说明

原始蓝牙日志、小程序包及其解包结果、构建产物和本地配置不会提交。请在分享自己的抓包文件前检查其中的设备标识和个人信息。项目目前尚未指定开源许可证。
