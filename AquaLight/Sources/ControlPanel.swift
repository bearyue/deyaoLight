import SwiftUI
import AppKit

private enum Theme {
    static let panelTop = Color(red: 0.965, green: 0.985, blue: 1.000)
    static let panelBottom = Color(red: 0.890, green: 0.940, blue: 0.985)
    static let card = Color.white.opacity(0.88)
    static let cardBorder = Color(red: 0.420, green: 0.620, blue: 0.780).opacity(0.20)
    static let aqua = Color(red: 0.080, green: 0.520, blue: 0.940)
    static let aquaLight = Color(red: 0.250, green: 0.680, blue: 1.000)
    static let green = Color(red: 0.120, green: 0.640, blue: 0.420)
    static let text = Color(red: 0.075, green: 0.155, blue: 0.235)
    static let secondary = Color(red: 0.300, green: 0.420, blue: 0.520)
    static let muted = Color(red: 0.480, green: 0.580, blue: 0.660)
    static let track = Color(red: 0.830, green: 0.895, blue: 0.945)
}

private extension Color {
    init(rgb: UInt32) {
        self.init(red: Double((rgb >> 16) & 0xFF) / 255,
                  green: Double((rgb >> 8) & 0xFF) / 255,
                  blue: Double(rgb & 0xFF) / 255)
    }
}

struct ControlPanel: View {
    @ObservedObject var ble: BLEController
    @State private var showAdvanced = false

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 6), count: 4)
    private let sceneColors: [Color] = [
        Color(rgb: 0xC6C634), Color(rgb: 0xC8C872), Color(rgb: 0xC8A0A0),
        Color(rgb: 0xC88C46), Color(rgb: 0xC8B043), Color(rgb: 0xC88C46),
        Color(rgb: 0xB4C872), Color(rgb: 0xA0C8A0), Color(rgb: 0x508CC8),
        Color(rgb: 0x96461E), Color(rgb: 0xC8B043),
    ]

    var body: some View {
        VStack(spacing: 10) {
            header
            sceneSection
            brightnessSection
            colorSection
            timerSection
            footer
        }
        .padding(12)
        .frame(width: 340)
        .background(
            LinearGradient(gradient: Gradient(colors: [Theme.panelTop, Theme.panelBottom]),
                           startPoint: .top, endPoint: .bottom)
        )
    }

    // MARK: - Sections

    private var header: some View {
        HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 12)
                    .fill(Color(red: 0.840, green: 0.910, blue: 0.980))
                Image(systemName: "lightbulb.fill")
                    .font(.system(size: 18, weight: .medium))
                    .foregroundColor(Theme.aquaLight)
            }
            .frame(width: 40, height: 40)

            VStack(alignment: .leading, spacing: 2) {
                Text("水族灯")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundColor(Theme.text)
                HStack(spacing: 4) {
                    Circle()
                        .fill(ble.connected ? Theme.green : Theme.muted)
                        .frame(width: 5, height: 5)
                    Text(LampProtocol.deviceName)
                        .font(.system(size: 10))
                        .foregroundColor(Theme.secondary)
                }
            }

            Spacer(minLength: 0)
            PowerButton(on: ble.powerOn, enabled: ble.connected) {
                ble.setPower(!ble.powerOn)
            }
        }
    }

    private var sceneSection: some View {
        LazyVGrid(columns: columns, spacing: 6) {
            ForEach(Array(LampProtocol.scenes.enumerated()), id: \.offset) { index, item in
                SceneTile(title: item.0,
                          tint: sceneColors[index],
                          selected: ble.selectedScene == index + 1,
                          enabled: ble.connected) {
                    ble.setScene(index + 1)
                }
            }
            SceneTile(title: "手动",
                      tint: Theme.muted,
                      selected: ble.selectedScene == 0,
                      manual: true,
                      enabled: ble.connected) {
                ble.setManualColorMode()
            }
        }
    }

    private var brightnessSection: some View {
        Card {
            HStack(alignment: .firstTextBaseline) {
                SectionTitle("亮度")
                Spacer()
                Text("\(Int(ble.brightness))")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(Theme.text)
            }
            ValueTrack(value: $ble.brightness, range: 1...10, step: 1, fill: Theme.aqua) {
                ble.setBrightness(Int(ble.brightness))
            }
        }
    }

    private var colorSection: some View {
        Card {
            HStack {
                SectionTitle("颜色")
                Spacer()
                Circle()
                    .fill(currentColor)
                    .frame(width: 13, height: 13)
            }
            VStack(spacing: 5) {
                ColorSlider(title: "R", value: $ble.red, color: Color(rgb: 0xF06C78)) { sendColor() }
                ColorSlider(title: "G", value: $ble.green, color: Color(rgb: 0x65D69E)) { sendColor() }
                ColorSlider(title: "B", value: $ble.blue, color: Color(rgb: 0x699EF7)) { sendColor() }
            }
        }
    }

    private var timerSection: some View {
        Card {
            HStack {
                SectionTitle("定时")
                Spacer()
                PillToggle(on: ble.timerEnabled, enabled: ble.connected,
                           compact: true, showCheck: false) {
                    if ble.timerEnabled {
                        ble.setTimerOff()
                    } else {
                        ble.setTimer()
                    }
                }
            }

            HStack(spacing: 6) {
                TimeField(icon: "sun.max.fill", tint: Color(rgb: 0x6FD9B4),
                          hour: $ble.onHour, minute: $ble.onMinute)
                Image(systemName: "arrow.right")
                    .font(.system(size: 10))
                    .foregroundColor(Theme.muted)
                TimeField(icon: "moon.fill", tint: Color(rgb: 0xA7A9D5),
                          hour: $ble.offHour, minute: $ble.offMinute)
            }

            HStack(spacing: 8) {
                Spacer()
                Button("关闭") { ble.setTimerOff() }
                    .buttonStyle(MiniButtonStyle(primary: false))
                    .disabled(!ble.connected)
                Button("应用") { ble.setTimer() }
                    .buttonStyle(MiniButtonStyle(primary: true))
                    .disabled(!ble.connected)
            }
        }
    }

    private var footer: some View {
        HStack(spacing: 6) {
            FooterButton(symbol: "arrow.clockwise", help: "刷新状态") { ble.refresh(after: 0) }
            FooterButton(symbol: "antenna.radiowaves.left.and.right", help: "重扫") { ble.rescan() }
            FooterButton(symbol: "xmark.circle", help: "断开") { ble.disconnect() }
            FooterButton(symbol: "ellipsis", help: "高级") { showAdvanced = true }
                .popover(isPresented: $showAdvanced, arrowEdge: .bottom) {
                    AdvancedPopover(ble: ble)
                }
            Spacer()
            FooterButton(symbol: "power", help: "退出") { NSApp.terminate(nil) }
        }
    }

    private var currentColor: Color {
        Color(red: ble.red / 255, green: ble.green / 255, blue: ble.blue / 255)
    }

    private func sendColor() {
        ble.setManualColorMode()
        ble.setRGB(r: Int(ble.red), g: Int(ble.green), b: Int(ble.blue))
    }
}

// MARK: - Reusable components

private struct SectionTitle: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text)
            .font(.system(size: 12, weight: .semibold))
            .foregroundColor(Theme.text)
    }
}

private struct Card<Content: View>: View {
    let content: Content
    init(@ViewBuilder content: () -> Content) { self.content = content() }
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            content
        }
        .padding(10)
        .background(RoundedRectangle(cornerRadius: 12).fill(Theme.card))
        .overlay(RoundedRectangle(cornerRadius: 12)
            .stroke(Theme.cardBorder, lineWidth: 1))
        .shadow(color: Color(red: 0.20, green: 0.40, blue: 0.60).opacity(0.08),
                radius: 4, x: 0, y: 2)
    }
}

private struct PowerButton: View {
    let on: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: "power")
                    .font(.system(size: 14, weight: .bold))
                Text(on ? "关灯" : "开灯")
                    .font(.system(size: 12, weight: .semibold))
            }
            .foregroundColor(on ? Color.white : Theme.text)
            .frame(width: 78, height: 38)
            .background(
                Capsule().fill(
                    on ? LinearGradient(gradient: Gradient(colors: [Theme.aqua, Theme.aquaLight]),
                                        startPoint: .leading, endPoint: .trailing)
                       : LinearGradient(gradient: Gradient(colors: [Theme.track, Theme.track]),
                                        startPoint: .leading, endPoint: .trailing)
                )
            )
            .overlay(Capsule().stroke(Theme.cardBorder, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.45)
        .help(on ? "关灯" : "开灯")
    }
}

private struct PillToggle: View {
    let on: Bool
    let enabled: Bool
    var compact = false
    var showCheck = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            ZStack(alignment: on ? .trailing : .leading) {
                Capsule()
                    .fill(on ? LinearGradient(gradient: Gradient(colors: [Theme.aqua, Theme.aquaLight]),
                                              startPoint: .leading, endPoint: .trailing)
                             : LinearGradient(gradient: Gradient(colors: [Theme.track, Theme.track]),
                                              startPoint: .leading, endPoint: .trailing))
                Circle()
                    .fill(Color.white)
                    .overlay(
                        Group {
                            if showCheck {
                                Image(systemName: on ? "checkmark" : "minus")
                                    .font(.system(size: compact ? 8 : 10, weight: .bold))
                                    .foregroundColor(on
                                        ? Color(red: 0.05, green: 0.35, blue: 0.75)
                                        : Theme.muted)
                            }
                        }
                    )
                    .shadow(radius: 2, y: 1)
                    .padding(3)
            }
            .frame(width: compact ? 38 : 52, height: compact ? 22 : 30)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.45)
        .help(on ? "关闭" : "开启")
    }
}

private struct SceneTile: View {
    let title: String
    let tint: Color
    let selected: Bool
    var manual = false
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 4) {
                if manual {
                    Image(systemName: "plus")
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundColor(Theme.muted)
                } else {
                    Circle().fill(tint).frame(width: 5, height: 5)
                }
                Text(title)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundColor(selected ? Theme.text : Theme.secondary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, minHeight: 32, alignment: .center)
            .background(
                RoundedRectangle(cornerRadius: 9)
                    .fill(selected ? tint.opacity(0.14) : Color(red: 0.940, green: 0.970, blue: 0.995))
            )
            .overlay(
                RoundedRectangle(cornerRadius: 9)
                    .stroke(selected ? tint.opacity(0.85) : Theme.cardBorder,
                            style: StrokeStyle(lineWidth: selected ? 1.3 : 1,
                                               dash: manual ? [3, 3] : []))
            )
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.55)
        .help(title)
    }
}

private struct ColorSlider: View {
    let title: String
    @Binding var value: Double
    let color: Color
    let onCommit: () -> Void

    var body: some View {
        HStack(spacing: 6) {
            Text(title)
                .font(.system(size: 10, weight: .semibold, design: .monospaced))
                .foregroundColor(color)
                .frame(width: 10)
            ValueTrack(value: $value, range: 0...255, step: 1, fill: color, onCommit: onCommit)
            Text("\(Int(value))")
                .font(.system(size: 10, weight: .medium, design: .monospaced))
                .foregroundColor(Theme.secondary)
                .frame(width: 26, alignment: .trailing)
        }
    }
}

private struct ValueTrack: View {
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double
    let fill: Color
    let onCommit: () -> Void

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.track)
                Capsule()
                    .fill(LinearGradient(gradient: Gradient(colors: [fill.opacity(0.55), fill]),
                                         startPoint: .leading, endPoint: .trailing))
                    .frame(width: width * normalized(width: width))
                Circle()
                    .fill(Color.white)
                    .frame(width: 14, height: 14)
                    .shadow(radius: 2, y: 1)
                    .offset(x: width * normalized(width: width) - 7)
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { gesture in
                        guard width > 0 else { return }
                        let fraction = min(max(gesture.location.x / width, 0), 1)
                        let raw = range.lowerBound + fraction * (range.upperBound - range.lowerBound)
                        let snapped = (raw / step).rounded() * step
                        value = min(max(snapped, range.lowerBound), range.upperBound)
                    }
                    .onEnded { _ in onCommit() }
            )
        }
        .frame(height: 18)
    }

    private func normalized(width: CGFloat) -> CGFloat {
        guard width > 0 else { return 0 }
        let fraction = (value - range.lowerBound) / (range.upperBound - range.lowerBound)
        return CGFloat(min(max(fraction, 0), 1))
    }
}

private struct TimeField: View {
    let icon: String
    let tint: Color
    @Binding var hour: Int
    @Binding var minute: Int
    @State private var showingPicker = false

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: icon)
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(tint)
                .frame(width: 14)
            Button {
                showingPicker = true
            } label: {
                Text(LampProtocol.timeString(hour, minute))
                    .font(.system(size: 12, weight: .semibold, design: .monospaced))
                    .foregroundColor(Theme.text)
                    .frame(width: 52, alignment: .leading)
            }
            .buttonStyle(.plain)
            .popover(isPresented: $showingPicker, arrowEdge: .top) {
                TimePickerPopover(hour: $hour, minute: $minute)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 6)
        .background(RoundedRectangle(cornerRadius: 9).fill(Color(red: 0.940, green: 0.970, blue: 0.995)))
        .overlay(RoundedRectangle(cornerRadius: 9).stroke(Theme.cardBorder, lineWidth: 1))
    }
}

private struct TimePickerPopover: View {
    @Binding var hour: Int
    @Binding var minute: Int
    private let columns = Array(repeating: GridItem(.fixed(30), spacing: 4), count: 6)

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("小时")
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(Theme.secondary)
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(0..<24, id: \.self) { value in
                    NumberCell(text: String(format: "%02d", value), selected: value == hour) {
                        hour = value
                    }
                }
            }
            Divider().background(Theme.cardBorder)
            Text("分钟")
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(Theme.secondary)
            ScrollView(.vertical, showsIndicators: false) {
                LazyVGrid(columns: columns, spacing: 4) {
                    ForEach(0..<60, id: \.self) { value in
                        NumberCell(text: String(format: "%02d", value), selected: value == minute) {
                            minute = value
                        }
                    }
                }
            }
            .frame(height: 132)
        }
        .padding(12)
        .frame(width: 220)
        .background(
            LinearGradient(gradient: Gradient(colors: [Theme.panelTop, Theme.panelBottom]),
                           startPoint: .top, endPoint: .bottom)
        )
    }
}

private struct NumberCell: View {
    let text: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(text)
                .font(.system(size: 11, weight: .medium, design: .monospaced))
                .foregroundColor(selected ? Theme.text : Theme.secondary)
                .frame(width: 28, height: 22)
                .background(RoundedRectangle(cornerRadius: 6)
                    .fill(selected ? Theme.aqua.opacity(0.32) : Theme.track))
                .overlay(RoundedRectangle(cornerRadius: 6)
                    .stroke(selected ? Theme.aqua.opacity(0.8) : Theme.cardBorder, lineWidth: 1))
        }
        .buttonStyle(.plain)
    }
}

private struct AdvancedPopover: View {
    @ObservedObject var ble: BLEController

    var body: some View {
        VStack(spacing: 8) {
            TextField("FE 01 00 04 32 03 D1 05", text: $ble.customHex)
                .textFieldStyle(.roundedBorder)
                .font(.system(size: 11, design: .monospaced))
            HStack {
                Spacer()
                Button("发送") { ble.sendCustom() }
                    .buttonStyle(MiniButtonStyle(primary: true))
                    .disabled(!ble.connected)
            }
        }
        .padding(12)
        .frame(width: 280)
        .background(
            LinearGradient(gradient: Gradient(colors: [Theme.panelTop, Theme.panelBottom]),
                           startPoint: .top, endPoint: .bottom)
        )
    }
}

private struct MiniButtonStyle: ButtonStyle {
    let primary: Bool
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 10, weight: .semibold))
            .foregroundColor(primary ? Color.white : Theme.secondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 4)
            .background(Capsule().fill(primary ? Theme.aqua : Color(red: 0.880, green: 0.930, blue: 0.970)))
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

private struct FooterButton: View {
    let symbol: String
    let help: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 10, weight: .medium))
                .foregroundColor(Theme.secondary)
                .frame(width: 24, height: 22)
                .background(RoundedRectangle(cornerRadius: 6)
                    .fill(Color(red: 0.940, green: 0.970, blue: 0.995)))
        }
        .buttonStyle(.plain)
        .help(help)
    }
}
