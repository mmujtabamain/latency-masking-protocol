#!/usr/bin/env swift
import Foundation
import CoreGraphics
import AppKit

struct WindowInfo {
    let id: Int
    let owner: String
    let title: String
    let bounds: CGRect
}

func err(_ msg: String) {
    FileHandle.standardError.write(Data((msg + "\n").utf8))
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
              let owner = w[kCGWindowOwnerName as String] as? String,
              let boundsDict = w[kCGWindowBounds as String] as? NSDictionary,
              let bounds = CGRect(dictionaryRepresentation: boundsDict),
              let alpha = w[kCGWindowAlpha as String] as? Double, alpha > 0 else {
            return nil
        }

        // Skip windows that explicitly block screen capture
        if let sharing = w[kCGWindowSharingState as String] as? Int,
           sharing == Int(CGWindowSharingType.none.rawValue) {
            return nil
        }

        let title = (w[kCGWindowName as String] as? String) ?? ""

        if !includeAll {
            guard let pid = w[kCGWindowOwnerPID as String] as? Int,
                  regularPIDs.contains(pid_t(pid)),
                  !title.isEmpty,
                  bounds.width >= 100, bounds.height >= 100 else {
                return nil
            }
        } else {
            guard bounds.width >= 50, bounds.height >= 50 else { return nil }
        }

        return WindowInfo(id: id, owner: owner, title: title, bounds: bounds)
    }
}

func capture(windowID: Int, output: String, keepShadow: Bool) -> Int32 {
    let task = Process()
    task.executableURL = URL(fileURLWithPath: "/usr/sbin/screencapture")
    var args = ["-x"]
    if !keepShadow { args.append("-o") }
    args += ["-l", "\(windowID)", output]
    task.arguments = args
    do {
        try task.run()
        task.waitUntilExit()
        return task.terminationStatus
    } catch {
        err("Failed to execute screencapture: \(error)")
        return 1
    }
}

var listMode = false
var includeAll = false
var keepShadow = false
var targetID: Int?
var titleFilter: String?
var positional: [String] = []

let args = CommandLine.arguments
var i = 1
while i < args.count {
    switch args[i] {
    case "--list", "-l":
        listMode = true
    case "--all", "-a":
        includeAll = true
    case "--shadow":
        keepShadow = true
    case "--id":
        i += 1
        if i < args.count { targetID = Int(args[i]) }
    case "--title", "-t":
        i += 1
        if i < args.count { titleFilter = args[i] }
    default:
        positional.append(args[i])
    }
    i += 1
}

if listMode {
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

if let wid = targetID {
    guard let out = positional.first else {
        err("Usage: winshot --id WINDOW_ID OUTPUT_PNG [--shadow]")
        exit(1)
    }
    exit(capture(windowID: wid, output: out, keepShadow: keepShadow))
}

guard positional.count >= 2 else {
    err("""
    Usage:
      winshot --list [filter] [--all]
      winshot APP_NAME OUTPUT_PNG [--title SUBSTRING] [--shadow] [--all]
      winshot --id WINDOW_ID OUTPUT_PNG [--shadow]
    """)
    exit(1)
}

let appQuery = positional[0].lowercased()
let outputPath = positional[1]
let titleQuery = titleFilter?.lowercased()

guard let match = listWindows(includeAll: includeAll).first(where: { w in
    let appMatches = w.owner.lowercased().contains(appQuery)
    let titleMatches = titleQuery.map { w.title.lowercased().contains($0) } ?? true
    return appMatches && titleMatches
}) else {
    err("No matching window found for app '\(positional[0])'.")
    exit(1)
}

exit(capture(windowID: match.id, output: outputPath, keepShadow: keepShadow))
