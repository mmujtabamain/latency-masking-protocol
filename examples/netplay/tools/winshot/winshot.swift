#!/usr/bin/env swift
import Foundation
import Darwin
import CoreGraphics
import AppKit
import ApplicationServices
import ScreenCaptureKit
import AVFoundation
import CoreMedia
import CoreText
import VideoToolbox
import Carbon.HIToolbox

// MARK: - Logging & Helpers

func err(_ msg: String) {
    FileHandle.standardError.write(Data((msg + "\n").utf8))
}

func log(_ msg: String) {
    FileHandle.standardError.write(Data(("[winshot] " + msg + "\n").utf8))
}

// MARK: - Window Discovery

struct WindowInfo {
    let id: Int
    let pid: pid_t
    let owner: String
    let title: String
    let bounds: CGRect
}

func listWindows(includeAll: Bool = false) -> [WindowInfo] {
    let options: CGWindowListOption = [.optionAll, .excludeDesktopElements]
    guard let raw = CGWindowListCopyWindowInfo(options, kCGNullWindowID) as? [[String: Any]] else {
        return []
    }

    let regularPIDs = Set(
        NSWorkspace.shared.runningApplications
            .filter { $0.activationPolicy == .regular }
            .map { $0.processIdentifier }
    )

    return raw.compactMap { w in
        guard let layer = w[kCGWindowLayer as String] as? Int, layer == 0,
              let id = w[kCGWindowNumber as String] as? Int,
              let pidInt = w[kCGWindowOwnerPID as String] as? Int,
              let owner = w[kCGWindowOwnerName as String] as? String,
              let boundsDict = w[kCGWindowBounds as String] as? NSDictionary,
              let bounds = CGRect(dictionaryRepresentation: boundsDict),
              let alpha = w[kCGWindowAlpha as String] as? Double, alpha > 0 else {
            return nil
        }

        // Some macOS windows report CGWindowSharingNone even though they can
        // be captured and driven. Only skip that state when the caller did not
        // ask for all windows.
        if !includeAll,
           let sharing = w[kCGWindowSharingState as String] as? Int,
           sharing == Int(CGWindowSharingType.none.rawValue) {
            return nil
        }

        let title = (w[kCGWindowName as String] as? String) ?? ""
        let pid = pid_t(pidInt)

        if !includeAll {
            guard regularPIDs.contains(pid),
                  !title.isEmpty,
                  bounds.width >= 100, bounds.height >= 100 else {
                return nil
            }
        } else {
            guard bounds.width >= 50, bounds.height >= 50 else { return nil }
        }

        return WindowInfo(id: id, pid: pid, owner: owner, title: title, bounds: bounds)
    }
}

func captureStill(windowID: Int, output: String, keepShadow: Bool) -> Int32 {
    let task = Process()
    task.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
    let destination = URL(fileURLWithPath: output)
    let staged: URL
    do {
        staged = try makeStagingDirectory(for: destination)
    } catch {
        err("Cannot stage screenshot: \(error.localizedDescription)")
        return 1
    }
    defer { try? FileManager.default.removeItem(at: staged) }
    let png = staged.appendingPathComponent("capture.png")
    var args = ["-x", "-t", "png"]
    if !keepShadow { args.append("-o") }
    args += ["-l", "\(windowID)", png.path]
    task.arguments = args
    do {
        try task.run()
        task.waitUntilExit()
        guard task.terminationStatus == 0 else { return task.terminationStatus }
        try publish(png, to: destination)
        return 0
    } catch {
        err("Failed to execute screencapture: \(error)")
        return 1
    }
}

// Create the temporary output on the same volume as the destination.
func makeStagingDirectory(for destination: URL) throws -> URL {
    let directory = destination.deletingLastPathComponent()
        .appendingPathComponent(".winshot-" + UUID().uuidString, isDirectory: true)
    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false,
                                            attributes: [.posixPermissions: 0o700])
    return directory
}

func publish(_ staged: URL, to destination: URL) throws {
    guard rename(staged.path, destination.path) == 0 else {
        throw NSError(domain: NSPOSIXErrorDomain, code: Int(errno))
    }
}

// MARK: - Window Control (Accessibility)

func focusWindow(_ win: WindowInfo) {
    if let app = NSRunningApplication(processIdentifier: win.pid) {
        app.activate(options: [.activateIgnoringOtherApps])
    }
    let axApp = AXUIElementCreateApplication(win.pid)
    var value: AnyObject?
    if AXUIElementCopyAttributeValue(axApp, kAXWindowsAttribute as CFString, &value) == .success,
       let axWindows = value as? [AXUIElement] {
        for axWin in axWindows {
            var titleObj: AnyObject?
            AXUIElementCopyAttributeValue(axWin, kAXTitleAttribute as CFString, &titleObj)
            if (titleObj as? String) == win.title || axWindows.count == 1 {
                AXUIElementPerformAction(axWin, kAXRaiseAction as CFString)
                break
            }
        }
    }
}

func setWindowFrame(pid: pid_t, title: String, x: Double?, y: Double?, width: Double?, height: Double?) {
    let axApp = AXUIElementCreateApplication(pid)
    var value: AnyObject?
    guard AXUIElementCopyAttributeValue(axApp, kAXWindowsAttribute as CFString, &value) == .success,
          let axWindows = value as? [AXUIElement] else { return }

    let target = axWindows.first(where: { axWin in
        var t: AnyObject?
        AXUIElementCopyAttributeValue(axWin, kAXTitleAttribute as CFString, &t)
        return (t as? String) == title
    }) ?? axWindows.first

    guard let axWin = target else { return }

    if let x = x, let y = y {
        var pt = CGPoint(x: x, y: y)
        if let v = AXValueCreate(.cgPoint, &pt) {
            AXUIElementSetAttributeValue(axWin, kAXPositionAttribute as CFString, v)
        }
    }
    if let w = width, let h = height {
        var sz = CGSize(width: w, height: h)
        if let v = AXValueCreate(.cgSize, &sz) {
            AXUIElementSetAttributeValue(axWin, kAXSizeAttribute as CFString, v)
        }
    }
}

// MARK: - JSON Script Schema

struct CursorConfig: Codable {
    var size: Double?
    var style: String?       // arrow | pointer | ibeam | crosshair | hidden
    var clickColor: String?  // hex e.g. "#3B82F6"
    var rightClickColor: String?
    var trail: Bool?
}

struct HUDConfig: Codable {
    var enabled: Bool?
    var position: String?    // bottom-center | bottom-left | bottom-right | top-center | top-right
    var fadeAfter: Double?
    var fontSize: Double?
}

struct WindowSetupConfig: Codable {
    var x: Double?
    var y: Double?
    var width: Double?
    var height: Double?
}

struct ScriptAction: Codable {
    var type: String?        // move (default if x&y), click, doubleClick, rightClick, mouseDown, mouseUp, drag, scroll, key, keyDown, keyUp, type, wait, clipboard, focus, resize, windowMove, shell, annotation, cursorStyle, screenshot
    var t: Double?           // absolute timestamp (seconds)
    var dt: Double?          // relative delay after previous action end (seconds)
    var duration: Double?    // action duration (seconds)
    var x: Double?
    var y: Double?
    var fromX: Double?
    var fromY: Double?
    var dx: Double?
    var dy: Double?
    var width: Double?
    var height: Double?
    var easing: String?      // linear, easeInOutCubic, spring, cubic-bezier(x1,y1,x2,y2), ...
    var arc: Double?         // optional perpendicular Bezier curve offset (points)
    var button: String?      // left | right | middle
    var count: Int?          // click count (1, 2, 3)
    var hold: Double?        // click/key hold time
    var key: String?         // e.g. "k", "return", "space", "escape"
    var combo: String?       // e.g. "cmd+shift+p"
    var modifiers: [String]? // ["cmd", "shift", "alt", "ctrl"]
    var text: String?        // for type, clipboard, annotation
    var interval: Double?    // per-character typing interval
    var jitter: Double?      // random typing timing jitter
    var paste: Bool?         // for clipboard: immediately paste / type into background app
    var command: String?     // for shell
    var style: String?       // for cursorStyle
    var output: String?      // for screenshot
}

struct DriveScript: Codable {
    var fps: Int?
    var coordSpace: String?  // window (default) | normalized | screen
    var duration: Double?
    var padding: Double?
    var window: WindowSetupConfig?
    var cursor: CursorConfig?
    var hud: HUDConfig?
    var actions: [ScriptAction]
}

// MARK: - Easing Functions

func evaluateEasing(_ name: String?, t rawT: Double) -> Double {
    let t = max(0.0, min(1.0, rawT))
    guard let rawName = name?.trimmingCharacters(in: .whitespacesAndNewlines), !rawName.isEmpty else {
        return t < 0.5 ? 4 * t * t * t : 1 - pow(-2 * t + 2, 3) / 2 // default easeInOutCubic
    }
    let key = rawName.lowercased()

    if key.hasPrefix("cubic-bezier(") && key.hasSuffix(")") {
        let inner = String(key.dropFirst("cubic-bezier(".count).dropLast())
        let parts = inner.split(separator: ",").compactMap { Double($0.trimmingCharacters(in: .whitespaces)) }
        if parts.count == 4 {
            return cubicBezier(x1: parts[0], y1: parts[1], x2: parts[2], y2: parts[3], x: t)
        }
    }

    switch key {
    case "linear": return t
    case "easein", "easeinquad": return t * t
    case "easeout", "easeoutquad": return 1 - (1 - t) * (1 - t)
    case "easeinout", "easeinoutquad": return t < 0.5 ? 2 * t * t : 1 - pow(-2 * t + 2, 2) / 2
    case "easeincubic": return t * t * t
    case "easeoutcubic": return 1 - pow(1 - t, 3)
    case "easeinoutcubic": return t < 0.5 ? 4 * t * t * t : 1 - pow(-2 * t + 2, 3) / 2
    case "easeinquart": return t * t * t * t
    case "easeoutquart": return 1 - pow(1 - t, 4)
    case "easeinoutquart": return t < 0.5 ? 8 * t * t * t * t : 1 - pow(-2 * t + 2, 4) / 2
    case "easeinquint": return t * t * t * t * t
    case "easeoutquint": return 1 - pow(1 - t, 5)
    case "easeinoutquint": return t < 0.5 ? 16 * pow(t, 5) : 1 - pow(-2 * t + 2, 5) / 2
    case "easeinsine": return 1 - cos((t * .pi) / 2)
    case "easeoutsine": return sin((t * .pi) / 2)
    case "easeinoutsine": return -(cos(.pi * t) - 1) / 2
    case "easeinexpo": return t == 0 ? 0 : pow(2, 10 * t - 10)
    case "easeoutexpo": return t == 1 ? 1 : 1 - pow(2, -10 * t)
    case "easeinoutexpo":
        if t == 0 { return 0 }
        if t == 1 { return 1 }
        return t < 0.5 ? pow(2, 20 * t - 10) / 2 : (2 - pow(2, -20 * t + 10)) / 2
    case "easeoutback":
        let c1 = 1.70158
        let c3 = c1 + 1
        return 1 + c3 * pow(t - 1, 3) + c1 * pow(t - 1, 2)
    case "spring":
        return 1 - exp(-6 * t) * cos(12 * t)
    default:
        return t
    }
}

func cubicBezier(x1: Double, y1: Double, x2: Double, y2: Double, x: Double) -> Double {
    func sampleX(_ u: Double) -> Double {
        3 * (1 - u) * (1 - u) * u * x1 + 3 * (1 - u) * u * u * x2 + u * u * u
    }
    func sampleDX(_ u: Double) -> Double {
        3 * (1 - u) * (1 - u) * x1 + 6 * (1 - u) * u * (x2 - x1) + 3 * u * u * (1 - x2)
    }
    func sampleY(_ u: Double) -> Double {
        3 * (1 - u) * (1 - u) * u * y1 + 3 * (1 - u) * u * u * y2 + u * u * u
    }
    var u = x
    for _ in 0..<8 {
        let err = sampleX(u) - x
        let d = sampleDX(u)
        if abs(err) < 1e-6 || abs(d) < 1e-6 { break }
        u = max(0, min(1, u - err / d))
    }
    return sampleY(u)
}

func interpolatePoint(from a: CGPoint, to b: CGPoint, progress p: Double, arc: Double) -> CGPoint {
    if abs(arc) < 0.001 {
        return CGPoint(x: a.x + (b.x - a.x) * p, y: a.y + (b.y - a.y) * p)
    }
    let dx = b.x - a.x
    let dy = b.y - a.y
    let len = hypot(dx, dy)
    let nx = len > 0.001 ? -dy / len : 0
    let ny = len > 0.001 ? dx / len : -1
    let ctrl = CGPoint(x: (a.x + b.x) / 2 + nx * arc, y: (a.y + b.y) / 2 + ny * arc)
    let omt = 1.0 - p
    return CGPoint(
        x: omt * omt * a.x + 2 * omt * p * ctrl.x + p * p * b.x,
        y: omt * omt * a.y + 2 * omt * p * ctrl.y + p * p * b.y
    )
}

// MARK: - Key Mapping

struct KeySpec {
    let code: CGKeyCode
    let display: String
}

let keyMap: [String: KeySpec] = [
    "a": KeySpec(code: CGKeyCode(kVK_ANSI_A), display: "A"),
    "b": KeySpec(code: CGKeyCode(kVK_ANSI_B), display: "B"),
    "c": KeySpec(code: CGKeyCode(kVK_ANSI_C), display: "C"),
    "d": KeySpec(code: CGKeyCode(kVK_ANSI_D), display: "D"),
    "e": KeySpec(code: CGKeyCode(kVK_ANSI_E), display: "E"),
    "f": KeySpec(code: CGKeyCode(kVK_ANSI_F), display: "F"),
    "g": KeySpec(code: CGKeyCode(kVK_ANSI_G), display: "G"),
    "h": KeySpec(code: CGKeyCode(kVK_ANSI_H), display: "H"),
    "i": KeySpec(code: CGKeyCode(kVK_ANSI_I), display: "I"),
    "j": KeySpec(code: CGKeyCode(kVK_ANSI_J), display: "J"),
    "k": KeySpec(code: CGKeyCode(kVK_ANSI_K), display: "K"),
    "l": KeySpec(code: CGKeyCode(kVK_ANSI_L), display: "L"),
    "m": KeySpec(code: CGKeyCode(kVK_ANSI_M), display: "M"),
    "n": KeySpec(code: CGKeyCode(kVK_ANSI_N), display: "N"),
    "o": KeySpec(code: CGKeyCode(kVK_ANSI_O), display: "O"),
    "p": KeySpec(code: CGKeyCode(kVK_ANSI_P), display: "P"),
    "q": KeySpec(code: CGKeyCode(kVK_ANSI_Q), display: "Q"),
    "r": KeySpec(code: CGKeyCode(kVK_ANSI_R), display: "R"),
    "s": KeySpec(code: CGKeyCode(kVK_ANSI_S), display: "S"),
    "t": KeySpec(code: CGKeyCode(kVK_ANSI_T), display: "T"),
    "u": KeySpec(code: CGKeyCode(kVK_ANSI_U), display: "U"),
    "v": KeySpec(code: CGKeyCode(kVK_ANSI_V), display: "V"),
    "w": KeySpec(code: CGKeyCode(kVK_ANSI_W), display: "W"),
    "x": KeySpec(code: CGKeyCode(kVK_ANSI_X), display: "X"),
    "y": KeySpec(code: CGKeyCode(kVK_ANSI_Y), display: "Y"),
    "z": KeySpec(code: CGKeyCode(kVK_ANSI_Z), display: "Z"),
    "0": KeySpec(code: CGKeyCode(kVK_ANSI_0), display: "0"),
    "1": KeySpec(code: CGKeyCode(kVK_ANSI_1), display: "1"),
    "2": KeySpec(code: CGKeyCode(kVK_ANSI_2), display: "2"),
    "3": KeySpec(code: CGKeyCode(kVK_ANSI_3), display: "3"),
    "4": KeySpec(code: CGKeyCode(kVK_ANSI_4), display: "4"),
    "5": KeySpec(code: CGKeyCode(kVK_ANSI_5), display: "5"),
    "6": KeySpec(code: CGKeyCode(kVK_ANSI_6), display: "6"),
    "7": KeySpec(code: CGKeyCode(kVK_ANSI_7), display: "7"),
    "8": KeySpec(code: CGKeyCode(kVK_ANSI_8), display: "8"),
    "9": KeySpec(code: CGKeyCode(kVK_ANSI_9), display: "9"),
    "-": KeySpec(code: CGKeyCode(kVK_ANSI_Minus), display: "-"),
    "=": KeySpec(code: CGKeyCode(kVK_ANSI_Equal), display: "="),
    "[": KeySpec(code: CGKeyCode(kVK_ANSI_LeftBracket), display: "["),
    "]": KeySpec(code: CGKeyCode(kVK_ANSI_RightBracket), display: "]"),
    "\\": KeySpec(code: CGKeyCode(kVK_ANSI_Backslash), display: "\\"),
    ";": KeySpec(code: CGKeyCode(kVK_ANSI_Semicolon), display: ";"),
    "'": KeySpec(code: CGKeyCode(kVK_ANSI_Quote), display: "'"),
    ",": KeySpec(code: CGKeyCode(kVK_ANSI_Comma), display: ","),
    ".": KeySpec(code: CGKeyCode(kVK_ANSI_Period), display: "."),
    "/": KeySpec(code: CGKeyCode(kVK_ANSI_Slash), display: "/"),
    "`": KeySpec(code: CGKeyCode(kVK_ANSI_Grave), display: "`"),
    "return": KeySpec(code: CGKeyCode(kVK_Return), display: "⏎"),
    "enter": KeySpec(code: CGKeyCode(kVK_Return), display: "⏎"),
    "tab": KeySpec(code: CGKeyCode(kVK_Tab), display: "⇥"),
    "space": KeySpec(code: CGKeyCode(kVK_Space), display: "␣"),
    "delete": KeySpec(code: CGKeyCode(kVK_Delete), display: "⌫"),
    "backspace": KeySpec(code: CGKeyCode(kVK_Delete), display: "⌫"),
    "forwarddelete": KeySpec(code: CGKeyCode(kVK_ForwardDelete), display: "⌦"),
    "escape": KeySpec(code: CGKeyCode(kVK_Escape), display: "⎋"),
    "esc": KeySpec(code: CGKeyCode(kVK_Escape), display: "⎋"),
    "up": KeySpec(code: CGKeyCode(kVK_UpArrow), display: "↑"),
    "down": KeySpec(code: CGKeyCode(kVK_DownArrow), display: "↓"),
    "left": KeySpec(code: CGKeyCode(kVK_LeftArrow), display: "←"),
    "right": KeySpec(code: CGKeyCode(kVK_RightArrow), display: "→"),
    "home": KeySpec(code: CGKeyCode(kVK_Home), display: "↖"),
    "end": KeySpec(code: CGKeyCode(kVK_End), display: "↘"),
    "pageup": KeySpec(code: CGKeyCode(kVK_PageUp), display: "⇞"),
    "pagedown": KeySpec(code: CGKeyCode(kVK_PageDown), display: "⇟"),
    "f1": KeySpec(code: CGKeyCode(kVK_F1), display: "F1"),
    "f2": KeySpec(code: CGKeyCode(kVK_F2), display: "F2"),
    "f3": KeySpec(code: CGKeyCode(kVK_F3), display: "F3"),
    "f4": KeySpec(code: CGKeyCode(kVK_F4), display: "F4"),
    "f5": KeySpec(code: CGKeyCode(kVK_F5), display: "F5"),
    "f6": KeySpec(code: CGKeyCode(kVK_F6), display: "F6"),
    "f7": KeySpec(code: CGKeyCode(kVK_F7), display: "F7"),
    "f8": KeySpec(code: CGKeyCode(kVK_F8), display: "F8"),
    "f9": KeySpec(code: CGKeyCode(kVK_F9), display: "F9"),
    "f10": KeySpec(code: CGKeyCode(kVK_F10), display: "F10"),
    "f11": KeySpec(code: CGKeyCode(kVK_F11), display: "F11"),
    "f12": KeySpec(code: CGKeyCode(kVK_F12), display: "F12")
]

func parseModifiers(_ list: [String]) -> (CGEventFlags, [String]) {
    var flags: CGEventFlags = []
    var glyphs: [String] = []
    for raw in list {
        switch raw.lowercased() {
        case "ctrl", "control":
            flags.insert(.maskControl); glyphs.append("⌃")
        case "alt", "opt", "option":
            flags.insert(.maskAlternate); glyphs.append("⌥")
        case "shift":
            flags.insert(.maskShift); glyphs.append("⇧")
        case "cmd", "command", "meta", "super":
            flags.insert(.maskCommand); glyphs.append("⌘")
        default: break
        }
    }
    return (flags, glyphs)
}

func parseKeyCombo(key: String?, combo: String?, modifiers: [String]?) -> (KeySpec?, CGEventFlags, [String]) {
    var mods = modifiers ?? []
    var mainKey = key
    if let combo = combo, !combo.isEmpty {
        let parts = combo.split(separator: "+").map { String($0).trimmingCharacters(in: .whitespaces) }
        if parts.count > 1 {
            mods.append(contentsOf: parts.dropLast())
        }
        mainKey = parts.last
    }
    let (flags, modGlyphs) = parseModifiers(mods)
    let spec = mainKey.flatMap { keyMap[$0.lowercased()] }
    var tokens = modGlyphs
    if let s = spec { tokens.append(s.display) }
    else if let k = mainKey { tokens.append(k.uppercased()) }
    return (spec, flags, tokens)
}

// MARK: - Telemetry & Overlay Timeline Model

struct CursorSample: Codable {
    let t: Double
    let x: Double
    let y: Double
    let pressed: Bool
    let style: String
}

struct ClickEventRecord: Codable {
    let t: Double
    let x: Double
    let y: Double
    let button: String
    let count: Int
}

struct ScrollEventRecord: Codable {
    let t: Double
    let x: Double
    let y: Double
    let dx: Double
    let dy: Double
}

struct KeyHUDRecord: Codable {
    let t: Double
    let tokens: [String]
    let isText: Bool
}

struct AnnotationRecord: Codable {
    let startT: Double
    let endT: Double
    let text: String
    let x: Double?
    let y: Double?
}

struct TelemetryExport: Codable {
    let fps: Int
    let width: Double
    let height: Double
    let scale: Double
    let duration: Double
    let cursorSamples: [CursorSample]
    let clicks: [ClickEventRecord]
    let scrolls: [ScrollEventRecord]
    let keys: [KeyHUDRecord]
    let annotations: [AnnotationRecord]
}

final class TimelineRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var cursorSamples: [CursorSample] = []
    private var clicks: [ClickEventRecord] = []
    private var scrolls: [ScrollEventRecord] = []
    private var keys: [KeyHUDRecord] = []
    private var annotations: [AnnotationRecord] = []

    func addCursor(t: Double, pt: CGPoint, pressed: Bool, style: String) {
        lock.lock()
        cursorSamples.append(CursorSample(t: t, x: Double(pt.x), y: Double(pt.y), pressed: pressed, style: style))
        lock.unlock()
    }

    func addClick(t: Double, pt: CGPoint, button: String, count: Int) {
        lock.lock()
        clicks.append(ClickEventRecord(t: t, x: Double(pt.x), y: Double(pt.y), button: button, count: count))
        lock.unlock()
    }

    func addScroll(t: Double, pt: CGPoint, dx: Double, dy: Double) {
        lock.lock()
        scrolls.append(ScrollEventRecord(t: t, x: Double(pt.x), y: Double(pt.y), dx: dx, dy: dy))
        lock.unlock()
    }

    func addKey(t: Double, tokens: [String], isText: Bool) {
        lock.lock()
        if isText, let last = keys.last, last.isText, (t - last.t) < 0.85, let ch = tokens.first {
            var combined = (last.tokens.first ?? "") + ch
            if combined.count > 32 {
                combined = "…" + String(combined.suffix(31))
            }
            keys[keys.count - 1] = KeyHUDRecord(t: t, tokens: [combined], isText: true)
        } else {
            keys.append(KeyHUDRecord(t: t, tokens: tokens, isText: isText))
        }
        lock.unlock()
    }

    func addAnnotation(startT: Double, endT: Double, text: String, x: Double?, y: Double?) {
        lock.lock()
        annotations.append(AnnotationRecord(startT: startT, endT: endT, text: text, x: x, y: y))
        lock.unlock()
    }

    func snapshot(fps: Int, width: Double, height: Double, scale: Double, duration: Double) -> TelemetryExport {
        lock.lock()
        defer { lock.unlock() }
        return TelemetryExport(
            fps: fps, width: width, height: height, scale: scale, duration: duration,
            cursorSamples: cursorSamples, clicks: clicks, scrolls: scrolls, keys: keys, annotations: annotations
        )
    }
}

// MARK: - Normalized / Compiled Schedule

struct ResolvedAction {
    let type: String
    let startT: Double
    let endT: Double
    let raw: ScriptAction
    let resolvedFrom: CGPoint?
    let resolvedTo: CGPoint?
}

func resolvePoint(x: Double, y: Double, space: String, captureRect: CGRect) -> CGPoint {
    switch space.lowercased() {
    case "normalized":
        return CGPoint(x: x * captureRect.width, y: y * captureRect.height)
    case "screen":
        return CGPoint(x: x - captureRect.origin.x, y: y - captureRect.origin.y)
    default: // "window"
        return CGPoint(x: x, y: y)
    }
}

func resolvePoint(x: Double?, y: Double?, fallback: CGPoint, space: String, captureRect: CGRect) -> CGPoint {
    let supplied = resolvePoint(x: x ?? 0, y: y ?? 0, space: space, captureRect: captureRect)
    return CGPoint(x: x == nil ? fallback.x : supplied.x, y: y == nil ? fallback.y : supplied.y)
}

func compileSchedule(script: DriveScript, captureRect: CGRect) -> ([ResolvedAction], Double) {
    let space = script.coordSpace ?? "window"
    var resolved: [ResolvedAction] = []
    var lastEnd: Double = 0
    var lastCursorT: Double = 0
    var lastCursorPt = CGPoint(x: captureRect.width * 0.5, y: captureRect.height * 0.5)
    var hasCursorInit = false

    for action in script.actions {
        let inferredType: String
        if let explicit = action.type?.lowercased() {
            inferredType = explicit
        } else if action.x != nil && action.y != nil {
            inferredType = "move"
        } else if action.combo != nil || action.key != nil {
            inferredType = "key"
        } else if action.text != nil {
            inferredType = "type"
        } else {
            inferredType = "wait"
        }

        let explicitT = action.t
        let startFromPrev = lastEnd + (action.dt ?? 0)

        switch inferredType {
        case "move":
            let targetPt = resolvePoint(
                x: action.x, y: action.y, fallback: lastCursorPt, space: space, captureRect: captureRect
            )
            if let dur = action.duration {
                let s = explicitT ?? startFromPrev
                let e = s + max(0, dur)
                let fromPt = hasCursorInit ? lastCursorPt : targetPt
                resolved.append(ResolvedAction(type: "move", startT: s, endT: e, raw: action, resolvedFrom: fromPt, resolvedTo: targetPt))
                lastCursorPt = targetPt; lastCursorT = e; lastEnd = max(lastEnd, e); hasCursorInit = true
            } else if let targetT = explicitT {
                if !hasCursorInit || targetT <= lastCursorT {
                    resolved.append(ResolvedAction(type: "move", startT: targetT, endT: targetT, raw: action, resolvedFrom: targetPt, resolvedTo: targetPt))
                    lastCursorPt = targetPt; lastCursorT = targetT; lastEnd = max(lastEnd, targetT); hasCursorInit = true
                } else {
                    resolved.append(ResolvedAction(type: "move", startT: lastCursorT, endT: targetT, raw: action, resolvedFrom: lastCursorPt, resolvedTo: targetPt))
                    lastCursorPt = targetPt; lastCursorT = targetT; lastEnd = max(lastEnd, targetT); hasCursorInit = true
                }
            } else {
                let s = startFromPrev
                let e = s + 0.4
                let fromPt = hasCursorInit ? lastCursorPt : targetPt
                resolved.append(ResolvedAction(type: "move", startT: s, endT: e, raw: action, resolvedFrom: fromPt, resolvedTo: targetPt))
                lastCursorPt = targetPt; lastCursorT = e; lastEnd = max(lastEnd, e); hasCursorInit = true
            }

        case "drag":
            let s = explicitT ?? startFromPrev
            let dur = max(0.05, action.duration ?? 0.5)
            let fromPt: CGPoint
            if let fx = action.fromX, let fy = action.fromY {
                fromPt = resolvePoint(x: fx, y: fy, space: space, captureRect: captureRect)
            } else {
                fromPt = lastCursorPt
            }
            let toPt = resolvePoint(
                x: action.x, y: action.y, fallback: fromPt, space: space, captureRect: captureRect
            )
            let e = s + dur
            resolved.append(ResolvedAction(type: "drag", startT: s, endT: e, raw: action, resolvedFrom: fromPt, resolvedTo: toPt))
            lastCursorPt = toPt; lastCursorT = e; lastEnd = max(lastEnd, e); hasCursorInit = true

        case "click", "doubleclick", "rightclick", "mousedown", "mouseup":
            let s = explicitT ?? startFromPrev
            let dur = action.hold ?? action.duration ?? 0.06
            var pt = lastCursorPt
            if let ax = action.x, let ay = action.y {
                pt = resolvePoint(x: ax, y: ay, space: space, captureRect: captureRect)
                lastCursorPt = pt; hasCursorInit = true
            }
            let e = s + max(0, dur)
            resolved.append(ResolvedAction(type: inferredType, startT: s, endT: e, raw: action, resolvedFrom: pt, resolvedTo: pt))
            lastCursorT = max(lastCursorT, e); lastEnd = max(lastEnd, e)

        case "scroll":
            let s = explicitT ?? startFromPrev
            let dur = max(0.05, action.duration ?? 0.35)
            let e = s + dur
            var pt = lastCursorPt
            if let ax = action.x, let ay = action.y {
                pt = resolvePoint(x: ax, y: ay, space: space, captureRect: captureRect)
                lastCursorPt = pt; hasCursorInit = true
            }
            resolved.append(ResolvedAction(type: "scroll", startT: s, endT: e, raw: action, resolvedFrom: pt, resolvedTo: pt))
            lastEnd = max(lastEnd, e)

        case "type":
            let s = explicitT ?? startFromPrev
            let text = action.text ?? ""
            let interval = action.interval ?? 0.055
            let dur = action.duration ?? (Double(max(1, text.count)) * interval)
            let e = s + dur
            resolved.append(ResolvedAction(type: "type", startT: s, endT: e, raw: action, resolvedFrom: nil, resolvedTo: nil))
            lastEnd = max(lastEnd, e)

        case "annotation", "caption":
            let s = explicitT ?? startFromPrev
            let dur = action.duration ?? 2.0
            let e = s + dur
            let pt = (action.x != nil && action.y != nil)
                ? resolvePoint(x: action.x!, y: action.y!, space: space, captureRect: captureRect)
                : nil
            resolved.append(ResolvedAction(type: "annotation", startT: s, endT: e, raw: action, resolvedFrom: pt, resolvedTo: pt))
            lastEnd = max(lastEnd, e)

        case "wait":
            let s = explicitT ?? startFromPrev
            let dur = action.duration ?? 0.5
            let e = s + dur
            resolved.append(ResolvedAction(type: "wait", startT: s, endT: e, raw: action, resolvedFrom: nil, resolvedTo: nil))
            lastEnd = max(lastEnd, e)

        default:
            let s = explicitT ?? startFromPrev
            let dur = action.hold ?? action.duration ?? 0.04
            let e = s + max(0, dur)
            resolved.append(ResolvedAction(type: inferredType, startT: s, endT: e, raw: action, resolvedFrom: nil, resolvedTo: nil))
            lastEnd = max(lastEnd, e)
        }
    }

    let padding = script.padding ?? 0.5
    let totalDuration = max(script.duration ?? 0, lastEnd + padding)
    return (resolved, max(0.2, totalDuration))
}

// MARK: - Headless Input Event Dispatcher

final class InputDriver {
    var captureOrigin: CGPoint
    let targetPID: pid_t?
    let targetWindow: WindowInfo?
    let headless: Bool        // true = never move real cursor or steal focus (postToPid + privateState)
    let virtualOnly: Bool     // true = record virtual telemetry only; send zero input events
    let axClick: Bool         // true = prefer AXUIElement press/menu actions on background app
    let allowShell: Bool
    let timeline: TimelineRecorder

    // Private event source isolates synthetic events from your physical mouse/keyboard modifiers
    private let source: CGEventSource?
    private(set) var currentLocalPt: CGPoint
    private(set) var pressedButton: CGMouseButton?
    private(set) var cursorStyle: String

    init(captureRect: CGRect, targetWindow: WindowInfo?, headless: Bool, virtualOnly: Bool,
         axClick: Bool, allowShell: Bool, initialStyle: String, timeline: TimelineRecorder) {
        self.captureOrigin = captureRect.origin
        self.targetWindow = targetWindow
        self.targetPID = targetWindow?.pid
        self.headless = headless
        self.virtualOnly = virtualOnly
        self.axClick = axClick
        self.allowShell = allowShell
        self.cursorStyle = initialStyle
        self.timeline = timeline
        self.source = CGEventSource(stateID: headless ? .privateState : .hidSystemState)
        self.currentLocalPt = CGPoint(x: captureRect.width * 0.5, y: captureRect.height * 0.5)
    }

    func updateCaptureOrigin(x: Double?, y: Double?) {
        if let x = x { captureOrigin.x = CGFloat(x) }
        if let y = y { captureOrigin.y = CGFloat(y) }
    }

    private func toGlobal(_ local: CGPoint) -> CGPoint {
        CGPoint(x: captureOrigin.x + local.x, y: captureOrigin.y + local.y)
    }

    private func attachTargetWindow(_ ev: CGEvent) {
        guard headless, let win = targetWindow else { return }
        ev.setIntegerValueField(.eventTargetUnixProcessID, value: Int64(win.pid))
        // Window-under-mouse fields let background apps route clicks/hovers to the right window even when occluded
        if let f1 = CGEventField(rawValue: 91) {
            ev.setIntegerValueField(f1, value: Int64(win.id))
        }
        if let f2 = CGEventField(rawValue: 92) {
            ev.setIntegerValueField(f2, value: Int64(win.id))
        }
    }

    private func post(_ event: CGEvent?) {
        guard !virtualOnly, let ev = event else { return }
        if headless {
            // Strictly target the background PID — NEVER touch the physical HID tap or move the real cursor
            guard let pid = targetPID else { return }
            attachTargetWindow(ev)
            ev.postToPid(pid)
        } else {
            ev.post(tap: .cghidEventTap)
        }
    }

    /// Attempts a completely headless Accessibility press/context-menu action on the background app's UI element
    /// at the given global point without moving the physical cursor or activating the app.
    private func tryAXClick(atGlobal g: CGPoint, button: String?) -> Bool {
        guard !virtualOnly, headless, axClick, let pid = targetPID else { return false }
        let axApp = AXUIElementCreateApplication(pid)
        var elOpt: AXUIElement?
        let status = AXUIElementCopyElementAtPosition(axApp, Float(g.x), Float(g.y), &elOpt)
        guard status == .success, var current = elOpt else { return false }

        let desiredAction: String = (button?.lowercased() == "right")
            ? (kAXShowMenuAction as String)
            : (kAXPressAction as String)

        for _ in 0..<5 {
            var actionsRef: CFArray?
            if AXUIElementCopyActionNames(current, &actionsRef) == .success,
               let actions = actionsRef as? [String],
               actions.contains(desiredAction) {
                if AXUIElementPerformAction(current, desiredAction as CFString) == .success {
                    return true
                }
            }
            var parentObj: AnyObject?
            guard AXUIElementCopyAttributeValue(current, kAXParentAttribute as CFString, &parentObj) == .success,
                  let parentVal = parentObj,
                  CFGetTypeID(parentVal) == AXUIElementGetTypeID() else {
                break
            }
            current = (parentVal as! AXUIElement)
        }
        return false
    }

    func moveTo(_ local: CGPoint, t: Double) {
        let prev = currentLocalPt
        currentLocalPt = local
        let g = toGlobal(local)
        let type: CGEventType
        let btn: CGMouseButton
        if let held = pressedButton {
            btn = held
            switch held {
            case .left: type = .leftMouseDragged
            case .right: type = .rightMouseDragged
            default: type = .otherMouseDragged
            }
        } else {
            type = .mouseMoved
            btn = .left
        }
        if let ev = CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: g, mouseButton: btn) {
            ev.setIntegerValueField(.mouseEventDeltaX, value: Int64((local.x - prev.x).rounded()))
            ev.setIntegerValueField(.mouseEventDeltaY, value: Int64((local.y - prev.y).rounded()))
            ev.flags = []
            post(ev)
        }
        timeline.addCursor(t: t, pt: local, pressed: pressedButton != nil, style: cursorStyle)
    }

    private func mouseButtonSpec(_ name: String?) -> (CGMouseButton, CGEventType, CGEventType, String) {
        switch name?.lowercased() {
        case "right": return (.right, .rightMouseDown, .rightMouseUp, "right")
        case "middle", "center": return (.center, .otherMouseDown, .otherMouseUp, "middle")
        default: return (.left, .leftMouseDown, .leftMouseUp, "left")
        }
    }

    func mouseDown(at local: CGPoint, button: String?, modifiers: [String]?, clickState: Int = 1, t: Double) {
        currentLocalPt = local
        let g = toGlobal(local)
        let (btn, downType, _, btnLabel) = mouseButtonSpec(button)
        pressedButton = btn
        let (flags, modGlyphs) = parseModifiers(modifiers ?? [])
        if let ev = CGEvent(mouseEventSource: source, mouseType: downType, mouseCursorPosition: g, mouseButton: btn) {
            ev.setIntegerValueField(.mouseEventClickState, value: Int64(clickState))
            ev.flags = flags
            post(ev)
        }
        timeline.addCursor(t: t, pt: local, pressed: true, style: cursorStyle)
        if clickState == 1 {
            timeline.addClick(t: t, pt: local, button: btnLabel, count: 1)
            if !modGlyphs.isEmpty {
                timeline.addKey(t: t, tokens: modGlyphs + ["Click"], isText: false)
            }
        }
    }

    func mouseUp(at local: CGPoint, button: String?, modifiers: [String]?, clickState: Int = 1, t: Double) {
        currentLocalPt = local
        let g = toGlobal(local)
        let (btn, _, upType, _) = mouseButtonSpec(button)
        pressedButton = nil
        let (flags, _) = parseModifiers(modifiers ?? [])
        if let ev = CGEvent(mouseEventSource: source, mouseType: upType, mouseCursorPosition: g, mouseButton: btn) {
            ev.setIntegerValueField(.mouseEventClickState, value: Int64(clickState))
            ev.flags = flags
            post(ev)
        }
        timeline.addCursor(t: t, pt: local, pressed: false, style: cursorStyle)
    }

    func click(at local: CGPoint, button: String?, count: Int, modifiers: [String]?, hold: Double, t: Double) {
        currentLocalPt = local
        let g = toGlobal(local)
        let (btn, downType, upType, btnLabel) = mouseButtonSpec(button)
        let (flags, modGlyphs) = parseModifiers(modifiers ?? [])
        timeline.addClick(t: t, pt: local, button: btnLabel, count: count)
        if !modGlyphs.isEmpty {
            timeline.addKey(t: t, tokens: modGlyphs + ["Click"], isText: false)
        }

        // Optional Accessibility press for single unmodified left/right clicks in headless mode
        if count == 1 && flags.isEmpty && tryAXClick(atGlobal: g, button: button) {
            timeline.addCursor(t: t, pt: local, pressed: true, style: cursorStyle)
            if hold > 0 { Thread.sleep(forTimeInterval: hold) }
            timeline.addCursor(t: t + hold, pt: local, pressed: false, style: cursorStyle)
            return
        }

        let clickStart = ProcessInfo.processInfo.systemUptime
        func sampleTime() -> Double { t + ProcessInfo.processInfo.systemUptime - clickStart }
        for c in 1...max(1, count) {
            pressedButton = btn
            if let down = CGEvent(mouseEventSource: source, mouseType: downType, mouseCursorPosition: g, mouseButton: btn) {
                down.setIntegerValueField(.mouseEventClickState, value: Int64(c))
                down.flags = flags
                post(down)
            }
            timeline.addCursor(t: sampleTime(), pt: local, pressed: true, style: cursorStyle)
            if hold > 0 { Thread.sleep(forTimeInterval: hold) }
            pressedButton = nil
            if let up = CGEvent(mouseEventSource: source, mouseType: upType, mouseCursorPosition: g, mouseButton: btn) {
                up.setIntegerValueField(.mouseEventClickState, value: Int64(c))
                up.flags = flags
                post(up)
            }
            timeline.addCursor(t: sampleTime(), pt: local, pressed: false, style: cursorStyle)
            if c < count { Thread.sleep(forTimeInterval: 0.05) }
        }
    }

    func scrollStep(dx: Double, dy: Double, t: Double) {
        let g = toGlobal(currentLocalPt)
        if let ev = CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 2,
                            wheel1: Int32(dy.rounded()), wheel2: Int32(dx.rounded()), wheel3: 0) {
            ev.location = g
            ev.flags = []
            post(ev)
        }
        timeline.addScroll(t: t, pt: currentLocalPt, dx: dx, dy: dy)
    }

    func sendKey(key: String?, combo: String?, modifiers: [String]?, downOnly: Bool = false, upOnly: Bool = false, hold: Double = 0.03, t: Double) {
        let (spec, flags, tokens) = parseKeyCombo(key: key, combo: combo, modifiers: modifiers)
        guard let keySpec = spec else {
            err("Warning: unknown key.")
            return
        }
        if !upOnly {
            if let ev = CGEvent(keyboardEventSource: source, virtualKey: keySpec.code, keyDown: true) {
                ev.flags = flags
                post(ev)
            }
            if !tokens.isEmpty { timeline.addKey(t: t, tokens: tokens, isText: false) }
        }
        if !downOnly && !upOnly && hold > 0 {
            Thread.sleep(forTimeInterval: hold)
        }
        if !downOnly {
            if let ev = CGEvent(keyboardEventSource: source, virtualKey: keySpec.code, keyDown: false) {
                ev.flags = flags
                post(ev)
            }
        }
    }

    func typeChar(_ ch: Character, t: Double, recordHUD: Bool = true) {
        if ch == "\n" {
            sendKey(key: "return", combo: nil, modifiers: nil, hold: 0.015, t: t)
            return
        }
        if ch == "\t" {
            sendKey(key: "tab", combo: nil, modifiers: nil, hold: 0.015, t: t)
            return
        }
        var utf16 = Array(String(ch).utf16)
        if let down = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: true) {
            down.flags = []
            down.keyboardSetUnicodeString(stringLength: utf16.count, unicodeString: &utf16)
            post(down)
        }
        if let up = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: false) {
            up.flags = []
            up.keyboardSetUnicodeString(stringLength: utf16.count, unicodeString: &utf16)
            post(up)
        }
        if recordHUD {
            timeline.addKey(t: t, tokens: [String(ch)], isText: true)
        }
    }

    func injectTextHeadless(_ text: String, t: Double) {
        timeline.addKey(t: t, tokens: ["⌘", "V"], isText: false)
        for ch in text {
            typeChar(ch, t: t, recordHUD: false)
            Thread.sleep(forTimeInterval: 0.002)
        }
    }

    func setCursorStyle(_ style: String, t: Double) {
        cursorStyle = style.lowercased()
        timeline.addCursor(t: t, pt: currentLocalPt, pressed: pressedButton != nil, style: cursorStyle)
    }
}

// MARK: - Pixel Buffer Copy Helper

func copyPixelBuffer(from src: CVPixelBuffer, to dst: CVPixelBuffer) {
    CVPixelBufferLockBaseAddress(src, .readOnly)
    CVPixelBufferLockBaseAddress(dst, [])
    defer {
        CVPixelBufferUnlockBaseAddress(dst, [])
        CVPixelBufferUnlockBaseAddress(src, .readOnly)
    }
    guard let srcBase = CVPixelBufferGetBaseAddress(src),
          let dstBase = CVPixelBufferGetBaseAddress(dst) else { return }
    let srcBPR = CVPixelBufferGetBytesPerRow(src)
    let dstBPR = CVPixelBufferGetBytesPerRow(dst)
    let h = min(CVPixelBufferGetHeight(src), CVPixelBufferGetHeight(dst))
    let rowBytes = min(srcBPR, dstBPR)

    if srcBPR == dstBPR && CVPixelBufferGetHeight(src) == CVPixelBufferGetHeight(dst) {
        memcpy(dstBase, srcBase, srcBPR * h)
    } else {
        for y in 0..<h {
            memcpy(dstBase.advanced(by: y * dstBPR), srcBase.advanced(by: y * srcBPR), rowBytes)
        }
    }
}

// MARK: - ScreenCaptureKit Stream Collector

@available(macOS 12.3, *)
final class FrameCollector: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var latestCopy: CVPixelBuffer?
    private let width: Int
    private let height: Int
    let firstFrameSem = DispatchSemaphore(value: 0)
    private var signaled = false

    init(width: Int, height: Int) {
        self.width = width
        self.height = height
        super.init()
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen,
              CMSampleBufferIsValid(sampleBuffer),
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[SCStreamFrameInfo: Any]],
              let statusRaw = attachments.first?[.status] as? Int,
              let status = SCFrameStatus(rawValue: statusRaw),
              status == .complete,
              let srcBuf = CMSampleBufferGetImageBuffer(sampleBuffer) else {
            return
        }

        let w = CVPixelBufferGetWidth(srcBuf)
        let h = CVPixelBufferGetHeight(srcBuf)
        var copy: CVPixelBuffer?
        let attrs: [String: Any] = [kCVPixelBufferIOSurfacePropertiesKey as String: [:]]
        guard CVPixelBufferCreate(kCFAllocatorDefault, w, h, kCVPixelFormatType_32BGRA, attrs as CFDictionary, &copy) == kCVReturnSuccess,
              let dstBuf = copy else { return }

        copyPixelBuffer(from: srcBuf, to: dstBuf)

        lock.lock()
        latestCopy = dstBuf
        let shouldSignal = !signaled
        signaled = true
        lock.unlock()

        if shouldSignal {
            firstFrameSem.signal()
        }
    }

    private var stopped = false

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        lock.lock()
        stopped = true
        lock.unlock()
        err("Capture stream stopped unexpectedly.")
    }

    var stoppedUnexpectedly: Bool {
        lock.lock()
        defer { lock.unlock() }
        return stopped
    }

    func currentBuffer() -> CVPixelBuffer? {
        lock.lock()
        defer { lock.unlock() }
        return latestCopy
    }
}

// MARK: - Overlay Vector Renderer (CoreGraphics + CoreText)

struct OverlayStyle {
    let cursorSize: Double
    let clickColor: CGColor
    let rightClickColor: CGColor
    let trail: Bool
    let hudEnabled: Bool
    let hudPosition: String
    let hudFadeAfter: Double
    let hudFontSize: Double
}

func cgColor(fromHex hex: String?, fallback: (CGFloat, CGFloat, CGFloat)) -> CGColor {
    if var s = hex?.trimmingCharacters(in: .whitespacesAndNewlines) {
        if s.hasPrefix("#") { s.removeFirst() }
        if s.count == 6, let val = UInt32(s, radix: 16) {
            let r = CGFloat((val >> 16) & 0xFF) / 255.0
            let g = CGFloat((val >> 8) & 0xFF) / 255.0
            let b = CGFloat(val & 0xFF) / 255.0
            return CGColor(red: r, green: g, blue: b, alpha: 1.0)
        }
    }
    return CGColor(red: fallback.0, green: fallback.1, blue: fallback.2, alpha: 1.0)
}

func makeOverlayStyle(script: DriveScript) -> OverlayStyle {
    OverlayStyle(
        cursorSize: script.cursor?.size ?? 24.0,
        clickColor: cgColor(fromHex: script.cursor?.clickColor, fallback: (0.23, 0.51, 0.96)),
        rightClickColor: cgColor(fromHex: script.cursor?.rightClickColor, fallback: (0.96, 0.62, 0.04)),
        trail: script.cursor?.trail ?? false,
        hudEnabled: script.hud?.enabled ?? true,
        hudPosition: script.hud?.position?.lowercased() ?? "bottom-center",
        hudFadeAfter: script.hud?.fadeAfter ?? 1.4,
        hudFontSize: script.hud?.fontSize ?? 20.0
    )
}

func sampleCursorAt(t: Double, samples: [CursorSample], defaultPt: CGPoint, defaultStyle: String) -> (CGPoint, Bool, String) {
    guard !samples.isEmpty else { return (defaultPt, false, defaultStyle) }
    if t <= samples[0].t {
        let s = samples[0]
        return (CGPoint(x: s.x, y: s.y), s.pressed, s.style)
    }
    var lo = 0, hi = samples.count - 1
    while lo < hi {
        let mid = (lo + hi + 1) / 2
        if samples[mid].t <= t { lo = mid } else { hi = mid - 1 }
    }
    let a = samples[lo]
    if lo + 1 < samples.count {
        let b = samples[lo + 1]
        let span = b.t - a.t
        if span > 0.0001 && span < 0.15 {
            let f = (t - a.t) / span
            return (CGPoint(x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f), a.pressed, a.style)
        }
    }
    return (CGPoint(x: a.x, y: a.y), a.pressed, a.style)
}

func drawRoundedRect(_ ctx: CGContext, rect: CGRect, radius: CGFloat) {
    let path = CGPath(roundedRect: rect, cornerWidth: radius, cornerHeight: radius, transform: nil)
    ctx.addPath(path)
}

func drawText(_ ctx: CGContext, text: String, font: CTFont, color: CGColor, x: CGFloat, baselineY: CGFloat) {
    let attrs: [CFString: Any] = [
        kCTFontAttributeName: font,
        kCTForegroundColorAttributeName: color
    ]
    let attrStr = CFAttributedStringCreate(kCFAllocatorDefault, text as CFString, attrs as CFDictionary)!
    let line = CTLineCreateWithAttributedString(attrStr)
    ctx.saveGState()
    ctx.translateBy(x: x, y: baselineY)
    ctx.scaleBy(x: 1, y: -1)
    ctx.textPosition = .zero
    CTLineDraw(line, ctx)
    ctx.restoreGState()
}

func measureText(_ text: String, font: CTFont) -> (width: CGFloat, ascent: CGFloat, descent: CGFloat) {
    let attrs: [CFString: Any] = [kCTFontAttributeName: font]
    let attrStr = CFAttributedStringCreate(kCFAllocatorDefault, text as CFString, attrs as CFDictionary)!
    let line = CTLineCreateWithAttributedString(attrStr)
    var ascent: CGFloat = 0, descent: CGFloat = 0, leading: CGFloat = 0
    let w = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, &leading))
    return (w, ascent, descent)
}

func drawOverlay(into ctx: CGContext, t: Double, telemetry: TelemetryExport, style: OverlayStyle) {
    let w = CGFloat(telemetry.width)
    let h = CGFloat(telemetry.height)
    let defaultPt = CGPoint(x: w * 0.5, y: h * 0.5)

    // 1. Optional cursor trail
    if style.trail {
        let trailWindow = 0.25
        let recent = telemetry.cursorSamples.filter { $0.t >= t - trailWindow && $0.t <= t && $0.style != "hidden" }
        for s in recent {
            let age = (t - s.t) / trailWindow
            let alpha = CGFloat(max(0, 1 - age)) * 0.35
            let r = CGFloat(max(2.0, (1 - age) * 6.0))
            ctx.saveGState()
            ctx.setFillColor(style.clickColor.copy(alpha: alpha) ?? CGColor(red: 0.3, green: 0.6, blue: 1, alpha: alpha))
            ctx.fillEllipse(in: CGRect(x: CGFloat(s.x) - r, y: CGFloat(s.y) - r, width: r * 2, height: r * 2))
            ctx.restoreGState()
        }
    }

    // 2. Click ripples
    let rippleDuration = 0.45
    for c in telemetry.clicks where t >= c.t && t <= c.t + rippleDuration {
        let p = (t - c.t) / rippleDuration
        let eased = evaluateEasing("easeOutCubic", t: p)
        let alpha = CGFloat(1.0 - p)
        let baseColor = (c.button == "right") ? style.rightClickColor : style.clickColor

        let ringCount = c.count >= 2 ? 2 : 1
        for ring in 0..<ringCount {
            let offset = Double(ring) * 0.12
            let rp = max(0, min(1, (p - offset) / (1 - offset)))
            if rp <= 0 { continue }
            let re = evaluateEasing("easeOutCubic", t: rp)
            let radius = CGFloat(7.0 + re * 30.0)
            ctx.saveGState()
            ctx.setStrokeColor(baseColor.copy(alpha: alpha * 0.9)!)
            ctx.setLineWidth(CGFloat(3.0 * (1.0 - rp) + 1.0))
            ctx.strokeEllipse(in: CGRect(x: CGFloat(c.x) - radius, y: CGFloat(c.y) - radius, width: radius * 2, height: radius * 2))
            if ring == 0 && p < 0.25 {
                let fillR = CGFloat(8.0 + eased * 12.0)
                ctx.setFillColor(baseColor.copy(alpha: CGFloat(0.35 * (1.0 - p / 0.25)))!)
                ctx.fillEllipse(in: CGRect(x: CGFloat(c.x) - fillR, y: CGFloat(c.y) - fillR, width: fillR * 2, height: fillR * 2))
            }
            ctx.restoreGState()
        }
    }

    // 3. Scroll indicator badge near cursor
    let scrollFade = 0.4
    if let lastScroll = telemetry.scrolls.last(where: { t >= $0.t && t <= $0.t + scrollFade }) {
        let p = (t - lastScroll.t) / scrollFade
        let alpha = CGFloat(1.0 - p)
        let glyph: String
        if abs(lastScroll.dy) >= abs(lastScroll.dx) {
            glyph = lastScroll.dy >= 0 ? "↑" : "↓"
        } else {
            glyph = lastScroll.dx >= 0 ? "←" : "→"
        }
        let pillRect = CGRect(x: CGFloat(lastScroll.x) + 18, y: CGFloat(lastScroll.y) - 10, width: 26, height: 26)
        ctx.saveGState()
        ctx.setFillColor(CGColor(red: 0.08, green: 0.08, blue: 0.11, alpha: 0.8 * alpha))
        drawRoundedRect(ctx, rect: pillRect, radius: 13)
        ctx.fillPath()
        let font = CTFontCreateUIFontForLanguage(.system, 14, nil)!
        let m = measureText(glyph, font: font)
        drawText(ctx, text: glyph, font: font,
                 color: CGColor(red: 1, green: 1, blue: 1, alpha: alpha),
                 x: pillRect.midX - m.width / 2, baselineY: pillRect.midY + m.ascent / 2 - 1)
        ctx.restoreGState()
    }

    // 4. Cursor
    let (pt, pressed, curStyle) = sampleCursorAt(t: t, samples: telemetry.cursorSamples, defaultPt: defaultPt, defaultStyle: "arrow")
    if curStyle != "hidden" {
        let scaleFactor = CGFloat((style.cursorSize / 24.0) * (pressed ? 0.88 : 1.0))
        ctx.saveGState()
        ctx.translateBy(x: pt.x, y: pt.y)
        ctx.scaleBy(x: scaleFactor, y: scaleFactor)
        ctx.setShadow(offset: CGSize(width: 0, height: 2), blur: 4, color: CGColor(red: 0, green: 0, blue: 0, alpha: 0.42))

        switch curStyle {
        case "pointer":
            let r: CGFloat = 11
            ctx.setFillColor(pressed ? style.clickColor : CGColor(red: 1, green: 1, blue: 1, alpha: 0.92))
            ctx.setStrokeColor(CGColor(red: 0.07, green: 0.07, blue: 0.1, alpha: 0.95))
            ctx.setLineWidth(2.2)
            ctx.fillEllipse(in: CGRect(x: -r, y: -r, width: r * 2, height: r * 2))
            ctx.strokeEllipse(in: CGRect(x: -r, y: -r, width: r * 2, height: r * 2))

        case "crosshair":
            ctx.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.95))
            ctx.setLineWidth(3.5)
            ctx.move(to: CGPoint(x: -11, y: 0)); ctx.addLine(to: CGPoint(x: 11, y: 0))
            ctx.move(to: CGPoint(x: 0, y: -11)); ctx.addLine(to: CGPoint(x: 0, y: 11))
            ctx.strokePath()
            ctx.setStrokeColor(CGColor(red: 0.07, green: 0.07, blue: 0.1, alpha: 1))
            ctx.setLineWidth(1.5)
            ctx.move(to: CGPoint(x: -10, y: 0)); ctx.addLine(to: CGPoint(x: 10, y: 0))
            ctx.move(to: CGPoint(x: 0, y: -10)); ctx.addLine(to: CGPoint(x: 0, y: 10))
            ctx.strokePath()

        case "ibeam":
            ctx.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.95))
            ctx.setLineWidth(3.2)
            ctx.move(to: CGPoint(x: -5, y: -11)); ctx.addLine(to: CGPoint(x: 5, y: -11))
            ctx.move(to: CGPoint(x: 0, y: -11)); ctx.addLine(to: CGPoint(x: 0, y: 11))
            ctx.move(to: CGPoint(x: -5, y: 11)); ctx.addLine(to: CGPoint(x: 5, y: 11))
            ctx.strokePath()
            ctx.setStrokeColor(CGColor(red: 0.07, green: 0.07, blue: 0.1, alpha: 1))
            ctx.setLineWidth(1.4)
            ctx.move(to: CGPoint(x: -4, y: -11)); ctx.addLine(to: CGPoint(x: 4, y: -11))
            ctx.move(to: CGPoint(x: 0, y: -11)); ctx.addLine(to: CGPoint(x: 0, y: 11))
            ctx.move(to: CGPoint(x: -4, y: 11)); ctx.addLine(to: CGPoint(x: 4, y: 11))
            ctx.strokePath()

        default: // macOS-style arrow pointer
            let arrow = CGMutablePath()
            arrow.move(to: CGPoint(x: 0, y: 0))
            arrow.addLine(to: CGPoint(x: 0, y: 21))
            arrow.addLine(to: CGPoint(x: 5.2, y: 16.2))
            arrow.addLine(to: CGPoint(x: 9.2, y: 24.5))
            arrow.addLine(to: CGPoint(x: 12.2, y: 23.1))
            arrow.addLine(to: CGPoint(x: 8.2, y: 14.8))
            arrow.addLine(to: CGPoint(x: 14.8, y: 14.8))
            arrow.closeSubpath()

            ctx.addPath(arrow)
            ctx.setFillColor(CGColor(red: 0.07, green: 0.07, blue: 0.09, alpha: 1.0))
            ctx.fillPath()
            ctx.addPath(arrow)
            ctx.setStrokeColor(CGColor(red: 1.0, green: 1.0, blue: 1.0, alpha: 1.0))
            ctx.setLineWidth(1.6)
            ctx.setLineJoin(.round)
            ctx.strokePath()
        }
        ctx.restoreGState()
    }

    // 5. Annotations / Callouts
    for ann in telemetry.annotations where t >= ann.startT && t <= ann.endT {
        let fadeIn = min(1.0, (t - ann.startT) / 0.18)
        let fadeOut = min(1.0, (ann.endT - t) / 0.22)
        let alpha = CGFloat(max(0, min(fadeIn, fadeOut)))
        let font = CTFontCreateUIFontForLanguage(.system, 16, nil)!
        let m = measureText(ann.text, font: font)
        let padX: CGFloat = 16, padY: CGFloat = 10
        let boxW = m.width + padX * 2
        let boxH = m.ascent + m.descent + padY * 2
        let cx = ann.x.map { CGFloat($0) } ?? (w * 0.5)
        let cy = ann.y.map { CGFloat($0) } ?? 52.0
        let rect = CGRect(x: max(12, min(w - boxW - 12, cx - boxW / 2)),
                          y: max(12, min(h - boxH - 12, cy - boxH / 2)),
                          width: boxW, height: boxH)

        ctx.saveGState()
        ctx.setShadow(offset: CGSize(width: 0, height: 4), blur: 12, color: CGColor(red: 0, green: 0, blue: 0, alpha: 0.35 * alpha))
        ctx.setFillColor(CGColor(red: 0.09, green: 0.10, blue: 0.14, alpha: 0.92 * alpha))
        drawRoundedRect(ctx, rect: rect, radius: 10)
        ctx.fillPath()
        ctx.setShadow(offset: .zero, blur: 0, color: nil)
        ctx.setStrokeColor(style.clickColor.copy(alpha: 0.65 * alpha)!)
        ctx.setLineWidth(1.2)
        drawRoundedRect(ctx, rect: rect, radius: 10)
        ctx.strokePath()
        drawText(ctx, text: ann.text, font: font,
                 color: CGColor(red: 1, green: 1, blue: 1, alpha: alpha),
                 x: rect.minX + padX, baselineY: rect.minY + padY + m.ascent)
        ctx.restoreGState()
    }

    // 6. Keyboard HUD
    if style.hudEnabled {
        let fadeWindow = style.hudFadeAfter
        if let active = telemetry.keys.last(where: { t >= $0.t && t <= $0.t + fadeWindow }) {
            let age = t - active.t
            let fadeStart = fadeWindow * 0.65
            let alpha: CGFloat = age < fadeStart ? 1.0 : CGFloat(max(0, 1.0 - (age - fadeStart) / max(0.05, fadeWindow - fadeStart)))

            let font = CTFontCreateUIFontForLanguage(.system, CGFloat(style.hudFontSize), nil)!
            let chipPadX: CGFloat = active.isText ? 14 : 11
            let chipPadY: CGFloat = 8
            let chipGap: CGFloat = 8
            let outerPadX: CGFloat = 12
            let outerPadY: CGFloat = 10

            let chipMeasures = active.tokens.map { measureText($0, font: font) }
            let chipWidths = chipMeasures.map { max(active.isText ? 28 : 34, $0.width + chipPadX * 2) }
            let maxAscent = chipMeasures.map(\.ascent).max() ?? CGFloat(style.hudFontSize)
            let maxDescent = chipMeasures.map(\.descent).max() ?? 4
            let chipH = maxAscent + maxDescent + chipPadY * 2
            let totalW = chipWidths.reduce(0, +) + chipGap * CGFloat(max(0, chipWidths.count - 1)) + outerPadX * 2
            let totalH = chipH + outerPadY * 2

            let margin: CGFloat = 28
            let originX: CGFloat
            let originY: CGFloat
            switch style.hudPosition {
            case "bottom-left":
                originX = margin; originY = h - totalH - margin
            case "bottom-right":
                originX = w - totalW - margin; originY = h - totalH - margin
            case "top-center":
                originX = (w - totalW) / 2; originY = margin
            case "top-right":
                originX = w - totalW - margin; originY = margin
            default: // bottom-center
                originX = (w - totalW) / 2; originY = h - totalH - margin
            }

            let container = CGRect(x: originX, y: originY, width: totalW, height: totalH)
            ctx.saveGState()
            ctx.setShadow(offset: CGSize(width: 0, height: 6), blur: 16, color: CGColor(red: 0, green: 0, blue: 0, alpha: 0.42 * alpha))
            ctx.setFillColor(CGColor(red: 0.08, green: 0.09, blue: 0.12, alpha: 0.86 * alpha))
            drawRoundedRect(ctx, rect: container, radius: 14)
            ctx.fillPath()
            ctx.setShadow(offset: .zero, blur: 0, color: nil)
            ctx.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.18 * alpha))
            ctx.setLineWidth(1.0)
            drawRoundedRect(ctx, rect: container, radius: 14)
            ctx.strokePath()

            var cursorX = originX + outerPadX
            for (idx, token) in active.tokens.enumerated() {
                let cw = chipWidths[idx]
                let chipRect = CGRect(x: cursorX, y: originY + outerPadY, width: cw, height: chipH)
                if !active.isText {
                    ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.12 * alpha))
                    drawRoundedRect(ctx, rect: chipRect, radius: 8)
                    ctx.fillPath()
                    ctx.setStrokeColor(CGColor(red: 1, green: 1, blue: 1, alpha: 0.22 * alpha))
                    ctx.setLineWidth(1.0)
                    drawRoundedRect(ctx, rect: chipRect, radius: 8)
                    ctx.strokePath()
                }
                let m = chipMeasures[idx]
                drawText(ctx, text: token, font: font,
                         color: CGColor(red: 1, green: 1, blue: 1, alpha: 0.96 * alpha),
                         x: chipRect.midX - m.width / 2,
                         baselineY: chipRect.minY + chipPadY + maxAscent)
                cursorX += cw + chipGap
            }
            ctx.restoreGState()
        }
    }
}

// MARK: - Video Writers (App Layer, Transparent Overlay Layer, Compositor)

func makeVideoWriter(url: URL, width: Int, height: Int, fps: Int, codec: AVVideoCodecType, isAlpha: Bool, realTime: Bool = true) throws
    -> (AVAssetWriter, AVAssetWriterInput, AVAssetWriterInputPixelBufferAdaptor)
{
    try? FileManager.default.removeItem(at: url)
    let fileType: AVFileType = (!isAlpha && url.pathExtension.lowercased() == "mp4") ? .mp4 : .mov
    let writer = try AVAssetWriter(outputURL: url, fileType: fileType)

    var settings: [String: Any] = [
        AVVideoCodecKey: codec,
        AVVideoWidthKey: width,
        AVVideoHeightKey: height
    ]
    if codec == .hevcWithAlpha {
        settings[AVVideoCompressionPropertiesKey] = [
            kVTCompressionPropertyKey_TargetQualityForAlpha as String: 0.92
        ]
    } else if codec == .h264 {
        let bitrate = max(8_000_000, width * height * fps / 10)
        settings[AVVideoCompressionPropertiesKey] = [
            AVVideoAverageBitRateKey: bitrate,
            AVVideoExpectedSourceFrameRateKey: fps
        ]
    }

    let input = AVAssetWriterInput(mediaType: .video, outputSettings: settings)
    input.expectsMediaDataInRealTime = realTime && !isAlpha
    let attrs: [String: Any] = [
        kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA),
        kCVPixelBufferWidthKey as String: width,
        kCVPixelBufferHeightKey as String: height
    ]
    let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: attrs)
    guard writer.canAdd(input) else {
        throw NSError(domain: "winshot", code: 1, userInfo: [NSLocalizedDescriptionKey: "Unsupported video writer settings"])
    }
    writer.add(input)
    guard writer.startWriting() else {
        throw writer.error ?? NSError(domain: "winshot", code: 1, userInfo: [NSLocalizedDescriptionKey: "Failed to start AVAssetWriter"])
    }
    writer.startSession(atSourceTime: .zero)
    return (writer, input, adaptor)
}

func finishWriter(_ writer: AVAssetWriter, input: AVAssetWriterInput) throws {
    input.markAsFinished()
    let sem = DispatchSemaphore(value: 0)
    writer.finishWriting { sem.signal() }
    guard sem.wait(timeout: .now() + 10) == .success else {
        throw NSError(domain: "winshot", code: 5, userInfo: [NSLocalizedDescriptionKey: "Timed out finalizing video"])
    }
    if writer.status != .completed {
        throw writer.error ?? NSError(domain: "winshot", code: 2, userInfo: [NSLocalizedDescriptionKey: "AVAssetWriter failed"])
    }
}

func waitForWriter(_ writer: AVAssetWriter, input: AVAssetWriterInput) throws {
    let deadline = ProcessInfo.processInfo.systemUptime + 10
    while !input.isReadyForMoreMediaData {
        guard writer.status == .writing, ProcessInfo.processInfo.systemUptime < deadline else {
            throw writer.error ?? NSError(domain: "winshot", code: 6,
                                          userInfo: [NSLocalizedDescriptionKey: "Video writer did not become ready"])
        }
        Thread.sleep(forTimeInterval: 0.002)
    }
}

func renderOverlayVideo(url: URL, pixelWidth: Int, pixelHeight: Int, frameCount: Int, fps: Int,
                        codec: AVVideoCodecType, telemetry: TelemetryExport, style: OverlayStyle) throws {
    let (writer, input, adaptor) = try makeVideoWriter(url: url, width: pixelWidth, height: pixelHeight, fps: fps, codec: codec, isAlpha: true, realTime: false)
    let colorSpace = CGColorSpaceCreateDeviceRGB()
    let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
    let scale = CGFloat(telemetry.scale)

    for frameIdx in 0..<frameCount {
        try waitForWriter(writer, input: input)
        guard let pool = adaptor.pixelBufferPool else {
            throw NSError(domain: "winshot", code: 3, userInfo: [NSLocalizedDescriptionKey: "Overlay pixelBufferPool unavailable (try --overlay-codec prores4444)"])
        }
        var pbOpt: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &pbOpt)
        guard let pb = pbOpt else { continue }

        CVPixelBufferLockBaseAddress(pb, [])
        if let base = CVPixelBufferGetBaseAddress(pb),
           let ctx = CGContext(data: base, width: pixelWidth, height: pixelHeight, bitsPerComponent: 8,
                               bytesPerRow: CVPixelBufferGetBytesPerRow(pb), space: colorSpace, bitmapInfo: bitmapInfo) {
            ctx.clear(CGRect(x: 0, y: 0, width: pixelWidth, height: pixelHeight))
            ctx.translateBy(x: 0, y: CGFloat(pixelHeight))
            ctx.scaleBy(x: scale, y: -scale)
            let t = Double(frameIdx) / Double(fps)
            drawOverlay(into: ctx, t: t, telemetry: telemetry, style: style)
        }
        CVPixelBufferUnlockBaseAddress(pb, [])

        let pts = CMTime(value: CMTimeValue(frameIdx), timescale: CMTimeScale(fps))
        guard adaptor.append(pb, withPresentationTime: pts) else {
            throw writer.error ?? NSError(domain: "winshot", code: 7)
        }
    }

    try finishWriter(writer, input: input)
}

func compositeOverlayOntoVideo(appURL: URL, outputURL: URL, pixelWidth: Int, pixelHeight: Int, fps: Int,
                               telemetry: TelemetryExport, style: OverlayStyle) throws {
    let asset = AVURLAsset(url: appURL)
    let reader = try AVAssetReader(asset: asset)
    guard let track = asset.tracks(withMediaType: .video).first else {
        throw NSError(domain: "winshot", code: 4, userInfo: [NSLocalizedDescriptionKey: "No video track found in captured app video"])
    }
    let outputSettings: [String: Any] = [
        kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_32BGRA)
    ]
    let trackOutput = AVAssetReaderTrackOutput(track: track, outputSettings: outputSettings)
    reader.add(trackOutput)
    guard reader.startReading() else { throw reader.error ?? NSError(domain: "winshot", code: 8) }

    let (writer, input, adaptor) = try makeVideoWriter(url: outputURL, width: pixelWidth, height: pixelHeight, fps: fps, codec: .h264, isAlpha: false, realTime: false)

    let colorSpace = CGColorSpaceCreateDeviceRGB()
    let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
    let scale = CGFloat(telemetry.scale)

    while let sample = trackOutput.copyNextSampleBuffer() {
        guard let srcBuf = CMSampleBufferGetImageBuffer(sample) else { continue }
        let pts = CMSampleBufferGetPresentationTimeStamp(sample)
        try waitForWriter(writer, input: input)
        guard let pool = adaptor.pixelBufferPool else { continue }
        var dstOpt: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &dstOpt)
        guard let dstBuf = dstOpt else { continue }

        copyPixelBuffer(from: srcBuf, to: dstBuf)

        CVPixelBufferLockBaseAddress(dstBuf, [])
        if let base = CVPixelBufferGetBaseAddress(dstBuf),
           let ctx = CGContext(data: base, width: pixelWidth, height: pixelHeight, bitsPerComponent: 8,
                               bytesPerRow: CVPixelBufferGetBytesPerRow(dstBuf), space: colorSpace, bitmapInfo: bitmapInfo) {
            ctx.translateBy(x: 0, y: CGFloat(pixelHeight))
            ctx.scaleBy(x: scale, y: -scale)
            drawOverlay(into: ctx, t: pts.seconds, telemetry: telemetry, style: style)
        }
        CVPixelBufferUnlockBaseAddress(dstBuf, [])

        guard adaptor.append(dstBuf, withPresentationTime: pts) else {
            throw writer.error ?? NSError(domain: "winshot", code: 7)
        }
    }
    guard reader.status == .completed else { throw reader.error ?? NSError(domain: "winshot", code: 8) }

    try finishWriter(writer, input: input)
}

// MARK: - Drive & Record Orchestrator

final class FrameWriteStatus: @unchecked Sendable {
    // The frame worker is the only writer. Its DispatchGroup joins before the read.
    private(set) var written = 0
    private(set) var failed = false

    func recordAppend() {
        written += 1
    }

    func recordFailure() {
        failed = true
    }
}

struct RecordOptions {
    let outputPath: String
    let scriptPath: String
    let targetWindow: WindowInfo?
    let screenIndex: Int?
    let fpsOverride: Int?
    let scaleOverride: Double?
    let separateLayers: Bool
    let noOverlay: Bool
    let overlayCodecName: String
    let headless: Bool
    let virtualOnly: Bool
    let axClick: Bool
    let allowClipboard: Bool
    let allowShell: Bool
    let dryRun: Bool
    let keepShadow: Bool
}

func planError(_ script: DriveScript) -> String? {
    let types: Set<String> = ["move", "drag", "click", "doubleclick", "rightclick", "mousedown", "mouseup",
                              "scroll", "type", "annotation", "caption", "wait", "key", "hotkey", "shortcut",
                              "keydown", "keyup", "clipboard", "focus", "resize", "windowmove",
                              "cursorstyle", "screenshot", "shell"]
    if let space = script.coordSpace?.lowercased(), !["window", "screen", "normalized"].contains(space) {
        return "unknown coordinate space"
    }
    if script.actions.count > 10_000 { return "at most 10000 actions are supported" }
    for (index, action) in script.actions.enumerated() {
        if let type = action.type?.lowercased(), !types.contains(type) {
            return "unknown action at index \(index)"
        }
        let offsets = [action.t, action.dt]
        let timeFields = [action.duration, action.hold, action.interval, action.jitter]
        let coordinates = [action.x, action.y, action.fromX, action.fromY, action.arc, action.dx, action.dy,
                           action.width, action.height]
        if offsets.compactMap({ $0 }).contains(where: { abs($0) > 3600 }) ||
            timeFields.compactMap({ $0 }).contains(where: { !(0...3600).contains($0) }) ||
            coordinates.compactMap({ $0 }).contains(where: { abs($0) > 1_000_000 }) ||
            (action.text?.count ?? 0) > 10_000 ||
            !(1...100).contains(action.count ?? 1) {
            return "action at index \(index) exceeds supported limits"
        }
    }
    if [script.duration, script.padding].compactMap({ $0 }).contains(where: { !(0...3600).contains($0) }) {
        return "duration and padding must be between 0 and 3600 seconds"
    }
    return nil
}

@available(macOS 12.3, *)
func runDriveAndRecord(_ opts: RecordOptions) -> Int32 {
    // 1. Parse JSON script
    let scriptData: Data
    do {
        scriptData = try Data(contentsOf: URL(fileURLWithPath: opts.scriptPath))
    } catch {
        err("Failed to read script '\(opts.scriptPath)': \(error.localizedDescription)")
        return 1
    }

    let script: DriveScript
    do {
        script = try JSONDecoder().decode(DriveScript.self, from: scriptData)
    } catch {
        err("Invalid JSON in '\(opts.scriptPath)': \(error)")
        return 1
    }

    if let message = planError(script) {
        err("Invalid script: \(message)")
        return 1
    }
    // 2. Apply initial window setup (resize/move works headlessly via Accessibility; focus only in --foreground)
    var activeWindow = opts.targetWindow
    if let win = activeWindow, !opts.dryRun, !opts.virtualOnly {
        if !opts.headless {
            focusWindow(win)
            Thread.sleep(forTimeInterval: 0.15)
        }
        if let ws = script.window {
            setWindowFrame(pid: win.pid, title: win.title, x: ws.x, y: ws.y, width: ws.width, height: ws.height)
            Thread.sleep(forTimeInterval: 0.15)
            if let refreshed = listWindows(includeAll: true).first(where: { $0.id == win.id }) {
                activeWindow = refreshed
            }
        }
    }

    let filter: SCContentFilter
    let captureRect: CGRect
    // 3. Query ScreenCaptureKit content
    var scContent: SCShareableContent?
    var scError: Error?
    let sem = DispatchSemaphore(value: 0)
    SCShareableContent.getExcludingDesktopWindows(false, onScreenWindowsOnly: false) { content, error in
        scContent = content
        scError = error
        sem.signal()
    }
    guard sem.wait(timeout: .now() + 10) == .success else {
        err("Timed out retrieving shareable content.")
        return 1
    }

    if let e = scError {
        err("ScreenCaptureKit error (check Screen Recording permission): \(e.localizedDescription)")
        return 1
    }
    guard let content = scContent else {
        err("Unable to retrieve shareable content.")
        return 1
    }

    if let displayIdx = opts.screenIndex {
        guard displayIdx >= 0 && displayIdx < content.displays.count else {
            err("Display index \(displayIdx) out of range (available: 0..<\(content.displays.count)).")
            return 1
        }
        let disp = content.displays[displayIdx]
        filter = SCContentFilter(display: disp, excludingWindows: [])
        captureRect = disp.frame
    } else if let win = activeWindow {
        guard let scWin = content.windows.first(where: { Int($0.windowID) == win.id }) else {
            err("Window ID \(win.id) not found in ScreenCaptureKit.")
            return 1
        }
        filter = SCContentFilter(desktopIndependentWindow: scWin)
        captureRect = scWin.frame
    } else {
        err("No target window or display specified.")
        return 1
    }

    let fps = max(1, min(120, opts.fpsOverride ?? script.fps ?? 60))
    let defaultScale = Double(NSScreen.main?.backingScaleFactor ?? 2.0)
    let scale = max(1.0, opts.scaleOverride ?? defaultScale)
    guard scale.isFinite, captureRect.width * scale <= 8192, captureRect.height * scale <= 8192 else {
        err("Scaled dimensions must be finite and at most 8192 pixels per side.")
        return 1
    }
    let pixelWidth = max(2, (Int((captureRect.width * scale).rounded()) / 2) * 2)
    let pixelHeight = max(2, (Int((captureRect.height * scale).rounded()) / 2) * 2)

    let (schedule, totalDuration) = compileSchedule(script: script, captureRect: captureRect)

    // Never allow --screen mode to move the real cursor unless --foreground was explicitly passed
    guard totalDuration <= 3600 else {
        err("Resolved recording exceeds 3600 seconds.")
        return 1
    }
    var effectiveVirtualOnly = opts.virtualOnly
    if opts.headless && activeWindow == nil && !effectiveVirtualOnly {
        log("Headless mode requires a target window for background input; recording screen with virtual cursor overlay only (pass --foreground to drive a whole display).")
        effectiveVirtualOnly = true
    }

    if opts.dryRun {
        let modeDesc = effectiveVirtualOnly ? "virtual-only" : (opts.headless ? (opts.axClick ? "headless (postToPid + AX)" : "headless (postToPid)") : "foreground (HID)")
        print("Mode: \(modeDesc)")
        print("Target rect: \(Int(captureRect.width))x\(Int(captureRect.height)) @ \(scale)x -> \(pixelWidth)x\(pixelHeight) px, \(fps) fps")
        print(String(format: "Total duration: %.2fs (%d actions)", totalDuration, schedule.count))
        for a in schedule {
            print(String(format: "  [%6.2fs -> %6.2fs] %@", a.startT, a.endT, a.type))
        }
        return 0
    }

    if !effectiveVirtualOnly && !AXIsProcessTrusted() {
        err("Warning: Accessibility permission is not granted. Background mouse/keyboard events may be ignored.")
        err("Enable your terminal/winshot in: System Settings -> Privacy & Security -> Accessibility")
    }

    // 4. Configure SCStream
    let streamCfg = SCStreamConfiguration()
    streamCfg.width = pixelWidth
    streamCfg.height = pixelHeight
    streamCfg.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(fps))
    streamCfg.pixelFormat = kCVPixelFormatType_32BGRA
    streamCfg.showsCursor = false // Physical cursor stays hidden; synthetic cursor renders on overlay
    streamCfg.queueDepth = 5
    streamCfg.scalesToFit = true

    let collector = FrameCollector(width: pixelWidth, height: pixelHeight)
    let captureQueue = DispatchQueue(label: "winshot.capture", qos: .userInteractive)
    let stream = SCStream(filter: filter, configuration: streamCfg, delegate: collector)
    do {
        try stream.addStreamOutput(collector, type: .screen, sampleHandlerQueue: captureQueue)
    } catch {
        err("Failed to attach stream output: \(error.localizedDescription)")
        return 1
    }

    // 5. Resolve output paths
    let outURL = URL(fileURLWithPath: opts.outputPath)
    let stage: URL
    do {
        stage = try makeStagingDirectory(for: outURL)
    } catch {
        err("Cannot stage recording: \(error.localizedDescription)")
        return 1
    }
    defer { try? FileManager.default.removeItem(at: stage) }
    let finalBase = outURL.deletingPathExtension().path
    let stageOutput = stage.appendingPathComponent(outURL.lastPathComponent)
    let baseNoExt = stageOutput.deletingPathExtension().path
    let appURL: URL
    let overlayURL = URL(fileURLWithPath: baseNoExt + "_overlay.mov")
    let telemetryURL = URL(fileURLWithPath: baseNoExt + "_telemetry.json")
    var tempAppURL: URL? = nil

    if opts.separateLayers {
        appURL = URL(fileURLWithPath: baseNoExt + "_app.mov")
    } else if opts.noOverlay {
        appURL = stageOutput
    } else {
        let tmp = URL(fileURLWithPath: baseNoExt + "._winshot_tmp_app.mov")
        tempAppURL = tmp
        appURL = tmp
    }

    let appWriter: AVAssetWriter
    let appInput: AVAssetWriterInput
    let appAdaptor: AVAssetWriterInputPixelBufferAdaptor
    do {
        (appWriter, appInput, appAdaptor) = try makeVideoWriter(
            url: appURL, width: pixelWidth, height: pixelHeight, fps: fps, codec: .h264, isAlpha: false
        )
    } catch {
        err("Failed to create app video writer: \(error.localizedDescription)")
        return 1
    }

    // 6. Start SCStream and wait for first frame
    var startErr: Error?
    let startSem = DispatchSemaphore(value: 0)
    stream.startCapture { error in
        startErr = error
        startSem.signal()
    }
    guard startSem.wait(timeout: .now() + 10) == .success else {
        err("Timed out starting capture.")
        return 1
    }
    if let e = startErr {
        err("Failed to start capture: \(e.localizedDescription)")
        return 1
    }
    guard collector.firstFrameSem.wait(timeout: .now() + 3) == .success else {
        stream.stopCapture { _ in }
        err("Timed out waiting for the first capture frame.")
        return 1
    }

    let modeLabel = effectiveVirtualOnly ? "virtual-only" : (opts.headless ? "headless" : "foreground")
    log(String(format: "Recording [%@] %dx%d @ %d fps for %.2fs (%d actions)...", modeLabel, pixelWidth, pixelHeight, fps, totalDuration, schedule.count))

    // 7. Run Fixed-FPS App Frame Recorder concurrently with Action Engine
    let timeline = TimelineRecorder()
    let driver = InputDriver(
        captureRect: captureRect,
        targetWindow: activeWindow,
        headless: opts.headless,
        virtualOnly: effectiveVirtualOnly,
        axClick: opts.axClick,
        allowShell: opts.allowShell,
        initialStyle: script.cursor?.style ?? "arrow",
        timeline: timeline
    )

    let totalFrames = max(1, Int((totalDuration * Double(fps)).rounded()))
    let t0 = ProcessInfo.processInfo.systemUptime
    let group = DispatchGroup()

    let writeStatus = FrameWriteStatus()
    // Thread A: Write fixed-FPS frames to app layer
    group.enter()
    DispatchQueue(label: "winshot.appwriter", qos: .userInteractive).async {
        defer { group.leave() }
        for frameIdx in 0..<totalFrames {
            let targetTime = t0 + Double(frameIdx) / Double(fps)
            let waitSec = targetTime - ProcessInfo.processInfo.systemUptime
            if waitSec > 0.0005 {
                Thread.sleep(forTimeInterval: waitSec)
            }
            if collector.stoppedUnexpectedly { return }
            if let srcBuf = collector.currentBuffer(), appInput.isReadyForMoreMediaData,
               let pool = appAdaptor.pixelBufferPool {
                var dstOpt: CVPixelBuffer?
                CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, pool, &dstOpt)
                if let dstBuf = dstOpt {
                    copyPixelBuffer(from: srcBuf, to: dstBuf)
                    let pts = CMTime(value: CMTimeValue(frameIdx), timescale: CMTimeScale(fps))
                    guard appAdaptor.append(dstBuf, withPresentationTime: pts) else {
                        writeStatus.recordFailure()
                        return
                    }
                    writeStatus.recordAppend()
                }
            }
        }
    }

    // Thread B: Execute timeline actions precisely
    group.enter()
    DispatchQueue(label: "winshot.driver", qos: .userInteractive).async {
        defer { group.leave() }
        func nowRel() -> Double { ProcessInfo.processInfo.systemUptime - t0 }
        func sleepUntil(_ relT: Double) {
            let rem = (t0 + relT) - ProcessInfo.processInfo.systemUptime
            if rem > 0.0005 { Thread.sleep(forTimeInterval: rem) }
        }

        // Pre-populate annotations so overlay knows their exact ranges
        for a in schedule where a.type == "annotation" {
            if let txt = a.raw.text {
                timeline.addAnnotation(
                    startT: a.startT, endT: a.endT, text: txt,
                    x: a.resolvedTo.map { Double($0.x) },
                    y: a.resolvedTo.map { Double($0.y) }
                )
            }
        }

        let sorted = schedule.sorted { $0.startT < $1.startT }

        for act in sorted {
            sleepUntil(act.startT)
            if collector.stoppedUnexpectedly { return }
            let curT = nowRel()

            switch act.type {
            case "move":
                guard let from = act.resolvedFrom, let to = act.resolvedTo else { continue }
                let dur = act.endT - act.startT
                if dur <= 0.005 {
                    driver.moveTo(to, t: curT)
                } else {
                    let steps = max(2, Int((dur * 120.0).rounded()))
                    let arc = act.raw.arc ?? 0
                    for s in 0...steps {
                        let frac = Double(s) / Double(steps)
                        sleepUntil(act.startT + frac * dur)
                        let eased = evaluateEasing(act.raw.easing, t: frac)
                        let pt = interpolatePoint(from: from, to: to, progress: eased, arc: arc)
                        driver.moveTo(pt, t: nowRel())
                    }
                }

            case "drag":
                guard let from = act.resolvedFrom, let to = act.resolvedTo else { continue }
                let dur = max(0.05, act.endT - act.startT)
                let arc = act.raw.arc ?? 0
                driver.moveTo(from, t: nowRel())
                driver.mouseDown(at: from, button: act.raw.button, modifiers: act.raw.modifiers, t: nowRel())
                let steps = max(4, Int((dur * 120.0).rounded()))
                for s in 1...steps {
                    let frac = Double(s) / Double(steps)
                    sleepUntil(act.startT + frac * dur)
                    let eased = evaluateEasing(act.raw.easing, t: frac)
                    let pt = interpolatePoint(from: from, to: to, progress: eased, arc: arc)
                    driver.moveTo(pt, t: nowRel())
                }
                driver.mouseUp(at: to, button: act.raw.button, modifiers: act.raw.modifiers, t: nowRel())

            case "click":
                let pt = act.resolvedTo ?? driver.currentLocalPt
                driver.moveTo(pt, t: curT)
                driver.click(at: pt, button: act.raw.button, count: act.raw.count ?? 1,
                             modifiers: act.raw.modifiers, hold: act.raw.hold ?? 0.05, t: curT)

            case "doubleclick":
                let pt = act.resolvedTo ?? driver.currentLocalPt
                driver.moveTo(pt, t: curT)
                driver.click(at: pt, button: act.raw.button ?? "left", count: 2,
                             modifiers: act.raw.modifiers, hold: act.raw.hold ?? 0.04, t: curT)

            case "rightclick":
                let pt = act.resolvedTo ?? driver.currentLocalPt
                driver.moveTo(pt, t: curT)
                driver.click(at: pt, button: "right", count: 1,
                             modifiers: act.raw.modifiers, hold: act.raw.hold ?? 0.05, t: curT)

            case "mousedown":
                let pt = act.resolvedTo ?? driver.currentLocalPt
                driver.moveTo(pt, t: curT)
                driver.mouseDown(at: pt, button: act.raw.button, modifiers: act.raw.modifiers, t: curT)

            case "mouseup":
                let pt = act.resolvedTo ?? driver.currentLocalPt
                driver.mouseUp(at: pt, button: act.raw.button, modifiers: act.raw.modifiers, t: curT)

            case "scroll":
                if let pt = act.resolvedTo { driver.moveTo(pt, t: curT) }
                let totalDX = act.raw.dx ?? 0
                let totalDY = act.raw.dy ?? -240
                let dur = max(0.05, act.endT - act.startT)
                let steps = max(2, Int((dur * 60.0).rounded()))
                var prevEased = 0.0
                for s in 1...steps {
                    let frac = Double(s) / Double(steps)
                    sleepUntil(act.startT + frac * dur)
                    let eased = evaluateEasing(act.raw.easing ?? "easeOutCubic", t: frac)
                    let delta = eased - prevEased
                    prevEased = eased
                    driver.scrollStep(dx: totalDX * delta, dy: totalDY * delta, t: nowRel())
                }

            case "key", "hotkey", "shortcut":
                driver.sendKey(key: act.raw.key, combo: act.raw.combo, modifiers: act.raw.modifiers,
                               hold: act.raw.hold ?? 0.04, t: curT)

            case "keydown":
                driver.sendKey(key: act.raw.key, combo: act.raw.combo, modifiers: act.raw.modifiers,
                               downOnly: true, hold: 0, t: curT)

            case "keyup":
                driver.sendKey(key: act.raw.key, combo: act.raw.combo, modifiers: act.raw.modifiers,
                               upOnly: true, hold: 0, t: curT)

            case "type":
                let text = act.raw.text ?? ""
                let chars = Array(text)
                guard !chars.isEmpty else { continue }
                let baseInterval = act.raw.interval ?? ((act.endT - act.startT) / Double(chars.count))
                let jitter = act.raw.jitter ?? 0
                var nextT = act.startT
                for ch in chars {
                    sleepUntil(nextT)
                    driver.typeChar(ch, t: nowRel())
                    let j = jitter > 0 ? Double.random(in: -jitter...jitter) : 0
                    nextT += max(0.01, baseInterval + j)
                }

            case "clipboard":
                if let text = act.raw.text {
                    if effectiveVirtualOnly || !opts.allowClipboard {
                        // Do not clobber the user's real clipboard while they work in the background
                        if act.raw.paste == true {
                            driver.injectTextHeadless(text, t: nowRel())
                        } else {
                            log("Skipped mutating system clipboard (pass --allow-clipboard to enable).")
                        }
                    } else {
                        let pb = NSPasteboard.general
                        pb.clearContents()
                        pb.setString(text, forType: .string)
                        if act.raw.paste == true {
                            driver.sendKey(key: "v", combo: nil, modifiers: ["cmd"], hold: 0.04, t: nowRel())
                        }
                    }
                }

            case "focus":
                if effectiveVirtualOnly || opts.headless {
                    log("Skipped 'focus' action outside foreground input mode.")
                } else if let win = activeWindow {
                    focusWindow(win)
                }

            case "resize", "windowmove":
                if !effectiveVirtualOnly, let win = activeWindow {
                    setWindowFrame(pid: win.pid, title: win.title, x: act.raw.x, y: act.raw.y,
                                   width: act.raw.width, height: act.raw.height)
                    driver.updateCaptureOrigin(x: act.raw.x, y: act.raw.y)
                }

            case "cursorstyle":
                if let st = act.raw.style { driver.setCursorStyle(st, t: curT) }

            case "screenshot":
                if !effectiveVirtualOnly, let win = activeWindow, let out = act.raw.output {
                    _ = captureStill(windowID: win.id, output: out, keepShadow: opts.keepShadow)
                }

            case "shell":
                if let cmd = act.raw.command {
                    if !effectiveVirtualOnly && opts.allowShell {
                        let p = Process()
                        p.executableURL = URL(fileURLWithPath: "/bin/zsh")
                        p.arguments = ["-c", cmd]
                        try? p.run()
                    } else {
                        err("Skipped disabled shell action.")
                    }
                }

            default:
                break
            }
        }
        sleepUntil(totalDuration)
    }

    group.wait()

    // 8. Stop capture & finalize app layer
    guard !collector.stoppedUnexpectedly else { return 1 }
    let stopSem = DispatchSemaphore(value: 0)
    var stopFailed = false
    stream.stopCapture { error in
        stopFailed = error != nil
        stopSem.signal()
    }
    guard stopSem.wait(timeout: .now() + 10) == .success, !stopFailed else {
        err("Capture did not stop successfully.")
        return 1
    }

    guard writeStatus.written > 0, !writeStatus.failed, appWriter.status == .writing else {
        err("App video contains no frames or its writer failed.")
        return 1
    }
    do {
        try finishWriter(appWriter, input: appInput)
    } catch {
        err("Failed to finalize app video: \(error.localizedDescription)")
        return 1
    }

    // 9. Post-pass: render separate transparent overlay OR composite onto single output
    let telemetry = timeline.snapshot(
        fps: fps, width: Double(captureRect.width), height: Double(captureRect.height),
        scale: scale, duration: totalDuration
    )
    let overlayStyle = makeOverlayStyle(script: script)

    if opts.separateLayers {
        let overlayCodec: AVVideoCodecType = (opts.overlayCodecName.lowercased() == "prores4444") ? .proRes4444 : .hevcWithAlpha
        log("Rendering transparent overlay layer (\(opts.overlayCodecName))...")
        do {
            try renderOverlayVideo(
                url: overlayURL, pixelWidth: pixelWidth, pixelHeight: pixelHeight,
                frameCount: totalFrames, fps: fps, codec: overlayCodec,
                telemetry: telemetry, style: overlayStyle
            )
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            let json = try encoder.encode(telemetry)
            try json.write(to: telemetryURL)
            try publish(appURL, to: URL(fileURLWithPath: finalBase + "_app.mov"))
            try publish(overlayURL, to: URL(fileURLWithPath: finalBase + "_overlay.mov"))
            try publish(telemetryURL, to: URL(fileURLWithPath: finalBase + "_telemetry.json"))
        } catch {
            err("Failed to render overlay layer: \(error.localizedDescription)")
            return 1
        }
        print("App layer:     \(finalBase)_app.mov")
        print("Overlay layer: \(finalBase)_overlay.mov")
        print("Telemetry:     \(finalBase)_telemetry.json")
    } else if !opts.noOverlay, let tmp = tempAppURL {
        log("Compositing cursor & keyboard overlay...")
        do {
            try compositeOverlayOntoVideo(
                appURL: tmp, outputURL: stageOutput, pixelWidth: pixelWidth, pixelHeight: pixelHeight,
                fps: fps, telemetry: telemetry, style: overlayStyle
            )
            try publish(stageOutput, to: outURL)
        } catch {
            err("Failed to composite overlay: \(error.localizedDescription)")
            return 1
        }
        print("Saved: \(outURL.path)")
    } else {
        do {
            try publish(appURL, to: outURL)
        } catch {
            err("Failed to publish video: \(error.localizedDescription)")
            return 1
        }
        print("Saved: \(outURL.path)")
    }

    return 0
}

// MARK: - Help Text

func printHelp() {
    print("""
    winshot — Headless macOS window screenshot, background UI driver & layered recorder

    USAGE:
      List capturable windows:
        winshot --list [filter] [--all]

      Capture a single PNG screenshot (works unfocused / behind windows / other Spaces):
        winshot APP_NAME OUTPUT_PNG [--title SUBSTRING] [--shadow] [--all]
        winshot --id WINDOW_ID OUTPUT_PNG [--shadow]

      Drive UI headlessly in the background from JSON & record video:
        winshot APP_NAME OUTPUT.mp4 --script ACTIONS.json [options]
        winshot --id WINDOW_ID OUTPUT.mp4 --script ACTIONS.json [options]
        winshot --screen [DISPLAY_IDX] OUTPUT.mp4 --script ACTIONS.json [options]

    HEADLESS BACKGROUND BEHAVIOR (DEFAULT):
      - Your physical mouse cursor is NEVER moved.
      - Target windows are NEVER focused or raised (just keep them unminimized/unhidden).
      - Input events use an isolated private CGEventSource posted directly to the target PID,
        so your live Cmd/Shift/Alt/Ctrl keys while working never interfere with the script.
      - The system clipboard changes only with --allow-clipboard.

    OPTIONS:
      -l, --list               List open windows and their IDs
      -a, --all                Include background services & untitled helper windows
      -t, --title SUBSTR       Filter matching app window by title substring
          --id WINDOW_ID       Target a specific numeric CGWindowID
          --screen [INDEX]     Capture whole display (default index 0) instead of a window
          --shadow             Keep window drop shadow in PNG screenshot mode

      -s, --script FILE.json   Drive mouse/keyboard actions from JSON and record video
          --ax-click           Use Accessibility (AXPress/AXShowMenu) for background clicks
                               before falling back to postToPid (helpful for Electron/web apps)
          --virtual-only       Record video and synthetic overlay without script side effects
          --foreground         Opt in to legacy foreground mode (focuses app & moves real cursor)
          --no-focus           Use headless input (default)
          --allow-clipboard    Permit "clipboard" actions to overwrite the macOS pasteboard
          --separate-layers    Export synchronized layers instead of a single video:
                                 <base>_app.mov       Clean app/screen (no cursor)
                                 <base>_overlay.mov   Transparent alpha cursor & key HUD
                                 <base>_telemetry.json Frame-accurate cursor/key events
          --no-overlay         Record clean app/screen layer only (no synthetic overlay)
          --fps N              Recording framerate (default: 60)
          --scale N            Pixel scale factor, e.g. 1 or 2 (default: display scale)
          --overlay-codec TYPE Alpha codec for --separate-layers: hevc (default) | prores4444
          --allow-shell        Permit "shell" actions inside the JSON script
          --dry-run            Validate JSON script and print resolved timeline without running
      -h, --help               Show this help message

    JSON SCRIPT SCHEMA:
      {
        "fps": 60,
        "coordSpace": "window",            // "window" (default) | "normalized" (0..1) | "screen"
        "duration": 6.0,                   // optional; defaults to last action + padding
        "padding": 0.5,                    // trailing seconds after final action
        "window": { "width": 1280, "height": 800, "x": 100, "y": 80 },
        "cursor": { "size": 24, "style": "arrow", "clickColor": "#3B82F6", "trail": false },
        "hud":    { "enabled": true, "position": "bottom-center", "fadeAfter": 1.4, "fontSize": 20 },
        "actions": [ ... ]
      }

    PERMISSIONS:
      - Screen Recording: System Settings -> Privacy & Security -> Screen & System Audio Recording
      - Accessibility:    System Settings -> Privacy & Security -> Accessibility (needed for --script driving)
    """)
}

// MARK: - CLI Argument Parsing

var listMode = false
var includeAll = false
var keepShadow = false
var targetID: Int?
var titleFilter: String?
var scriptPath: String?
var screenIndex: Int?
var separateLayers = false
var noOverlay = false
var fpsOverride: Int?
var scaleOverride: Double?
var overlayCodecName = "hevc"
var headless = true
var virtualOnly = false
var axClick = false
var allowClipboard = false
var allowShell = false
var dryRun = false

func usageError(_ message: String) -> Never {
    err(message)
    exit(2)
}

func optionValue(_ args: [String], _ index: inout Int) -> String {
    let option = args[index]
    index += 1
    guard index < args.count, !args[index].hasPrefix("--"), !args[index].isEmpty else {
        usageError("Missing value for \(option).")
    }
    return args[index]
}
var positional: [String] = []

let args = CommandLine.arguments
var i = 1
while i < args.count {
    switch args[i] {
    case "--help", "-h":
        printHelp()
        exit(0)
    case "--list", "-l":
        listMode = true
    case "--all", "-a":
        includeAll = true
    case "--shadow":
        keepShadow = true
    case "--separate-layers":
        separateLayers = true
    case "--no-overlay":
        noOverlay = true
    case "--no-focus", "--headless":
        headless = true
    case "--foreground":
        headless = false
    case "--virtual-only":
        virtualOnly = true
    case "--ax-click":
        axClick = true
    case "--allow-clipboard":
        allowClipboard = true
    case "--allow-shell":
        allowShell = true
    case "--dry-run":
        dryRun = true
    case "--id":
        guard let value = UInt32(optionValue(args, &i)), value > 0 else { usageError("Invalid window ID.") }
        targetID = Int(value)
    case "--title", "-t":
        titleFilter = optionValue(args, &i)
    case "--script", "-s":
        scriptPath = optionValue(args, &i)
    case "--fps":
        guard let value = Int(optionValue(args, &i)), (1...120).contains(value) else {
            usageError("FPS must be an integer between 1 and 120.")
        }
        fpsOverride = value
    case "--scale":
        guard let value = Double(optionValue(args, &i)), value.isFinite, value >= 1 else {
            usageError("Scale must be finite and at least 1.")
        }
        scaleOverride = value
    case "--overlay-codec":
        overlayCodecName = optionValue(args, &i).lowercased()
        guard ["hevc", "prores4444"].contains(overlayCodecName) else { usageError("Invalid overlay codec.") }
    case "--":
        positional.append(contentsOf: args.dropFirst(i + 1))
        i = args.count
    case "--screen":
        if i + 1 < args.count, let idx = Int(args[i + 1]) {
            screenIndex = idx
            i += 1
        } else {
            screenIndex = 0
        }
    default:
        guard !args[i].hasPrefix("-") else { usageError("Unknown option: \(args[i])") }
        positional.append(args[i])
    }
    i += 1
}

if listMode {
    guard positional.count <= 1, scriptPath == nil, screenIndex == nil, targetID == nil else {
        usageError("List mode accepts at most one filter and no capture target.")
    }
    let filter = positional.first?.lowercased()
    for w in listWindows(includeAll: includeAll) {
        if let f = filter,
           !w.owner.lowercased().contains(f) && !w.title.lowercased().contains(f) {
            continue
        }
        print("\(w.id)\t\(w.owner)\t\"\(w.title)\"\t(\(Int(w.bounds.width))x\(Int(w.bounds.height)))")
    }
    exit(0)
}

func resolveTargetWindow(appQuery: String?, titleQuery: String?, wid: Int?, includeAll: Bool) -> WindowInfo? {
    if let wid = wid {
        return listWindows(includeAll: true).first(where: { $0.id == wid })
    }
    guard let appQ = appQuery?.lowercased() else { return nil }
    let titleQ = titleQuery?.lowercased()
    return listWindows(includeAll: includeAll).first(where: { w in
        let appOk = w.owner.lowercased().contains(appQ)
        let titleOk = titleQ.map { w.title.lowercased().contains($0) } ?? true
        return appOk && titleOk
    })
}

// Drive & Record Mode
if screenIndex != nil && targetID != nil { usageError("Select one target.") }
if (screenIndex != nil || dryRun) && scriptPath == nil { usageError("This mode requires --script.") }
if separateLayers && noOverlay { usageError("Layered and clean-only modes are mutually exclusive.") }
if let sPath = scriptPath {
    guard #available(macOS 12.3, *) else {
        err("Recording requires macOS 12.3+ (ScreenCaptureKit).")
        exit(1)
    }

    var targetWin: WindowInfo? = nil
    let outputPath: String

    if screenIndex != nil {
        guard positional.count == 1, let out = positional.first else {
            err("Usage: winshot --screen [INDEX] OUTPUT.mp4 --script ACTIONS.json")
            exit(1)
        }
        outputPath = out
    } else if let wid = targetID {
        guard positional.count == 1, let out = positional.first else {
            err("Usage: winshot --id WINDOW_ID OUTPUT.mp4 --script ACTIONS.json")
            exit(1)
        }
        guard let win = resolveTargetWindow(appQuery: nil, titleQuery: nil, wid: wid, includeAll: true) else {
            err("No window found with ID \(wid).")
            exit(1)
        }
        targetWin = win
        outputPath = out
    } else {
        guard positional.count == 2 else {
            err("Usage: winshot APP_NAME OUTPUT.mp4 --script ACTIONS.json [--title SUBSTR]")
            exit(1)
        }
        guard let match = resolveTargetWindow(appQuery: positional[0], titleQuery: titleFilter, wid: nil, includeAll: includeAll) else {
            err("No matching window found for app '\(positional[0])'.")
            exit(1)
        }
        targetWin = match
        outputPath = positional[1]
    }

    let recOpts = RecordOptions(
        outputPath: outputPath,
        scriptPath: sPath,
        targetWindow: targetWin,
        screenIndex: screenIndex,
        fpsOverride: fpsOverride,
        scaleOverride: scaleOverride,
        separateLayers: separateLayers,
        noOverlay: noOverlay,
        overlayCodecName: overlayCodecName,
        headless: headless,
        virtualOnly: virtualOnly,
        axClick: axClick,
        allowClipboard: allowClipboard,
        allowShell: allowShell,
        dryRun: dryRun,
        keepShadow: keepShadow
    )

    exit(runDriveAndRecord(recOpts))
}

// Single PNG Screenshot Mode
if let wid = targetID {
    guard positional.count == 1, let out = positional.first else {
        err("Usage: winshot --id WINDOW_ID OUTPUT_PNG [--shadow]")
        exit(1)
    }
    exit(captureStill(windowID: wid, output: out, keepShadow: keepShadow))
} else if positional.count == 2 {
    guard let match = resolveTargetWindow(appQuery: positional[0], titleQuery: titleFilter, wid: nil, includeAll: includeAll) else {
        err("No matching window found for app '\(positional[0])'.")
        exit(1)
    }
    exit(captureStill(windowID: match.id, output: positional[1], keepShadow: keepShadow))
} else {
    printHelp()
    exit(1)
}
