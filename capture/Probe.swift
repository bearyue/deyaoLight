import AppKit
import CoreBluetooth
import Foundation

/// One-shot protocol probe: send candidate 3203 frames, query 3004 after each,
/// and log which byte of the 3202 state frame changes.

let logPath = "/tmp/aq_probe.log"

func wlog(_ s: String) {
    let line = s + "\n"
    if let h = FileHandle(forWritingAtPath: logPath) {
        h.seekToEndOfFile()
        h.write(line.data(using: .utf8)!)
        h.closeFile()
    } else {
        try? line.write(toFile: logPath, atomically: true, encoding: .utf8)
    }
}

func hex(_ data: Data) -> String {
    data.map { String(format: "%02X", $0) }.joined(separator: " ")
}

func frame(_ cmd: [UInt8], _ data: [UInt8] = []) -> Data {
    var b: [UInt8] = [0xFE, 0x01]
    let n = cmd.count + data.count
    b.append(UInt8((n >> 8) & 0xFF))
    b.append(UInt8(n & 0xFF))
    b.append(contentsOf: cmd)
    b.append(contentsOf: data)
    return Data(b)
}

let query = frame([0x30, 0x04])
func cmd(_ address: UInt8, _ values: [UInt8]) -> Data {
    frame([0x32, 0x03], [address] + values)
}

let steps: [(String, Data?)] = [
    ("基线", nil),
    ("场景1金龙", cmd(0xC1, [0x01])),
    ("场景2绿皮", cmd(0xC1, [0x02])),
    ("场景3锦鲤", cmd(0xC1, [0x03])),
    ("场景4红龙", cmd(0xC1, [0x04])),
    ("场景5金鱼", cmd(0xC1, [0x05])),
    ("场景6鹦鹉", cmd(0xC1, [0x06])),
    ("场景7雷龙", cmd(0xC1, [0x07])),
    ("场景8水草", cmd(0xC1, [0x08])),
    ("场景9海水", cmd(0xC1, [0x09])),
    ("场景10日落", cmd(0xC1, [0x0A])),
    ("场景11溪流", cmd(0xC1, [0x0B])),
]

final class Probe: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    var central: CBCentralManager!
    var peripheral: CBPeripheral?
    var writeChar: CBCharacteristic?
    var notifyChar: CBCharacteristic?
    var rx = Data()
    var index = 0

    let serviceUUID = CBUUID(string: "FA879AF4-D601-420C-B2B4-07FFB528DDE3")
    let writeUUID = CBUUID(string: "B02EAEAA-F6BC-4A7E-BC94-F7B7FC8DED0B")
    let notifyUUID = CBUUID(string: "10E2FDE2-D7FE-4845-B3F3-A32010EBB095")

    func start() {
        central = CBCentralManager(delegate: self, queue: .main)
        wlog("=== 探针启动 ===")
    }

    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn {
            wlog("蓝牙就绪，扫描 LBY003")
            c.scanForPeripherals(withServices: nil, options: nil)
        } else {
            wlog("蓝牙状态 \(c.state.rawValue)")
        }
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral,
                        advertisementData: [String: Any], rssi: NSNumber) {
        let advName = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? ""
        let name = p.name ?? advName
        let upper = name.uppercased()
        wlog("候选: \(name) | \(p.identifier.uuidString) | rssi=\(rssi)")
        guard upper.contains("LBY") || upper.contains("AQUA") ||
              p.identifier.uuidString == "D6E01477-4D2D-8556-5CEB-328E3C8F2AF7" else { return }
        guard peripheral == nil else { return }
        c.stopScan()
        peripheral = p
        wlog("连接 \(name)")
        c.connect(p, options: nil)
    }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) {
        p.delegate = self
        p.discoverServices(nil)
    }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        for s in p.services ?? [] { p.discoverCharacteristics(nil, for: s) }
    }

    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        for ch in s.characteristics ?? [] {
            if ch.uuid == writeUUID { writeChar = ch }
            if ch.uuid == notifyUUID { notifyChar = ch }
        }
        if let n = notifyChar, !n.isNotifying { p.setNotifyValue(true, for: n) }
        if writeChar != nil {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in self?.runNext() }
        }
    }

    func peripheral(_ p: CBPeripheral, didUpdateValueFor ch: CBCharacteristic, error: Error?) {
        guard let d = ch.value else { return }
        rx.append(d)
        while rx.count >= 4 {
            let b = [UInt8](rx)
            if b[0] != 0xFE || b[1] != 0x01 { rx.removeFirst(); continue }
            let len = (Int(b[2]) << 8) | Int(b[3])
            let total = 4 + len
            if rx.count < total { return }
            let f = Data(rx.prefix(total))
            rx.removeFirst(total)
            handle(f)
        }
    }

    private func handle(_ f: Data) {
        let b = [UInt8](f)
        guard b.count >= 6 else { return }
        let current = steps[min(index, steps.count - 1)].0
        if b[4] == 0x32 && b[5] == 0x02 {
            wlog("STATE | \(current) | \(hex(Data(b.dropFirst(6))))")
        } else {
            wlog("REPLY | \(current) | \(hex(f))")
        }
    }

    private func write(_ d: Data, label: String) {
        guard let p = peripheral, let ch = writeChar else { return }
        wlog("SEND | \(label) | \(hex(d))")
        p.writeValue(d, for: ch, type: .withResponse)
    }

    private func runNext() {
        if index >= steps.count {
            wlog("=== 探针完成 ===")
            if let p = peripheral { central.cancelPeripheralConnection(p) }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { NSApp.terminate(nil) }
            return
        }
        let (name, payload) = steps[index]
        if let p = payload { write(p, label: name) }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.32) { [weak self] in
            self?.write(query, label: "查询状态")
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in
            guard let s = self else { return }
            s.index += 1
            s.runNext()
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    let probe = Probe()
    func applicationDidFinishLaunching(_ n: Notification) {
        let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 360, height: 100),
                         styleMask: [.titled], backing: .buffered, defer: false)
        w.title = "AquaLight 协议探测"
        w.center()
        w.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        try? "".write(toFile: logPath, atomically: true, encoding: .utf8)
        probe.start()
        DispatchQueue.main.asyncAfter(deadline: .now() + 75) { NSApp.terminate(nil) }
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
