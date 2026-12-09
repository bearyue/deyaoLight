import AppKit
import SwiftUI

/// macOS 12 has no SwiftUI MenuBarExtra (13+ only), so the menu bar item is
/// AppKit NSStatusItem + NSPopover hosting a SwiftUI control panel.
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem!
    private var popover: NSPopover!
    private let ble = BLEController()

    func applicationDidFinishLaunching(_ notification: Notification) {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "lightbulb.fill",
                                   accessibilityDescription: "AquaLight")
            button.toolTip = "AquaLight 水族灯"
            button.action = #selector(togglePopover)
            button.target = self
        }

        popover = NSPopover()
        let panel = NSHostingController(rootView: ControlPanel(ble: ble))
        popover.contentViewController = panel
        popover.behavior = .transient
        popover.contentSize = panel.view.fittingSize

        ble.log("菜单栏 App 就绪")
    }

    @objc private func togglePopover() {
        guard let button = statusItem.button else { return }
        if popover.isShown {
            popover.performClose(nil)
        } else {
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            NSApp.activate(ignoringOtherApps: true)
        }
    }
}

let application = NSApplication.shared
let delegate = AppDelegate()
application.delegate = delegate
application.setActivationPolicy(.accessory)
application.run()
