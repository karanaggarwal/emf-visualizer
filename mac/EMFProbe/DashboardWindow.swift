import Cocoa
import WebKit

/// The dashboard in its own app window (instead of a browser tab). It opens on the simple "Now" view.
/// While the window is open the app shows in the Dock and ⌘-Tab; closing it puts the app back in the menu bar only.
final class DashboardWindow: NSObject, NSWindowDelegate, WKUIDelegate, WKScriptMessageHandler, WKNavigationDelegate {
    private var window: NSWindow?
    private var web: WKWebView?
    let url = URL(string: "http://127.0.0.1:\(PORT)/")!

    var isShown: Bool { window?.isVisible ?? false }

    func show() {
        if window == nil { build() }
        NSApp.setActivationPolicy(.regular)
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    @objc func reload() { web?.load(URLRequest(url: url)) }

    private func build() {
        let cfg = WKWebViewConfiguration()
        // "Export CSV" in the page calls this; blob downloads don't work in a web view.
        cfg.userContentController.addUserScript(WKUserScript(
            source: "window.EMFNative = { save: (n, t) => webkit.messageHandlers.emfSave.postMessage({ n: n, t: t }) };",
            injectionTime: .atDocumentStart, forMainFrameOnly: true))
        cfg.userContentController.add(self, name: "emfSave")
        let w = WKWebView(frame: .zero, configuration: cfg)
        w.uiDelegate = self
        w.navigationDelegate = self
        w.setValue(false, forKey: "drawsBackground")   // no white flash before the page's own background paints

        let win = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1180, height: 860),
                           styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        win.title = "EMF Visualizer"
        win.minSize = NSSize(width: 420, height: 480)
        win.contentView = w
        win.isReleasedWhenClosed = false
        win.delegate = self
        win.center()
        win.setFrameAutosaveName("EMFDashboard")
        window = win; web = w
        w.load(URLRequest(url: url))
    }

    func windowWillClose(_ n: Notification) {
        // Back to a menu-bar-only app once the last regular window is gone.
        DispatchQueue.main.async { NSApp.setActivationPolicy(.accessory) }
    }

    // The server may still be starting on first launch: retry instead of showing an error page.
    func webView(_ v: WKWebView, didFailProvisionalNavigation nav: WKNavigation!, withError e: Error) {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in self?.reload() }
    }

    // External links open in the browser; the dashboard itself stays here.
    func webView(_ v: WKWebView, decidePolicyFor a: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        if let u = a.request.url, u.host != "127.0.0.1", u.scheme?.hasPrefix("http") == true {
            NSWorkspace.shared.open(u); decisionHandler(.cancel); return
        }
        decisionHandler(.allow)
    }

    // Links with target="_blank" (the safety-standard sources) open in the default browser.
    func webView(_ v: WKWebView, createWebViewWith c: WKWebViewConfiguration, for a: WKNavigationAction,
                 windowFeatures f: WKWindowFeatures) -> WKWebView? {
        if let u = a.request.url { NSWorkspace.shared.open(u) }
        return nil
    }

    // "Open file…" in the page.
    func webView(_ v: WKWebView, runOpenPanelWith p: WKOpenPanelParameters, initiatedByFrame f: WKFrameInfo,
                 completionHandler: @escaping ([URL]?) -> Void) {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = false
        panel.canChooseDirectories = false
        panel.directoryURL = Hub.shared.logsDir
        panel.beginSheetModal(for: window!) { completionHandler($0 == .OK ? panel.urls : nil) }
    }

    func webView(_ v: WKWebView, runJavaScriptAlertPanelWithMessage m: String, initiatedByFrame f: WKFrameInfo,
                 completionHandler: @escaping () -> Void) {
        let a = NSAlert(); a.messageText = m; a.runModal(); completionHandler()
    }

    func userContentController(_ c: WKUserContentController, didReceive m: WKScriptMessage) {
        guard let d = m.body as? [String: Any], let name = d["n"] as? String, let text = d["t"] as? String, let win = window else { return }
        let panel = NSSavePanel()
        panel.nameFieldStringValue = name
        panel.beginSheetModal(for: win) { r in
            if r == .OK, let u = panel.url { try? text.write(to: u, atomically: true, encoding: .utf8) }
        }
    }
}

/// Main menu, needed while the app is a regular (Dock) app so ⌘Q, ⌘W, ⌘C/⌘V and ⌘R work.
func buildMainMenu(target: AnyObject) -> NSMenu {
    let main = NSMenu()
    func sub(_ title: String, _ items: [NSMenuItem]) {
        let it = NSMenuItem(title: title, action: nil, keyEquivalent: "")
        let m = NSMenu(title: title); items.forEach(m.addItem); it.submenu = m; main.addItem(it)
    }
    func item(_ t: String, _ a: Selector?, _ k: String, _ tgt: AnyObject? = nil) -> NSMenuItem {
        let i = NSMenuItem(title: t, action: a, keyEquivalent: k); i.target = tgt; return i
    }
    sub("EMF Probe", [
        item("About EMF Probe", #selector(NSApplication.orderFrontStandardAboutPanel(_:)), ""),
        .separator(),
        item("Hide EMF Probe", #selector(NSApplication.hide(_:)), "h"),
        .separator(),
        item("Quit EMF Probe", #selector(NSApplication.terminate(_:)), "q"),
    ])
    sub("Edit", [
        item("Copy", #selector(NSText.copy(_:)), "c"),
        item("Paste", #selector(NSText.paste(_:)), "v"),
        item("Select All", #selector(NSText.selectAll(_:)), "a"),
    ])
    sub("View", [
        item("Reload", #selector(AppDelegate.reloadDash), "r", target),
        item("Open in Browser", #selector(AppDelegate.openInBrowser), "b", target),
        item("Show Side Widget", #selector(AppDelegate.toggleWidget), "", target),
    ])
    sub("Window", [
        item("Minimize", #selector(NSWindow.performMiniaturize(_:)), "m"),
        item("Close", #selector(NSWindow.performClose(_:)), "w"),
    ])
    return main
}
