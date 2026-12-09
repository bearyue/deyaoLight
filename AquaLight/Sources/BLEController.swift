import Foundation
import CoreBluetooth

final class BLEController: NSObject, ObservableObject,
                           CBCentralManagerDelegate, CBPeripheralDelegate {

    @Published var connected = false
    @Published var connecting = false
    @Published var refreshing = false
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
    @Published var customHex = ""
    @Published var stateSummary = "等待状态…"

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var writeChar: CBCharacteristic?
    private var notifyChar: CBCharacteristic?
    private var rx = Data()
    private var scanTimeout: DispatchWorkItem?
    private var connectionTimeout: DispatchWorkItem?
    private var refreshTimeout: DispatchWorkItem?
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
            rescan()
        case .unauthorized:
            clearSession()
            status = "蓝牙未授权"
            log("蓝牙未授权：请在系统偏好设置里允许本 App")
        case .poweredOff:
            clearSession()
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
        guard connecting, peripheral == nil,
              hint.contains("LBY") || hint.contains("AQUA") || name.contains("水族") else { return }
        log("发现 \(name) \(device.identifier.uuidString) rssi=\(rssi)")
        manager.stopScan()
        scanTimeout?.cancel()
        peripheral = device
        status = "正在连接 \(name)…"
        manager.connect(device, options: nil)
        let timeout = DispatchWorkItem { [weak self, weak device] in
            guard let self = self, let device = device, device === self.peripheral, !self.connected else { return }
            self.failConnection("连接超时，请重试")
        }
        connectionTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: timeout)
    }

    func centralManager(_ manager: CBCentralManager, didConnect device: CBPeripheral) {
        guard device === peripheral else { manager.cancelPeripheralConnection(device); return }
        status = "正在查找设备服务…"
        log("已连接 \(device.name ?? "-")")
        device.delegate = self
        device.discoverServices(nil)
    }

    func centralManager(_ manager: CBCentralManager, didFailToConnect device: CBPeripheral, error: Error?) {
        guard device === peripheral else { return }
        failConnection("连接失败，请靠近水族灯后重试")
        log("连接失败: \(error?.localizedDescription ?? "未知")（小程序可能仍占用连接）")
    }

    func centralManager(_ manager: CBCentralManager, didDisconnectPeripheral device: CBPeripheral, error: Error?) {
        guard device === peripheral else { return }
        let message = connected ? "连接已断开，请重新扫描" : "连接失败，请重试"
        clearSession()
        status = message
        log("连接断开")
    }

    // MARK: - CBPeripheralDelegate

    func peripheral(_ device: CBPeripheral, didDiscoverServices error: Error?) {
        guard device === peripheral else { return }
        guard error == nil, let services = device.services, !services.isEmpty else {
            failConnection("未能读取设备服务，请重试")
            return
        }
        for service in services {
            log("service \(service.uuid.uuidString)")
            device.discoverCharacteristics(nil, for: service)
        }
    }

    func peripheral(_ device: CBPeripheral, didDiscoverCharacteristicsFor service: CBService,
                    error: Error?) {
        guard device === peripheral else { return }
        if error != nil { failConnection("未能读取设备特征，请重试"); return }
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
        guard writeChar != nil, let notify = notifyChar, !notify.isNotifying else { return }
        device.setNotifyValue(true, for: notify)
        log("订阅通知 \(notify.uuid.uuidString)")
    }

    func peripheral(_ device: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard device === peripheral, characteristic === notifyChar else { return }
        guard error == nil, characteristic.isNotifying else {
            failConnection("无法接收设备状态，请重试")
            return
        }
        status = "正在读取灯光状态…"
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
            guard let self = self, device === self.peripheral, characteristic.isNotifying else { return }
            self.write(LampProtocol.queryInfo, label: "5011 查询产品信息")
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [weak self] in
                guard let self = self, device === self.peripheral, characteristic.isNotifying else { return }
                self.write(LampProtocol.syncClock(), label: "5001 同步灯具时间")
                self.refresh()
            }
        }
    }

    func peripheral(_ device: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard device === peripheral, characteristic === notifyChar,
              error == nil, let data = characteristic.value else { return }
        log("<- \(LampProtocol.hex(data))")
        consume(data)
    }

    func peripheral(_ device: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard device === peripheral else { return }
        if let error = error {
            log("写入失败: \(error.localizedDescription)")
            if refreshing { refreshing = false; refreshTimeout?.cancel() }
            status = "写入失败，请重试"
        }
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
            let initial = !connected
            let wasRefreshing = refreshing
            connected = true
            connecting = false
            refreshing = false
            connectionTimeout?.cancel()
            refreshTimeout?.cancel()
            powerOn = state.power
            brightness = Double(max(1, min(10, state.brightness)))
            red = Double(state.red)
            green = Double(state.green)
            blue = Double(state.blue)
            onHour = state.onHour
            onMinute = state.onMinute
            offHour = state.offHour
            offMinute = state.offMinute
            if state.scene >= 1 && state.scene <= 11 { selectedScene = state.scene }
            if initial { status = "连接成功" }
            else if wasRefreshing { status = "状态已刷新" }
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
        let session = peripheral
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self = self, let session = session, session === self.peripheral else { return }
            self.write(LampProtocol.queryState, label: "3004 查询状态")
        }
    }

    func refreshStatus() {
        guard connected, peripheral != nil else {
            status = "未连接，请重新扫描"
            return
        }
        guard !refreshing else { return }
        refreshing = true
        status = "正在刷新灯光状态…"
        let session = peripheral
        let timeout = DispatchWorkItem { [weak self] in
            guard let self = self, self.refreshing, session === self.peripheral else { return }
            self.refreshing = false
            self.status = "刷新超时，请重试"
        }
        refreshTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 5, execute: timeout)
        write(LampProtocol.queryState, label: "3004 手动刷新")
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
        refresh(after: 0.6)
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
        guard !connecting else { return }
        clearSession()
        connecting = true
        status = "正在扫描水族灯…"
        central.scanForPeripherals(withServices: nil,
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        let timeout = DispatchWorkItem { [weak self] in
            guard let self = self, self.connecting, self.peripheral == nil else { return }
            self.clearSession()
            self.status = "未发现水族灯，请靠近后重试"
        }
        scanTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: timeout)
    }

    func disconnect() {
        clearSession()
        status = "已断开，请重新扫描"
    }

    private func failConnection(_ message: String) {
        clearSession()
        status = message
    }

    private func clearSession() {
        scanTimeout?.cancel()
        connectionTimeout?.cancel()
        refreshTimeout?.cancel()
        central?.stopScan()
        let oldDevice = peripheral
        peripheral = nil
        if let oldDevice = oldDevice { central?.cancelPeripheralConnection(oldDevice) }
        writeChar = nil
        notifyChar = nil
        rx = Data()
        connected = false
        connecting = false
        refreshing = false
    }
}
