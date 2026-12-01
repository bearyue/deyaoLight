import Foundation
import CoreBluetooth

final class BLEController: NSObject, ObservableObject,
                           CBCentralManagerDelegate, CBPeripheralDelegate {

    @Published var connected = false
    @Published var powerOn = false
    @Published var status = "初始化…"
    @Published var lastEvent = ""
    @Published var brightness: Double = 10          // 1...10
    @Published var red: Double = 200
    @Published var green: Double = 176
    @Published var blue: Double = 67
    @Published var selectedScene = 0
    @Published var onHour = 0
    @Published var onMinute = 0
    @Published var offHour = 0
    @Published var offMinute = 0
    @Published var timerEnabled = false
    @Published var customHex = ""
    @Published var stateSummary = "等待状态…"

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var writeChar: CBCharacteristic?
    private var notifyChar: CBCharacteristic?
    private var rx = Data()
    private let logPath = "/tmp/aqualight_app.log"

    private let serviceUUID = CBUUID(string: "FA879AF4-D601-420C-B2B4-07FFB528DDE3")
    private let writeUUID = CBUUID(string: "B02EAEAA-F6BC-4A7E-BC94-F7B7FC8DED0B")
    private let notifyUUID = CBUUID(string: "10E2FDE2-D7FE-4845-B3F3-A32010EBB095")

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
        log("App 启动，等待蓝牙")
    }

    // MARK: - Logging

    func log(_ message: String) {
        let stamp = ISO8601DateFormatter().string(from: Date())
        let line = "[\(stamp)] \(message)\n"
        if let handle = FileHandle(forWritingAtPath: logPath) {
            handle.seekToEndOfFile()
            handle.write(line.data(using: .utf8) ?? Data())
            handle.closeFile()
        } else {
            try? line.write(toFile: logPath, atomically: true, encoding: .utf8)
        }
        DispatchQueue.main.async { [weak self] in self?.lastEvent = message }
    }

    // MARK: - CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ manager: CBCentralManager) {
        switch manager.state {
        case .poweredOn:
            status = "扫描水族灯…"
            log("蓝牙就绪 (state=5)，开始扫描")
            manager.scanForPeripherals(withServices: nil,
                                       options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        case .unauthorized:
            status = "蓝牙未授权"
            log("蓝牙未授权：请在系统偏好设置里允许本 App")
        case .poweredOff:
            status = "蓝牙已关闭"
        default:
            status = "蓝牙状态 \(manager.state.rawValue)"
        }
    }

    func centralManager(_ manager: CBCentralManager, didDiscover device: CBPeripheral,
                        advertisementData: [String: Any], rssi: NSNumber) {
        let advName = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? ""
        let name = device.name ?? advName
        let hint = name.uppercased()
        guard hint.contains("LBY") || hint.contains("AQUA") || name.contains("水族") else { return }
        log("发现 \(name) \(device.identifier.uuidString) rssi=\(rssi)")
        manager.stopScan()
        peripheral = device
        status = "连接中…"
        manager.connect(device, options: nil)
    }

    func centralManager(_ manager: CBCentralManager, didConnect device: CBPeripheral) {
        connected = true
        status = "已连接 · 读取 GATT"
        log("已连接 \(device.name ?? "-")")
        device.delegate = self
        device.discoverServices(nil)
    }

    func centralManager(_ manager: CBCentralManager, didFailToConnect device: CBPeripheral, error: Error?) {
        connected = false
        status = "连接失败"
        log("连接失败: \(error?.localizedDescription ?? "未知")（小程序可能仍占用连接）")
    }

    func centralManager(_ manager: CBCentralManager, didDisconnectPeripheral device: CBPeripheral, error: Error?) {
        connected = false
        powerOn = false
        status = "已断开"
        log("连接断开")
    }

    // MARK: - CBPeripheralDelegate

    func peripheral(_ device: CBPeripheral, didDiscoverServices error: Error?) {
        for service in device.services ?? [] {
            log("service \(service.uuid.uuidString)")
            device.discoverCharacteristics(nil, for: service)
        }
    }

    func peripheral(_ device: CBPeripheral, didDiscoverCharacteristicsFor service: CBService,
                    error: Error?) {
        for ch in service.characteristics ?? [] {
            if ch.uuid == writeUUID {
                writeChar = ch
            } else if writeChar == nil &&
                        (ch.properties.contains(.write) || ch.properties.contains(.writeWithoutResponse)) {
                writeChar = ch
            }
            if ch.uuid == notifyUUID {
                notifyChar = ch
            } else if notifyChar == nil &&
                        (ch.properties.contains(.notify) || ch.properties.contains(.indicate)) {
                notifyChar = ch
            }
        }
        if let notify = notifyChar, !notify.isNotifying {
            device.setNotifyValue(true, for: notify)
            log("订阅通知 \(notify.uuid.uuidString)")
        }
        guard writeChar != nil else { return }
        log("GATT 就绪，写入特征 \(writeChar!.uuid.uuidString)")
        write(LampProtocol.queryInfo, label: "5011 查询产品信息")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in self?.refresh() }
    }

    func peripheral(_ device: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard let data = characteristic.value else { return }
        log("<- \(LampProtocol.hex(data))")
        consume(data)
    }

    func peripheral(_ device: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        if let error = error { log("写入失败: \(error.localizedDescription)") }
    }

    // MARK: - Reassembly + state parsing

    private func consume(_ chunk: Data) {
        rx.append(chunk)
        while rx.count >= 4 {
            let bytes = [UInt8](rx)
            if bytes[0] != 0xFE || bytes[1] != 0x01 {
                rx.removeFirst()
                continue
            }
            let length = (Int(bytes[2]) << 8) | Int(bytes[3])
            let total = 4 + length
            if rx.count < total { return }
            let frame = Data(rx.prefix(total))
            rx.removeFirst(total)
            handle(frame)
        }
    }

    private func handle(_ frame: Data) {
        let b = [UInt8](frame)
        guard b.count >= 6 else { return }
        if b[4] == 0x32 && b[5] == 0x02 {
            let payload = Data(b.dropFirst(6))
            guard let state = LampProtocol.parseState(payload) else {
                log("3202 状态帧长度不足: \(LampProtocol.hex(payload))")
                return
            }
            powerOn = state.power
            brightness = Double(max(1, min(10, state.brightness)))
            red = Double(state.red)
            green = Double(state.green)
            blue = Double(state.blue)
            onHour = state.onHour
            onMinute = state.onMinute
            offHour = state.offHour
            offMinute = state.offMinute
            timerEnabled = !(state.onHour == 0 && state.onMinute == 0 &&
                             state.offHour == 0 && state.offMinute == 0)
            if state.scene >= 1 && state.scene <= 11 { selectedScene = state.scene }
            status = state.power ? "已连接 · 开" : "已连接 · 关"
            stateSummary = "亮度 \(state.brightness) · 开 \(LampProtocol.timeString(state.onHour, state.onMinute)) · 关 \(LampProtocol.timeString(state.offHour, state.offMinute))"
            log("状态 3202: 电源 \(state.power ? "开" : "关"), 场景 \(state.scene), 亮度 \(state.brightness), RGB \(state.red)/\(state.green)/\(state.blue), 定时 \(stateSummary)")
        } else if b[4] == 0x50 && b[5] == 0x12 {
            log("产品信息 (5012)")
        }
    }

    // MARK: - Commands

    func write(_ data: Data, label: String) {
        guard let device = peripheral, let ch = writeChar, device.state == .connected else {
            log("未连接，忽略 \(label)")
            return
        }
        log("-> \(label): \(LampProtocol.hex(data))")
        let type: CBCharacteristicWriteType = ch.properties.contains(.write)
            ? .withResponse : .withoutResponse
        device.writeValue(data, for: ch, type: type)
    }

    /// Query 3004 so the UI (RGB / brightness / timer) follows the real device state.
    func refresh(after delay: Double = 0.35) {
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            self?.write(LampProtocol.queryState, label: "3004 查询状态")
        }
    }

    func setPower(_ on: Bool) {
        powerOn = on
        write(LampProtocol.power(on), label: on ? "开灯" : "关灯")
        refresh(after: 0.4)
    }

    func setScene(_ index: Int) {
        selectedScene = index
        write(LampProtocol.scene(index), label: "场景 \(index)")
        refresh(after: 0.5)
    }

    /// Leave the scene selection and use the RGB sliders directly.
    func setManualColorMode() {
        selectedScene = 0
        log("手动颜色模式")
    }

    func setBrightness(_ value: Int) {
        write(LampProtocol.brightness(value), label: "亮度 \(value)")
        refresh(after: 0.5)
    }

    func setRGB(r: Int, g: Int, b: Int) {
        let frames = LampProtocol.rgbFrames(r: r, g: g, b: b)
        for (i, frame) in frames.enumerated() {
            DispatchQueue.main.asyncAfter(deadline: .now() + Double(i) * 0.12) { [weak self] in
                self?.write(frame, label: "RGB 通道 \(i + 1)")
            }
        }
        refresh(after: 0.7)
    }

    func setTimer() {
        write(LampProtocol.timer(onHour: onHour, onMinute: onMinute,
                                 offHour: offHour, offMinute: offMinute),
              label: "定时 \(LampProtocol.timeString(onHour, onMinute))-\(LampProtocol.timeString(offHour, offMinute))")
        timerEnabled = true
        refresh(after: 0.6)
    }

    func setTimerOff() {
        write(LampProtocol.timerOff(), label: "关闭定时")
        timerEnabled = false
        refresh(after: 0.5)
    }

    func sendCustom() {
        guard let data = LampProtocol.parseHex(customHex) else {
            log("自定义帧格式无效: \(customHex)")
            return
        }
        write(data, label: "自定义帧")
        refresh(after: 0.6)
    }

    func rescan() {
        guard central.state == .poweredOn else { status = "蓝牙不可用"; return }
        if let device = peripheral { central.cancelPeripheralConnection(device) }
        peripheral = nil
        writeChar = nil
        notifyChar = nil
        rx = Data()
        connected = false
        status = "重新扫描…"
        log("重新扫描")
        central.scanForPeripherals(withServices: nil,
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    func disconnect() {
        if let device = peripheral { central.cancelPeripheralConnection(device) }
        connected = false
        status = "已断开"
    }
}
