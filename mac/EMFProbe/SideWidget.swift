import Cocoa

/// Estimated power density in µW/m² from received power, far-field formula S = P·4π/λ² with a 0 dBi
/// antenna (the dashboard's default).
func uwm2(_ dbm: Double, _ freqMHz: Double) -> Double {
    let lambda = 299_792_458.0 / (freqMHz * 1e6)
    return pow(10, dbm / 10) / 1000 * 4 * Double.pi / (lambda * lambda) * 1e6
}

func fmtUw(_ v: Double) -> String {
    let n: String
    switch v {
    case ..<0.01: n = "<0.01"
    case ..<1: n = String(format: "%.2f", v)
    case ..<10: n = String(format: "%.1f", v)
    default:
        let f = NumberFormatter(); f.numberStyle = .decimal; f.maximumFractionDigits = 0
        n = f.string(from: NSNumber(value: v)) ?? String(format: "%.0f", v)
    }
    return n + " µW/m²"
}

func fmtDbm(_ d: Double) -> String { String(format: "%.0f dBm", d).replacingOccurrences(of: "-", with: "−") }

/// A small always-on-top panel at the edge of the screen with the five strongest sources right now.
/// It reads the Hub in-process once a second and only while visible, so it costs almost nothing.
/// Drag it anywhere (the spot is remembered); right-click for Open Dashboard / Hide.
final class SideWidget: NSObject {
    static let count = 5
    private var panel: NSPanel?
    private var timer: Timer?
    private let total = SideWidget.text(11, .regular, .secondaryLabelColor, mono: true)
    private var rows: [(name: NSTextField, detail: NSTextField, dbm: NSTextField, uw: NSTextField)] = []

    var isShown: Bool { panel?.isVisible ?? false }
    func toggle() { isShown ? hide() : show() }

    func show() {
        if panel == nil { build() }
        panel?.orderFrontRegardless()
        refresh()
        timer?.invalidate()
        let t = Timer(timeInterval: 1, repeats: true) { [weak self] _ in self?.refresh() }
        t.tolerance = 0.3
        RunLoop.main.add(t, forMode: .common)
        timer = t
        UserDefaults.standard.set(true, forKey: "sideWidget")
    }

    @objc func hide() {
        timer?.invalidate(); timer = nil
        panel?.orderOut(nil)
        UserDefaults.standard.set(false, forKey: "sideWidget")
    }

    @objc private func openDash() { NSWorkspace.shared.open(URL(string: "http://127.0.0.1:\(PORT)/")!) }

    private static func text(_ size: CGFloat, _ weight: NSFont.Weight, _ color: NSColor, mono: Bool = false) -> NSTextField {
        let t = NSTextField(labelWithString: "")
        t.font = mono ? .monospacedDigitSystemFont(ofSize: size, weight: weight) : .systemFont(ofSize: size, weight: weight)
        t.textColor = color
        t.lineBreakMode = .byTruncatingTail
        t.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return t
    }

    private func build() {
        let w: CGFloat = 280, h: CGFloat = 280
        let p = NSPanel(contentRect: NSRect(x: 0, y: 0, width: w, height: h),
                        styleMask: [.borderless, .nonactivatingPanel], backing: .buffered, defer: false)
        p.level = .floating
        p.collectionBehavior = [.canJoinAllSpaces, .stationary, .fullScreenAuxiliary, .ignoresCycle]
        p.isMovableByWindowBackground = true
        p.hidesOnDeactivate = false
        p.isOpaque = false
        p.backgroundColor = .clear
        p.hasShadow = true

        let fx = NSVisualEffectView(frame: NSRect(x: 0, y: 0, width: w, height: h))
        fx.material = .hudWindow; fx.blendingMode = .behindWindow; fx.state = .active
        fx.wantsLayer = true; fx.layer?.cornerRadius = 12; fx.layer?.masksToBounds = true
        let menu = NSMenu()
        menu.addItem(withTitle: "Open Dashboard", action: #selector(openDash), keyEquivalent: "").target = self
        menu.addItem(withTitle: "Hide Widget", action: #selector(hide), keyEquivalent: "").target = self
        fx.menu = menu
        p.contentView = fx

        let title = SideWidget.text(11, .semibold, .secondaryLabelColor)
        title.stringValue = "STRONGEST NOW"
        total.alignment = .right
        let head = NSStackView(views: [title, total])
        head.orientation = .horizontal; head.distribution = .fill

        var lines: [NSView] = [head]
        for _ in 0..<SideWidget.count {
            let name = SideWidget.text(13, .medium, .labelColor)
            let detail = SideWidget.text(11, .regular, .secondaryLabelColor)
            let dbm = SideWidget.text(13, .medium, .labelColor, mono: true)
            let uw = SideWidget.text(11, .regular, .secondaryLabelColor, mono: true)
            dbm.alignment = .right; uw.alignment = .right
            for v in [dbm, uw] { v.setContentCompressionResistancePriority(.required, for: .horizontal); v.setContentHuggingPriority(.required, for: .horizontal) }
            let left = NSStackView(views: [name, detail]); left.orientation = .vertical; left.alignment = .leading; left.spacing = 1
            let right = NSStackView(views: [dbm, uw]); right.orientation = .vertical; right.alignment = .trailing; right.spacing = 1
            let row = NSStackView(views: [left, right]); row.orientation = .horizontal; row.distribution = .fill; row.alignment = .centerY
            rows.append((name, detail, dbm, uw))
            lines.append(row)
        }
        let stack = NSStackView(views: lines)
        stack.orientation = .vertical; stack.alignment = .leading; stack.spacing = 9
        stack.edgeInsets = NSEdgeInsets(top: 12, left: 14, bottom: 12, right: 14)
        stack.translatesAutoresizingMaskIntoConstraints = false
        fx.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: fx.leadingAnchor), stack.trailingAnchor.constraint(equalTo: fx.trailingAnchor),
            stack.topAnchor.constraint(equalTo: fx.topAnchor), stack.bottomAnchor.constraint(lessThanOrEqualTo: fx.bottomAnchor),
        ] + lines.map { $0.widthAnchor.constraint(equalTo: stack.widthAnchor, constant: -28) })

        // Default spot: top-right corner under the menu bar; afterwards wherever the user drags it.
        if let saved = UserDefaults.standard.string(forKey: "sideWidgetOrigin"),
           NSScreen.screens.contains(where: { $0.visibleFrame.contains(NSPointFromString(saved)) }) {
            p.setFrameOrigin(NSPointFromString(saved))
        } else if let vf = NSScreen.main?.visibleFrame {
            p.setFrameOrigin(NSPoint(x: vf.maxX - w - 12, y: vf.maxY - h - 12))
        }
        NotificationCenter.default.addObserver(forName: NSWindow.didMoveNotification, object: p, queue: .main) { _ in
            UserDefaults.standard.set(NSStringFromPoint(p.frame.origin), forKey: "sideWidgetOrigin")
        }
        panel = p
    }

    private func kindName(_ k: String) -> String {
        ["wifi": "Wi-Fi", "ble": "Bluetooth LE", "bt_classic": "Bluetooth", "cell": "Cell", "gnss": "GNSS"][k] ?? k
    }

    private func refresh() {
        guard isShown else { return }
        let r = Hub.shared.ranked()
        let totUw = r.reduce(0) { $0 + uwm2($1.dbm, $1.freq) }
        let totMw = r.reduce(0) { $0 + pow(10, $1.dbm / 10) }
        total.stringValue = r.isEmpty ? "" : "total \(fmtDbm(10 * log10(totMw))) · \(fmtUw(totUw))"
        for (i, row) in rows.enumerated() {
            if i < r.count {
                let s = r[i]
                row.name.stringValue = s.label
                row.detail.stringValue = "\(kindName(s.kind)) · \(s.band ?? "\(Int(s.freq)) MHz")"
                row.dbm.stringValue = fmtDbm(s.dbm)
                row.uw.stringValue = fmtUw(uwm2(s.dbm, s.freq))
            } else {
                row.name.stringValue = i == 0 ? "Listening…" : ""
                row.detail.stringValue = ""; row.dbm.stringValue = ""; row.uw.stringValue = ""
            }
        }
    }
}
