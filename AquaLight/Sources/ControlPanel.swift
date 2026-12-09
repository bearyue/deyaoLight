import SwiftUI
import AppKit

private enum Theme {
    static let ink = Color(rgb: 0x142D48)
    static let secondary = Color(rgb: 0x42607D)
    static let blue = Color(rgb: 0x0866C7)
    static let edge = Color.white.opacity(0.72)
    static let rail = Color(rgb: 0x355777).opacity(0.19)
    static let surface = Color.white.opacity(0.23)

    static let wash = LinearGradient(
        colors: [Color(rgb: 0xE9F4FF).opacity(0.93), Color(rgb: 0xB8D0EC).opacity(0.84)],
        startPoint: .topLeading, endPoint: .bottomTrailing
    )
    static let reflection = LinearGradient(
        colors: [.white.opacity(0.87), .white.opacity(0.18), .white.opacity(0.42)],
        startPoint: .topLeading, endPoint: .bottomTrailing
    )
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
    static let width: CGFloat = 356

    private let columns = Array(repeating: GridItem(.flexible(), spacing: 7), count: 4)
    private let sceneColors: [Color] = [
        Color(rgb: 0xC6C634), Color(rgb: 0xC8C872), Color(rgb: 0xC8A0A0),
        Color(rgb: 0xC88C46), Color(rgb: 0xC8B043), Color(rgb: 0xC88C46),
        Color(rgb: 0xB4C872), Color(rgb: 0xA0C8A0), Color(rgb: 0x508CC8),
        Color(rgb: 0x96461E), Color(rgb: 0xC8B043),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 11) {
            header
            lightSection
            sceneSection
            colorSection
            timerSection
            footer
        }
        .padding(15)
        .frame(width: Self.width)
        .background(alignment: .topLeading) {
            ZStack {
                Rectangle().fill(.regularMaterial)
                Rectangle().fill(Theme.wash)
                RadialGradient(colors: [.white.opacity(0.66), .clear],
                               center: .topLeading, startRadius: 8, endRadius: 265)
            }
        }
        .environment(\.colorScheme, .light)
    }

    private var header: some View {
        HStack(alignment: .center, spacing: 9) {
            Image(systemName: "lightbulb")
                .font(.system(size: 14, weight: .medium))
                .foregroundColor(Theme.blue)
                .frame(width: 29, height: 29)
                .background(Circle().fill(.white.opacity(0.65)))
                .overlay(Circle().strokeBorder(Theme.edge))

            Text("AquaLight")
                .font(.system(size: 17, weight: .semibold))
                .foregroundColor(Theme.ink)
                .accessibilityAddTraits(.isHeader)

            Spacer(minLength: 5)

            HStack(spacing: 5) {
                Circle().fill(ble.connected ? Theme.blue : Theme.secondary.opacity(0.62))
                    .frame(width: 5, height: 5)
                if ble.connecting || ble.refreshing {
                    ProgressView().controlSize(.small).scaleEffect(0.65).frame(width: 12, height: 12)
                }
                Text(ble.status)
                    .font(.system(size: 10, weight: .medium))
                    .lineLimit(1)
            }
            .foregroundColor(Theme.secondary)
            .accessibilityLabel(ble.status)
        }
    }

    private var lightSection: some View {
        HStack(spacing: 17) {
            PowerButton(on: ble.powerOn, enabled: ble.connected) {
                ble.setPower(!ble.powerOn)
            }
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    SectionTitle("亮度")
                    Spacer()
                    Text("\(Int(ble.brightness)) / 10")
                        .font(.system(size: 11, weight: .medium, design: .monospaced))
                        .foregroundColor(Theme.secondary)
                }
                HStack(spacing: 8) {
                    Image(systemName: "sun.min")
                    ValueTrack(title: "亮度", value: $ble.brightness, range: 1...10,
                               step: 1, fill: Theme.blue) {
                        ble.setBrightness(Int(ble.brightness))
                    }
                    .disabled(!ble.connected)
                    Image(systemName: "sun.max")
                }
                .font(.system(size: 11, weight: .medium))
                .foregroundColor(Theme.secondary)
            }
        }
        .padding(12)
        .background(GlassSurface(radius: 23, fill: .white.opacity(0.29)))
    }

    private var sceneSection: some View {
        VStack(alignment: .leading, spacing: 7) {
            SectionTitle("场景")
            LazyVGrid(columns: columns, spacing: 6) {
                ForEach(Array(LampProtocol.scenes.enumerated()), id: \.offset) { index, item in
                    SceneTile(title: item.0, tint: sceneColors[index],
                              selected: ble.selectedScene == index + 1) {
                        ble.setScene(index + 1)
                    }
                }
                SceneTile(title: "手动", tint: Theme.blue, selected: ble.selectedScene == 0,
                          symbol: "slider.horizontal.3") {
                    ble.setManualColorMode()
                }
            }
            .disabled(!ble.connected)
        }
        .padding(.horizontal, 2)
    }

    private var colorSection: some View {
        Card {
            HStack {
                SectionTitle("颜色")
                Spacer()
                Capsule()
                    .fill(Color(red: ble.red / 255, green: ble.green / 255, blue: ble.blue / 255))
                    .frame(width: 27, height: 11)
                    .overlay(Capsule().strokeBorder(Theme.edge))
                    .accessibilityHidden(true)
            }
            VStack(spacing: 2) {
                ColorSlider(title: "R", value: $ble.red, color: Color(rgb: 0xC4475F)) { sendColor() }
                ColorSlider(title: "G", value: $ble.green, color: Color(rgb: 0x23836E)) { sendColor() }
                ColorSlider(title: "B", value: $ble.blue, color: Color(rgb: 0x236ED0)) { sendColor() }
            }
            .disabled(!ble.connected)
        }
    }

    private var timerSection: some View {
        Card {
            HStack {
                SectionTitle("定时")
                Spacer()
            }
            HStack(spacing: 8) {
                TimeField(title: "开灯", icon: "sun.max", hour: $ble.onHour, minute: $ble.onMinute) {
                    ble.setTimer()
                }
                Image(systemName: "arrow.right")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundColor(Theme.secondary)
                    .accessibilityHidden(true)
                TimeField(title: "关灯", icon: "moon", hour: $ble.offHour, minute: $ble.offMinute) {
                    ble.setTimer()
                }
            }
            .disabled(!ble.connected)
        }
    }

    private var footer: some View {
        HStack(spacing: 6) {
            FooterButton(symbol: "arrow.clockwise", title: "刷新状态") { ble.refreshStatus() }
            FooterButton(symbol: "antenna.radiowaves.left.and.right", title: "重扫") { ble.rescan() }
            FooterButton(symbol: "xmark.circle", title: "断开") { ble.disconnect() }
            Spacer()
            FooterButton(symbol: "ellipsis", title: "高级") { showAdvanced = true }
                .popover(isPresented: $showAdvanced, arrowEdge: .bottom) {
                    AdvancedPopover(ble: ble)
                }
            FooterButton(symbol: "power", title: "退出") { NSApp.terminate(nil) }
        }
        .padding(.horizontal, 1)
    }

    private func sendColor() {
        ble.setManualColorMode()
        ble.setRGB(r: Int(ble.red), g: Int(ble.green), b: Int(ble.blue))
    }
}

private struct SectionTitle: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.system(size: 12, weight: .semibold))
            .foregroundColor(Theme.ink)
            .accessibilityAddTraits(.isHeader)
    }
}

private struct GlassSurface: View {
    let radius: CGFloat
    var fill = Theme.surface

    var body: some View {
        RoundedRectangle(cornerRadius: radius, style: .continuous)
            .fill(fill)
            .overlay {
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .strokeBorder(Theme.reflection, lineWidth: 0.75)
            }
    }
}

private struct Card<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            content
        }
        .padding(10)
        .background(GlassSurface(radius: 18))
    }
}

private struct PowerButton: View {
    let on: Bool
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 3) {
                Image(systemName: "power")
                    .font(.system(size: 19, weight: .medium))
                Text(on ? "已开灯" : "已关灯")
                    .font(.system(size: 9, weight: .semibold))
            }
            .foregroundColor(on ? Theme.blue : Theme.secondary)
            .frame(width: 62, height: 62)
            .background {
                Circle().fill(on ? .white.opacity(0.84) : .white.opacity(0.18))
                    .overlay(Circle().strokeBorder(Theme.reflection, lineWidth: 1))
                    .shadow(color: Theme.blue.opacity(on ? 0.15 : 0.04), radius: 7, y: 3)
            }
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.6)
        .accessibilityLabel(on ? "关灯" : "开灯")
        .accessibilityValue(on ? "已开灯" : "已关灯")
        .help(on ? "关灯" : "开灯")
    }
}

private struct SceneTile: View {
    @Environment(\.isEnabled) private var enabled
    let title: String
    let tint: Color
    let selected: Bool
    var symbol: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                if let symbol = symbol {
                    Image(systemName: symbol)
                        .font(.system(size: 8, weight: .semibold))
                        .foregroundColor(tint)
                } else {
                    Circle().fill(tint)
                        .frame(width: 7, height: 7)
                        .overlay(Circle().strokeBorder(Color.black.opacity(0.12), lineWidth: 0.5))
                }
                Text(title)
                    .font(.system(size: 11, weight: selected ? .semibold : .medium))
                    .lineLimit(1)
            }
            .foregroundColor(selected ? Theme.blue : Theme.ink)
            .frame(maxWidth: .infinity, minHeight: 26)
            .background(GlassSurface(radius: 13, fill: .white.opacity(selected ? 0.8 : 0.23)))
        }
        .buttonStyle(.plain)
        .opacity(enabled ? 1 : 0.62)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct ColorSlider: View {
    let title: String
    @Binding var value: Double
    let color: Color
    let onCommit: () -> Void

    var body: some View {
        HStack(spacing: 7) {
            Text(title)
                .font(.system(size: 10, weight: .semibold, design: .monospaced))
                .foregroundColor(color)
                .frame(width: 13)
            ValueTrack(title: title, value: $value, range: 0...255, step: 1, fill: color, onCommit: onCommit)
            Text("\(Int(value))")
                .font(.system(size: 10, weight: .medium, design: .monospaced))
                .foregroundColor(Theme.secondary)
                .frame(width: 25, alignment: .trailing)
        }
    }
}

private struct ValueTrack: View {
    @Environment(\.isEnabled) private var enabled
    let title: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double
    let fill: Color
    let onCommit: () -> Void

    private var fraction: Double {
        min(max((value - range.lowerBound) / (range.upperBound - range.lowerBound), 0), 1)
    }

    var body: some View {
        GeometryReader { geometry in
            let thumbSize: CGFloat = 11
            let width = max(geometry.size.width - thumbSize, 1)
            ZStack(alignment: .leading) {
                ZStack(alignment: .leading) {
                    Capsule().fill(Theme.rail)
                    Capsule()
                        .fill(LinearGradient(colors: [fill.opacity(0.6), fill],
                                             startPoint: .leading, endPoint: .trailing))
                        .frame(width: width * fraction)
                }
                .frame(width: width, height: 3)
                .padding(.leading, thumbSize / 2)
                Circle()
                    .fill(.white)
                    .frame(width: thumbSize, height: thumbSize)
                    .overlay(Circle().strokeBorder(Theme.rail, lineWidth: 0.5))
                    .shadow(color: Theme.ink.opacity(0.19), radius: 2, y: 1)
                    .offset(x: width * fraction)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { gesture in
                        guard enabled else { return }
                        let fraction = (gesture.location.x - thumbSize / 2) / width
                        let raw = range.lowerBound + fraction * (range.upperBound - range.lowerBound)
                        let snapped = ((raw - range.lowerBound) / step).rounded() * step + range.lowerBound
                        value = min(max(snapped, range.lowerBound), range.upperBound)
                    }
                    .onEnded { _ in
                        if enabled { onCommit() }
                    }
            )
        }
        .frame(height: 17)
        .opacity(enabled ? 1 : 0.55)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue("\(Int(value))")
        .accessibilityAdjustableAction { direction in
            guard enabled else { return }
            switch direction {
            case .increment: value = min(value + step, range.upperBound)
            case .decrement: value = max(value - step, range.lowerBound)
            @unknown default: return
            }
            onCommit()
        }
    }
}

private struct TimeField: View {
    let title: String
    let icon: String
    @Binding var hour: Int
    @Binding var minute: Int
    let onCommit: () -> Void
    @State private var showingPicker = false
    @State private var draftHour = 0
    @State private var draftMinute = 0

    var body: some View {
        Button {
            draftHour = hour
            draftMinute = minute
            showingPicker = true
        } label: {
            HStack(spacing: 5) {
                Image(systemName: icon)
                    .foregroundColor(Theme.blue)
                Text(title)
                    .foregroundColor(Theme.secondary)
                Spacer(minLength: 1)
                Text(LampProtocol.timeString(hour, minute))
                    .font(.system(size: 11, weight: .semibold, design: .monospaced))
                    .foregroundColor(Theme.ink)
            }
            .font(.system(size: 10, weight: .medium))
            .padding(.horizontal, 8)
            .frame(height: 27)
            .background(GlassSurface(radius: 10, fill: .white.opacity(0.37)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .popover(isPresented: $showingPicker, arrowEdge: .top) {
            TimePickerPopover(hour: $draftHour, minute: $draftMinute) {
                hour = draftHour
                minute = draftMinute
                showingPicker = false
                onCommit()
            }
        }
    }
}

private struct TimePickerPopover: View {
    @Binding var hour: Int
    @Binding var minute: Int
    let onCommit: () -> Void
    private let columns = Array(repeating: GridItem(.fixed(30), spacing: 4), count: 6)

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionTitle("小时")
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(0..<24, id: \.self) { value in
                    NumberCell(value: value, selected: value == hour) { hour = value }
                }
            }
            Divider()
            SectionTitle("分钟")
            ScrollView(.vertical) {
                LazyVGrid(columns: columns, spacing: 4) {
                    ForEach(0..<60, id: \.self) { value in
                        NumberCell(value: value, selected: value == minute) { minute = value }
                    }
                }
            }
            .frame(height: 132)
            HStack {
                Spacer()
                Button("确定", action: onCommit)
                    .buttonStyle(MiniButtonStyle(primary: true))
            }
        }
        .padding(12)
        .frame(width: 224)
        .background(Theme.wash)
    }
}

private struct NumberCell: View {
    let value: Int
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(String(format: "%02d", value))
                .font(.system(size: 11, weight: .medium, design: .monospaced))
                .foregroundColor(selected ? Theme.blue : Theme.ink)
                .frame(width: 30, height: 22)
                .background(GlassSurface(radius: 6, fill: .white.opacity(selected ? 0.85 : 0.33)))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct AdvancedPopover: View {
    @ObservedObject var ble: BLEController

    var body: some View {
        VStack(alignment: .trailing, spacing: 8) {
            TextField("FE 01 00 04 32 03 D1 05", text: $ble.customHex)
                .textFieldStyle(.roundedBorder)
                .font(.system(size: 11, design: .monospaced))
                .accessibilityLabel("自定义蓝牙指令")
            Button("发送") { ble.sendCustom() }
                .buttonStyle(MiniButtonStyle(primary: true))
                .disabled(!ble.connected)
        }
        .padding(12)
        .frame(width: 280)
        .background(Theme.wash)
    }
}

private struct MiniButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled
    let primary: Bool

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 10, weight: .semibold))
            .foregroundColor(primary ? Theme.blue : Theme.secondary)
            .padding(.horizontal, 10)
            .frame(height: 23)
            .background(GlassSurface(radius: 12, fill: .white.opacity(primary ? 0.88 : 0.20)))
            .opacity(enabled ? (configuration.isPressed ? 0.72 : 1) : 0.58)
    }
}

private struct FooterButton: View {
    let symbol: String
    let title: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 11, weight: .medium))
                .foregroundColor(Theme.secondary)
                .frame(width: 29, height: 25)
                .background(GlassSurface(radius: 12))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .help(title)
    }
}
