import AppKit
import CoreBluetooth
import Foundation

let resultPath = "/tmp/aq_native_result.txt"

func wlog(_ s: String) {
    let line = s + "\n"
    if let h = FileHandle(forWritingAtPath: resultPath) {
        h.seekToEndOfFile()
        h.write(line.data(using: .utf8)!)
        h.closeFile()
    } else {
        try? line.write(toFile: resultPath, atomically: true, encoding: .utf8)
    }
}

func hex(_ data: Data) -> String {
    data.map { String(format: "%02X", $0) }.joined(separator: " ")
}

final class BLE: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    var central: CBCentralManager!
    var peripheral: CBPeripheral?
    var writeChar: CBCharacteristic?
    var notifyChar: CBCharacteristic?
    var found: [CBPeripheral] = []
    var done = false

    func start() {
        central = CBCentralManager(delegate: self, queue: .main)
    }

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        wlog("CBManager state = \(c.state.rawValue)  (5 = poweredOn)")
        if c.state == .poweredOn {
            wlog("开始扫描 6 秒 ...")
            c.scanForPeripherals(withServices: nil, options: nil)
            DispatchQueue.main.asyncAfter(deadline: .now() + 6) { [weak self] in self?.pick() }
        } else if c.state == .unauthorized {
            wlog("蓝牙未授权：请在系统弹窗点「允许」")
        } else if c.state == .poweredOff {
            wlog("蓝牙已关闭")
        }
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        if found.contains(where: { $0.identifier == p.identifier }) { return }
        found.append(p)
        let n = p.name ?? (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? "(无名)"
        wlog("发现: \(p.identifier.uuidString)  \(n)  rssi=\(RSSI)")
    }

    func pick() {
        central.stopScan()
        let hints = ["0335", "aqua", "light", "led", "lby", "lfhs", "is"]
        let target = found.first(where: { p in
            hints.contains(where: { (p.name ?? "").lowercased().contains($0) })
        }) ?? found.first
        guard let t = target else { wlog("没有发现任何 BLE 设备"); finish(); return }
        peripheral = t
        wlog("连接 \(t.identifier.uuidString)  \(t.name ?? "-")")
        central.connect(t, options: nil)
    }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        wlog("已连接，发现服务 ...")
        p.delegate = self
        p.discoverServices(nil)
    }

    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        wlog("连接失败: \(error?.localizedDescription ?? "未知")（手机小程序可能仍占用连接）")
        finish()
    }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let svcs = p.services, !svcs.isEmpty else {
            wlog("无服务: \(error?.localizedDescription ?? "")"); finish(); return
        }
        for s in svcs {
            wlog("service \(s.uuid.uuidString)")
            p.discoverCharacteristics(nil, for: s)
        }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        for ch in s.characteristics ?? [] {
            wlog("  char \(ch.uuid.uuidString) props=\(ch.properties.rawValue)")
            if writeChar == nil && (ch.properties.contains(.write) || ch.properties.contains(.writeWithoutResponse)) {
                writeChar = ch
            }
            if notifyChar == nil && (ch.properties.contains(.notify) || ch.properties.contains(.indicate)) {
                notifyChar = ch
            }
        }
        if let n = notifyChar, !n.isNotifying { p.setNotifyValue(true, for: n) }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in self?.sendCommands() }
    }

    func sendCommands() {
        guard let w = writeChar, let p = peripheral else {
            wlog("没有找到可写特征"); finish(); return
        }
        wlog("write char = \(w.uuid.uuidString)")
        let frames: [(String, [UInt8])] = [
            ("5011 查询产品信息", [0xFE, 0x01, 0x00, 0x02, 0x50, 0x11]),
            ("3004 查询当前状态", [0xFE, 0x01, 0x00, 0x02, 0x30, 0x04]),
            ("3203 A1 01 开灯", [0xFE, 0x01, 0x00, 0x04, 0x32, 0x03, 0xA1, 0x01]),
        ]
        for (i, item) in frames.enumerated() {
            DispatchQueue.main.asyncAfter(deadline: .now() + Double(i) * 0.8) { [weak self] in
                guard let self = self else { return }
                let data = Data(item.1)
                wlog("-> \(item.0): \(hex(data))")
                let t: CBCharacteristicWriteType = w.properties.contains(.write) ? .withResponse : .withoutResponse
                p.writeValue(data, for: w, type: t)
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { [weak self] in self?.finish() }
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        if let d = ch.value { wlog("<- \(ch.uuid.uuidString): \(hex(d))") }
    }

    func peripheral(_ p: CBPeripheral, didWriteValueFor ch: CBCharacteristic, error: Error?) {
        if let e = error { wlog("写入失败: \(e.localizedDescription)") }
    }

    func finish() {
        if done { return }
        done = true
        if let p = peripheral { central.cancelPeripheralConnection(p) }
        wlog("=== 完成 ===")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { NSApp.terminate(nil) }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    var ble: BLE!
    func applicationDidFinishLaunching(_ n: Notification) {
        let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 440, height: 130),
                         styleMask: [.titled], backing: .buffered, defer: false)
        w.title = "AquaLight 蓝牙验证"
        let t = NSTextField(labelWithString: "正在连接水族灯…\n若系统弹出蓝牙授权，请点「允许」。")
        t.frame = NSRect(x: 20, y: 30, width: 400, height: 60)
        t.maximumNumberOfLines = 2
        w.contentView?.addSubview(t)
        w.center()
        w.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        try? "=== AquaLight native BLE test ===\n".write(toFile: resultPath, atomically: true, encoding: .utf8)
        ble = BLE()
        ble.start()
        for i in 1...36 {
            DispatchQueue.main.asyncAfter(deadline: .now() + Double(i) * 5) { [weak self] in
                guard let b = self?.ble, !b.done else { return }
                wlog("等待中 \(i * 5)s  state=\(b.central.state.rawValue)  (5=可用, 3=未授权)")
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 185) { [weak self] in self?.ble.finish() }
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
