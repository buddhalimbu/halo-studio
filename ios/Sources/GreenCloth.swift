import CoreImage
import SwiftUI

/// The line around someone who is cut out.
enum ClothLine: String, CaseIterable, Identifiable { case none = "None", white = "White", glow = "White + glow"; var id: String { rawValue } }

/// Cuts the person in the facecam out of a green (or blue) cloth. Only a way of drawing: it is not
/// part of a layout, so turning it on or off never changes one.
/// `more` 0...1 = remove more green, `soft` 0...1 = soft edges, `color` = the cloth as the camera sees it.
/// The Android app has the same in GreenCloth.kt: change both together.
struct GreenCloth: Equatable {
    static let cloth: UInt32 = 0xFF2A9E46
    var on = false, line = ClothLine.none, more: Float = 0.5, soft: Float = 0.35, color = GreenCloth.cloth

    /// 1 = green, 2 = blue.
    var channel: Int { color & 255 > color >> 8 & 255 ? 2 : 1 }
    private var middle: Float { max(0.12, Self.strength(color, channel)) * 0.45 * (1.5 - min(1, max(0, more))) }
    private var width: Float { middle * (0.15 + 0.6 * min(1, max(0, soft))) }
    /// Below `from` a colour stays, above `to` it goes; measured with `strength`.
    var from: Float { middle - width }
    var to: Float { middle + width }

    /// How green (or blue) a colour is, the same in light and in shadow: 0 = not at all, 1 = pure.
    static func strength(_ r: Float, _ g: Float, _ b: Float, _ channel: Int) -> Float {
        let m = channel == 2 ? b : g
        return (m - max(r, channel == 2 ? g : b)) / max(m, 0.12)
    }
    static func strength(_ c: UInt32, _ channel: Int) -> Float { strength(Float(c >> 16 & 255) / 255, Float(c >> 8 & 255) / 255, Float(c & 255) / 255, channel) }

    func stays(_ s: Float) -> Float { let t = min(1, max(0, (s - from) / (to - from))); return 1 - t * t * (3 - 2 * t) }

    /// The cloth's colour in a small copy of the camera picture, or nil when there is hardly any green or blue.
    static func find(_ pixels: [UInt32]) -> UInt32? {
        let a = pixels.filter { strength($0, 1) > 0.14 }, b = pixels.filter { strength($0, 2) > 0.14 }, c = a.count >= b.count ? 1 : 2, seen = c == 1 ? a : b
        guard !seen.isEmpty, Float(seen.count) >= Float(pixels.count) * 0.08 else { return nil }
        return seen.sorted { strength($0, c) < strength($1, c) }[seen.count / 2] | 0xFF000000
    }

    static func load(_ d: UserDefaults) -> GreenCloth {
        var c = GreenCloth()
        c.on = d.bool(forKey: "clothOn")
        c.line = d.string(forKey: "clothLine").flatMap(ClothLine.init(rawValue:)) ?? .none
        c.more = min(1, max(0, d.object(forKey: "clothMore") as? Float ?? c.more)); c.soft = min(1, max(0, d.object(forKey: "clothSoft") as? Float ?? c.soft))
        c.color = (d.object(forKey: "clothColor") as? Int).map { UInt32(truncatingIfNeeded: $0) } ?? c.color
        return c
    }
    func save(_ d: UserDefaults) {
        d.set(on, forKey: "clothOn"); d.set(line.rawValue, forKey: "clothLine"); d.set(more, forKey: "clothMore"); d.set(soft, forKey: "clothSoft"); d.set(Int(color), forKey: "clothColor")
    }

    /// Colour tables for Core Image: the picture without the cloth's light on hair and shoulders, and what stays of it (white) or goes (black).
    static let size = 64
    func tables() -> (clean: Data, keep: Data) {
        let n = Self.size, c = channel
        var clean = [Float](repeating: 1, count: n * n * n * 4), keep = clean, i = 0
        clean.withUnsafeMutableBufferPointer { clean in keep.withUnsafeMutableBufferPointer { keep in
            for z in 0..<n { let b = Float(z) / Float(n - 1)
                for y in 0..<n { let g = Float(y) / Float(n - 1)
                    for x in 0..<n { let r = Float(x) / Float(n - 1)
                        let k = stays(Self.strength(r, g, b, c))
                        clean[i] = r; clean[i + 1] = c == 1 ? min(g, max(r, b)) : g; clean[i + 2] = c == 2 ? min(b, max(r, g)) : b
                        keep[i] = k; keep[i + 1] = k; keep[i + 2] = k
                        i += 4
                    } } }
        } }
        return (clean.withUnsafeBufferPointer { Data(buffer: $0) }, keep.withUnsafeBufferPointer { Data(buffer: $0) })
    }

    static func selfTest() -> [String] {
        var bad: [String] = []
        for more in [0.3, 0.5, 0.8] as [Float] { for soft in [0, 0.35, 0.7] as [Float] {
            let c = GreenCloth(on: true, more: more, soft: soft)
            for x in [0x2A9E46, 0x1C6B30, 0x4FC36C, 0x145023] as [UInt32] where c.stays(strength(x, 1)) > 0.1 { bad.append("cloth \(x) \(more) \(soft)") }
            for x in [0xE7B28B, 0x8A5A3C, 0x3A2418, 0xFFFFFF, 0x808080, 0x0B0C0A, 0x1B1E29, 0xD02030, 0x2040C0] as [UInt32] where c.stays(strength(x, 1)) < 0.98 { bad.append("person \(x) \(more) \(soft)") }
        } }
        if find((0..<999).map { $0 % 3 == 0 ? 0xE7B28B : $0 % 3 == 1 ? 0x2A9E46 : 0x808080 }) != 0xFF2A9E46 { bad.append("find") }
        if find((0..<1000).map { $0 < 40 ? 0x2A9E46 : 0x808080 }) != nil { bad.append("too little") }
        return bad
    }
}

/// Cuts the person out of a green cloth, in the corner and in the full facecam.
struct GreenClothControls: View {
    @ObservedObject var studio: Studio
    var body: some View {
        let c = studio.cloth
        Head("Green cloth")
        Toggle("Remove green cloth", isOn: Binding(get: { studio.cloth.on }, set: { studio.setCloth(on: $0) })).font(.system(size: 15))
        if c.on {
            if let n = studio.clothNote { Text(n).font(.system(size: 14)).foregroundColor(Look.amber) }
            Head("Line around me")
            Row { ForEach(ClothLine.allCases) { l in Chip(l.rawValue, c.line == l) { studio.cloth.line = l } } }
            SliderRow("Remove more green", CGFloat(c.more), 0...1) { studio.cloth.more = Float($0) }
            SliderRow("Soft edges", CGFloat(c.soft), 0...1) { studio.cloth.soft = Float($0) }
            Button("Pick the cloth colour from my camera") { studio.findCloth() }.buttonStyle(.bordered)
            Note("Your frame and corners are hidden while this is on. Turn it off and they are back as before.")
        } else { Note("With a green cloth behind you, viewers see only you in front of the game.") }
    }
}
