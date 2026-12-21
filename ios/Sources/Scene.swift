import CoreGraphics
import Foundation

// The scene model and layouts, matching the Android app's :core module.

enum CanvasShape: String { case landscape, portrait }

enum Resolution: String, CaseIterable, Identifiable {
    case hd720, fhd1080
    var id: String { rawValue }
    var label: String { self == .hd720 ? "720p" : "1080p" }
    var long: Int { self == .hd720 ? 1280 : 1920 }
    var short: Int { self == .hd720 ? 720 : 1080 }
}

struct OutputFormat: Equatable {
    var canvas: CanvasShape = .landscape
    var resolution: Resolution = .hd720
    var fps = 30
    var width: Int { canvas == .landscape ? resolution.long : resolution.short }
    var height: Int { canvas == .landscape ? resolution.short : resolution.long }
}

enum FitMode: String, CaseIterable, Identifiable {
    case fill, fit, stretch
    var id: String { rawValue }
    var label: String { ["fill": "Fill (no bars)", "fit": "Fit whole", "stretch": "Stretch"][rawValue]! }
}

enum LayerShape: String, CaseIterable, Identifiable {
    case rectangle, rounded, circle
    var id: String { rawValue }
}

/// 0..1 of the canvas or of the source, origin top-left.
struct NRect: Equatable {
    var left: CGFloat, top: CGFloat, right: CGFloat, bottom: CGFloat
    init(_ l: CGFloat, _ t: CGFloat, _ r: CGFloat, _ b: CGFloat) { left = l; top = t; right = r; bottom = b }
    var width: CGFloat { right - left }
    var height: CGFloat { bottom - top }
    static let full = NRect(0, 0, 1, 1)
    func contains(_ p: CGPoint) -> Bool { p.x >= left && p.x <= right && p.y >= top && p.y <= bottom }
}

enum SourceID {
    static let main = "main", facecam = "facecam", banner = "banner"
}

struct Layer: Identifiable, Equatable {
    var id: String
    var name: String
    var source: String
    var box: NRect
    var fit = FitMode.fill
    var crop = NRect.full
    var zoom: CGFloat = 1
    var panX: CGFloat = 0
    var panY: CGFloat = 0
    var shape = LayerShape.rectangle
    /// In canvas pixels at 1080p; scaled with the output.
    var cornerRadius: CGFloat = 32
    var border: CGFloat = 0
    var opacity: CGFloat = 1
    var visible = true
    var mirror = false
    var isVideo: Bool { source == SourceID.main || source == SourceID.facecam }
}

/// Layers are drawn in list order: first = bottom.
struct StudioScene: Identifiable, Equatable {
    var id: String
    var name: String
    var canvas: CanvasShape
    var layers: [Layer]

    mutating func move(_ id: String, by d: Int) {
        guard let i = layers.firstIndex(where: { $0.id == id }), layers.indices.contains(i + d) else { return }
        layers.swapAt(i, i + d)
    }
}

enum Presets {
    private static func main(_ b: NRect) -> Layer { Layer(id: "main", name: "Main picture", source: SourceID.main, box: b) }
    private static func cam(_ b: NRect) -> Layer { Layer(id: "facecam", name: "Facecam", source: SourceID.facecam, box: b, mirror: true) }
    private static func banner(_ b: NRect, fit: FitMode = .fit, visible: Bool = false) -> Layer {
        Layer(id: "banner", name: "Banner", source: SourceID.banner, box: b, fit: fit, visible: visible)
    }
    private static var roundCam: Layer {
        var c = cam(NRect(0.62, 0.74, 0.95, 0.9256)); c.shape = .circle; c.border = 6; return c
    }

    static let all = [
        StudioScene(id: "landscape-classic", name: "Wide · side column", canvas: .landscape, layers: [
            main(NRect(0, 0, 0.76, 1)), banner(NRect(0.76, 0, 1, 0.44), fit: .fill, visible: true), cam(NRect(0.76, 0.44, 1, 1)),
        ]),
        StudioScene(id: "portrait-stack", name: "Tall · over facecam", canvas: .portrait, layers: [
            main(NRect(0, 0, 1, 0.42)), cam(NRect(0, 0.42, 1, 1)), banner(NRect(0.05, 0.385, 0.95, 0.455)),
        ]),
        StudioScene(id: "portrait-float", name: "Tall · round facecam", canvas: .portrait, layers: [
            main(.full), roundCam, banner(NRect(0.05, 0.03, 0.95, 0.1)),
        ]),
        StudioScene(id: "portrait-face", name: "Tall · only facecam", canvas: .portrait, layers: [
            cam(.full), banner(NRect(0.05, 0.03, 0.95, 0.1)),
        ]),
        StudioScene(id: "landscape-face", name: "Wide · only facecam", canvas: .landscape, layers: [
            cam(.full), banner(NRect(0.05, 0.05, 0.4, 0.2)),
        ]),
    ]
}

/// Where a layer is drawn (canvas pixels) and which part of the source it shows (0..1). Same maths as the Android compositor.
struct DrawPlan {
    var quad: CGRect
    var window: CGRect

    init(_ l: Layer, source: CGSize, canvas: CGSize) {
        let box = CGRect(x: l.box.left * canvas.width, y: l.box.top * canvas.height,
                         width: max(1, l.box.width * canvas.width), height: max(1, l.box.height * canvas.height))
        var u = CGRect(x: l.crop.left, y: l.crop.top, width: max(0.01, l.crop.width), height: max(0.01, l.crop.height))
        var q = box
        let have = (source.width * u.width) / max(1, source.height * u.height), want = box.width / box.height
        let px = 0.5 + 0.5 * min(1, max(-1, l.panX)), py = 0.5 + 0.5 * min(1, max(-1, l.panY))
        switch l.fit {
        case .stretch: break
        case .fill:
            if have > want { let w = u.width * want / have; u.origin.x += (u.width - w) * px; u.size.width = w }
            else { let h = u.height * have / want; u.origin.y += (u.height - h) * py; u.size.height = h }
        case .fit:
            if have > want { let h = box.width / have; q = CGRect(x: box.minX, y: box.midY - h / 2, width: box.width, height: h) }
            else { let w = box.height * have; q = CGRect(x: box.midX - w / 2, y: box.minY, width: w, height: box.height) }
        }
        let z = min(8, max(1, l.zoom))
        if z > 1 {
            let w = u.width / z, h = u.height / z
            u = CGRect(x: u.minX + (u.width - w) * px, y: u.minY + (u.height - h) * py, width: w, height: h)
        }
        quad = q; window = u
    }
}
