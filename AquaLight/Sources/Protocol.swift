import Foundation

/// Frame format decoded from the "万物亿联" mini-program:
///   FE 01 | LEN(2B, big endian) | CMD(2B) | DATA
/// LEN counts CMD + DATA only. Replies use the same framing and may be split
/// across several BLE notifications, so the receiver must reassemble by LEN.
enum LampProtocol {
    static let deviceName = "LBY003"

    static func frame(_ cmd: [UInt8], _ data: [UInt8] = []) -> Data {
        var bytes: [UInt8] = [0xFE, 0x01]
        let len = cmd.count + data.count
        bytes.append(UInt8((len >> 8) & 0xFF))
        bytes.append(UInt8(len & 0xFF))
        bytes.append(contentsOf: cmd)
        bytes.append(contentsOf: data)
        return Data(bytes)
    }

    static let queryInfo = frame([0x50, 0x11])
    static let queryState = frame([0x30, 0x04])

    /// 5001 takes the local Gregorian date and time as 14 ASCII digits (yyyyMMddHHmmss).
    static func syncClock(at date: Date = Date(), timeZone: TimeZone = .current) -> Data {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = timeZone
        formatter.dateFormat = "yyyyMMddHHmmss"
        return frame([0x50, 0x01], Array(formatter.string(from: date).utf8))
    }

    /// Verified on hardware: 3203 + address a1 + target state (00/01).
    static func power(_ on: Bool) -> Data {
        frame([0x32, 0x03], [0xA1, on ? 0x01 : 0x00])
    }

    /// Scene buttons in the WXML: bindtap uartRadio, id "c1",
    /// condition uart.B2b03 == 1...11 (金龙=1 ... 溪流=11).
    static func scene(_ index: Int) -> Data {
        frame([0x32, 0x03], [0xC1, UInt8(max(1, min(11, index)))])
    }

    /// Verified on hardware: D1 + 1...10 changes state byte [3].
    static func brightness(_ value: Int) -> Data {
        frame([0x32, 0x03], [0xD1, UInt8(max(1, min(10, value)))])
    }

    /// Verified: D6 + R,G,B writes three consecutive registers (state bytes [8...10]).
    static func rgbFrames(r: Int, g: Int, b: Int) -> [Data] {
        [frame([0x32, 0x03], [0xD6, UInt8(r), UInt8(g), UInt8(b)])]
    }

    static func rgbCombined(r: Int, g: Int, b: Int) -> Data {
        rgbFrames(r: r, g: g, b: b)[0]
    }

    /// D2 + 开时/开分/关时/关分 writes state bytes [4...7].
    /// Hours and minutes are plain byte values (20 -> 0x14, 30 -> 0x1E).
    static func timer(onHour: Int, onMinute: Int, offHour: Int, offMinute: Int) -> Data {
        frame([0x32, 0x03], [0xD2, UInt8(onHour), UInt8(onMinute),
                             UInt8(offHour), UInt8(offMinute)])
    }

    static func timerOff() -> Data {
        timer(onHour: 0, onMinute: 0, offHour: 0, offMinute: 0)
    }

    static let scenes: [(String, String)] = [
        ("金龙", "Arowana"), ("绿皮", "Greenskin"), ("锦鲤", "Koi"),
        ("红龙", "Red arowana"), ("金鱼", "Goldfish"), ("鹦鹉", "Parrot"),
        ("雷龙", "Brontosaurus"), ("水草", "Waterweed"), ("海水", "Seawater"),
        ("日落", "Sunset"), ("溪流", "Stream"),
    ]

    /// 3202 state payload (11 bytes observed on hardware):
    ///   [0] power  [1] reserved  [2] scene  [3] brightness (1...10)
    ///   [4] onHour [5] onMinute  [6] offHour [7] offMinute
    ///   [8] R      [9] G         [10] B
    struct State {
        let power: Bool
        let scene: Int
        let brightness: Int
        let onHour: Int
        let onMinute: Int
        let offHour: Int
        let offMinute: Int
        let red: Int
        let green: Int
        let blue: Int
    }

    static func parseState(_ data: Data) -> State? {
        let b = [UInt8](data)
        guard b.count >= 11 else { return nil }
        return State(power: b[0] != 0,
                     scene: Int(b[2]), brightness: Int(b[3]),
                     onHour: Int(b[4]), onMinute: Int(b[5]),
                     offHour: Int(b[6]), offMinute: Int(b[7]),
                     red: Int(b[8]), green: Int(b[9]), blue: Int(b[10]))
    }

    static func timeString(_ h: Int, _ m: Int) -> String {
        String(format: "%02d:%02d", h, m)
    }

    static func hex(_ data: Data) -> String {
        data.map { String(format: "%02X", $0) }.joined(separator: " ")
    }

    static func parseHex(_ text: String) -> Data? {
        let cleaned = text.lowercased().replacingOccurrences(of: "0x", with: "")
            .filter { $0.isHexDigit }
        guard cleaned.count >= 8, cleaned.count % 2 == 0 else { return nil }
        var bytes = [UInt8]()
        var i = cleaned.startIndex
        while i < cleaned.endIndex {
            let j = cleaned.index(i, offsetBy: 2)
            guard let v = UInt8(cleaned[i..<j], radix: 16) else { return nil }
            bytes.append(v)
            i = j
        }
        return Data(bytes)
    }
}
