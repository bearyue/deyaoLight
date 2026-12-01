# 万物亿联小程序 BLE 协议（已由 Mac 实测验证）

## 来源与方法

- 小程序包来自本机微信缓存；原始包和解包内容不包含在仓库中。
- 格式：Mac 微信 `V1MMWX` 加密 wxapkg（PBKDF2-HMAC-SHA1(appid, `saltiest`, 1000) → AES-256-CBC 解前 1024B，IV=`the iv: 16 bytes`；去 1 字节 PKCS7 padding；尾部 XOR `ord(appid[-2])=0x62`）
- 已解密并解包 **150 个文件** 到 `capture/out/wxapkg/__APP__/`，工具 `capture/unpack_wxapkg.py`
- 交叉印证：[安卓协议栈文本日志分析](stacklog-findings.md)
- **最终验证：Mac 原生 CoreBluetooth 程序 `capture/AquaLightNative.swift` 实际连接灯并收发指令成功**

## 一、帧格式（确凿）

所有控制指令经 `app.js` 的 `sendData(hexString)` → `wx.writeBLECharacteristicValue`：

```js
sendCMD(cmd, data) {
  sendData("fe01" + format2Byte((cmd.length + data.length) / 2) + cmd + data)
}
```

```
FE 01 | LEN (2 字节) | CMD (2 字节) | DATA (N 字节)
LEN = CMD + DATA 的字节数（不含 FE 01 与 LEN 自身）
```

| 调用 | 实际字节 |
|---|---|
| `sendCMD("5011","")` | `FE 01 00 02 50 11` |
| `sendCMD("3004","")` | `FE 01 00 02 30 04` |
| `sendCMD("3203","a101")` | `FE 01 00 04 32 03 A1 01` |

回包同格式；`recvData` 按 `fe01` + LEN 组包，`recvDataDeal` 取 `CMD = data.slice(8,12)`。
⚠️ **回包会分片**：MTU 限制下 `5012` 拆成 20 字节 + 3 字节两帧，接收端必须按 LEN 拼接。

## 二、GATT（Mac 实测）

小程序是动态发现：遍历 service，取第一个 `properties.write` 特征 + 第一个 `notify/indicate` 特征，对 notify 特征写 CCCD `0x0100`。Mac 端照抄即可。

| 项 | 值（实测） |
|---|---|
| 设备名 / productId | `LBY003` |
| Service UUID | `FA879AF4-D601-420C-B2B4-07FFB528DDE3` |
| 写入特征 UUID | `B02EAEAA-F6BC-4A7E-BC94-F7B7FC8DED0B`（props=8, Write With Response） |
| 通知特征 UUID | `10E2FDE2-D7FE-4845-B3F3-A32010EBB095`（props=18, Notify+Read） |
| ATT handle（安卓日志） | `0x0003` 写入 / `0x0005` 通知 / `0x0006` CCCD |

## 三、这次做的两个动作（全部验证通过）

### 初始化连接

| 时刻 | 指令 | 来源 |
|---|---|---|
| 20:55:06.525 | CCCD ← `0x0100` | `wx.notifyBLECharacteristicValueChange` |
| 20:55:07.035 | `FE 01 0002 5011` | `notifySuccess()`：sleep(500) 后查产品信息 |
| 20:55:07.184 | `FE 01 0009 5001 <时间 7B>` | 再 sleep(100) 后同步时间 |
| 20:55:07.761 | `FE 01 0002 3004` | 页面 `onShow` 查询状态 |

`initPack()` 只清空接收缓冲，不发包。日志 07.035→07.184 的 **149ms** 正好对应 `sleep(100)`。

### 开关

`aquariumSwitch` → `uartSwitch`：`a = format1Byte(id)`（电源按钮 `id="a1"`），
`s = (1 ^ b[a]).toString(16)`（取反当前状态），`sendCMD("3203", a + s)`。

| 动作 | 指令 |
|---|---|
| 开 | `FE 01 00 04 32 03 A1 01` |
| 关 | `FE 01 00 04 32 03 A1 00` |

⚠️ 代码发的是**目标状态**（不是 toggle 帧），但 UI 靠 `b[a]` 决定发 00 还是 01，
所以 Mac 端要自己维护状态，或先发 `3004` 读回 `3202` 状态再决定。

## 四、Mac 端实测日志（2026-11-22 22:0x）

用 `capture/AquaLightNative.swift` 编译的原生 App（`capture/AquaLightRunner.app`）实际执行：

```
CBManager state = 5 (poweredOn)
发现: D6E01477-...  LBY003  rssi=-54
已连接，发现服务 ...
service FA879AF4-D601-420C-B2B4-07FFB528DDE3
  char B02EAEAA-...  props=8        <- 写入
  char 10E2FDE2-...  props=18       <- 通知

-> 5011 查询产品信息: FE 01 00 02 50 11
<- FE 01 00 10 50 12 02 07 4C 42 59 30 30 33 06 31 2E 30   (分片 1)
<- 2E 31 00                                                  (分片 2)
   拼接 => 5012, productId "LBY003", 软件版本 "1.0.1"

-> 3004 查询当前状态: FE 01 00 02 30 04
<- FE 01 00 0D 32 02 00 00 05 0A 00 00 00 00 C8 B0 43        (状态 00)

-> 3203 A1 01 开灯: FE 01 00 04 32 03 A1 01
<- FE 01 00 0D 32 02 01 00 05 0A 00 00 00 00 C8 B0 43        (状态变为 01 ✅)
```

**结论：协议、UUID、开关指令全部验证通过，Mac 已能控制这盏灯。**
（验证时发送的是开灯指令，灯当前处于开启状态；关灯发 `FE 01 00 04 32 03 A1 00`。）

## 五、完整指令表（真机逐条验证）

用 `capture/Probe.swift` 逐条发帧、再发 `3004` 查询，对比 `3202` 状态帧字节变化得到：

| 功能 | 帧（DATA 部分） | 验证结果 |
|---|---|---|
| 开 / 关 | `3203 A1 01` / `3203 A1 00` | 状态 [0] 在 00/01 间切换 |
| 亮度 1–10 | `3203 D1 NN` | `D1 03`→[3]=03，`D1 0A`→[3]=0A |
| 场景 1–11 | `3203 C1 NN` | [2] 变为场景号，且 [8..10] RGB 同步变化 |
| RGB | `3203 D6 RR GG BB` | FF0000 / 00FF00 / 0000FF / C8B043 精确生效 |
| 定时 | `3203 D2 <开时><开分><关时><关分><重复>` | [4..7] = 08 1E 14 1E（08:30 / 20:30） |
| 关闭定时 | `3203 D2 00 00 00 00 00` | [4..7] 全部归零（单字节 `D2 00` 清不干净） |
| 查询状态 | `3004` | 回 `3202` |
| 查询产品 | `5011` | 回 `5012`（分片） |

**`3202` 状态帧 DATA（11 字节）布局**：

```
[0] 电源(00/01)  [1] 保留  [2] 场景(01..0B)  [3] 亮度(01..0A)
[4] 开灯时  [5] 开灯分  [6] 关灯时  [7] 关灯分
[8] R  [9] G  [10] B
```

场景预设色实测（`3202` 回包 [8..10]）：

| 场景 | RGB |
|---|---|
| 1 金龙 | `C6 C6 34` |
| 2 绿皮 | `C8 C8 72` |
| 3 锦鲤 | `C8 A0 A0` |
| 4 红龙 | `C8 8C 46` |
| 5 金鱼 | `C8 B0 43` |
| 6 鹦鹉 | `C8 8C 46` |
| 7 雷龙 | `B4 C8 72` |
| 8 水草 | `A0 C8 A0` |
| 9 海水 | `50 8C C8` |
| 10 日落 | `96 46 1E` |
| 11 溪流 | `C8 B0 43` |

⚠️ 固件本身就有重复：**红龙(4) 与鹦鹉(6) 同为 `C8 8C 46`**，金鱼(5) 与溪流(11) 同为 `C8 B0 43`。
切换场景后设备自己改 RGB，所以 App 只需在写入后查询 `3004`，把状态同步回 UI 即可实现「选灯型 → RGB 实时联动」。

水族灯 productId 列表：`LBY001`（乐保鱼水族灯）、`LBY002`、`LBY003`（本机）、`LBY005`、`LFHS01`、`ZSH001`、`HZY001`。
WXML 条件：`productId ∈ {LBY001,LBY002,LBY003,LFHS01}` 时渲染 11 个场景 + 电源。

## 六、仍待确认（不影响使用）

- [ ] `5001` 时间同步的精确编码
- [ ] 定时重复掩码（星期位）的具体语义，当前默认 `1F`
- [ ] 设备端定时是否依赖 RTC，以及断电后是否保留

## 七、交付状态

**菜单栏 App 已构建并运行**：`AquaLight/build/AquaLight.app`（源码与构建方式见 `AquaLight/README.md`）。
macOS 12 兼容方案：`NSStatusItem` + `NSPopover` + SwiftUI 面板（不用 13+ 的 `MenuBarExtra`）。

启动日志 `/tmp/aqualight_app.log` 已验证完整链路：

```
蓝牙就绪 state=5 → 发现 LBY003 → 连接 → 订阅通知 → GATT 就绪
-> 5011 → <- 5012（两片，成功组包）
-> 3004 → <- 3202 01 ... → 状态同步为「开」
```

面板功能：电源（已实测）/ 11 场景 / 亮度 / RGB / 自定义帧 / 重扫 / 断开 / 退出。

`capture/verify_ble.py` 是 Python/bleak 版验证脚本；裸 `python3` 在 macOS 12 会因缺
`NSBluetoothAlwaysUsageDescription` 被 TCC abort，必须放进带声明的 App 包里跑。
原生验证程序 `AquaLightNative.swift` 与最终 App 共用同一套 CoreBluetooth 连接方式。
