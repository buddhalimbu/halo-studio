import CoreGraphics
import Foundation

// The scene model and the ready-made layouts, the same as in Sajilo Live 0.5.2 for Android.

enum Canvas: String, Codable, CaseIterable, Identifiable {
    case landscape, portrait
    var id: String { rawValue }
    var label: String { self == .landscape ? "16:9" : "9:16" }
}

enum Resolution: String, CaseIterable, Identifiable {
    case hd, fhd
    var id: String { rawValue }
    var label: String { self == .hd ? "720p" : "1080p" }
    var long: Int { self == .hd ? 1280 : 1920 }
    var short: Int { self == .hd ? 720 : 1080 }
}

struct OutputFormat: Equatable {
    var canvas = Canvas.landscape
    var resolution = Resolution.fhd
    var fps = 30
    var width: Int { canvas == .landscape ? resolution.long : resolution.short }
    var height: Int { canvas == .landscape ? resolution.short : resolution.long }
    var size: CGSize { CGSize(width: width, height: height) }
}

enum FitMode: String, Codable, CaseIterable, Identifiable {
    case fill, fit, stretch
    var id: String { rawValue }
    var label: String { self == .fill ? "Fill (crop)" : self == .fit ? "Fit" : "Stretch" }
}

enum LayerShape: String, Codable, CaseIterable, Identifiable {
    case rectangle, rounded, circle
    var id: String { rawValue }
}

enum LayerKind: String, Codable { case video, image, text }

/// 0..1 of the canvas or of the source, origin top-left.
struct NRect: Codable, Equatable {
    var left: CGFloat, top: CGFloat, right: CGFloat, bottom: CGFloat
    init(_ l: CGFloat, _ t: CGFloat, _ r: CGFloat, _ b: CGFloat) { left = l; top = t; right = r; bottom = b }
    var width: CGFloat { right - left }
    var height: CGFloat { bottom - top }
    static let full = NRect(0, 0, 1, 1)
    func contains(_ p: CGPoint) -> Bool { p.x >= left && p.x <= right && p.y >= top && p.y <= bottom }
    /// This rectangle as a part of `outer`.
    func within(_ outer: NRect) -> NRect {
        NRect(outer.left + left * outer.width, outer.top + top * outer.height, outer.left + right * outer.width, outer.top + bottom * outer.height)
    }
}

enum SourceID {
    static let game = "game", facecam = "facecam", banner = "banner", photo = "facecam-photo", chat = "chat", cover = "brb", faceFrame = "facecam-frame"
}

/// Colour and beauty adjustments; all 0 = untouched.
struct VideoFilter: Codable, Equatable {
    var smooth: CGFloat = 0
    var brightness: CGFloat = 0
    var contrast: CGFloat = 0
    var saturation: CGFloat = 0
    var warmth: CGFloat = 0
    static let presets: [(String, VideoFilter)] = [
        ("Natural", VideoFilter()),
        ("Soft skin", VideoFilter(smooth: 0.6, brightness: 0.08)),
        ("Beauty", VideoFilter(smooth: 0.85, brightness: 0.12, contrast: -0.05, saturation: 0.08, warmth: 0.15)),
        ("Warm", VideoFilter(smooth: 0.3, saturation: 0.1, warmth: 0.45)),
        ("Cool", VideoFilter(smooth: 0.3, warmth: -0.4)),
        ("Vivid", VideoFilter(contrast: 0.15, saturation: 0.35)),
        ("Black and white", VideoFilter(contrast: 0.1, saturation: -1)),
    ]
}

struct TextStyle: Codable, Equatable {
    var text = ""
    var color: UInt32 = 0xFFFFFFFF
    /// Text height as a part of the box height.
    var size: CGFloat = 0.6
    /// 0 = no background.
    var background: UInt32 = 0
}

struct Layer: Identifiable, Codable, Equatable {
    var id: String
    var name: String
    var kind: LayerKind
    var source: String
    var box: NRect
    var fit = FitMode.fill
    var crop = NRect.full
    var zoom: CGFloat = 1
    var panX: CGFloat = 0
    var panY: CGFloat = 0
    /// Clockwise: 0, 90, 180, 270.
    var rotation = 0
    var mirror = false
    var shape = LayerShape.rectangle
    var cornerRadius: CGFloat = 32
    var border: CGFloat = 0
    var borderColor: UInt32 = 0xFFFFFFFF
    var opacity: CGFloat = 1
    var visible = true
    var locked = false
    var text: TextStyle?
    var blurBars = true
    var autoTrim = false
    var filter = VideoFilter()
    /// Fit only: 0 = whole picture, 1 = box filled.
    var fillAmount: CGFloat = 0
    var matchShape = false
    /// Facecam only: a frame and name tag drawn as part of the layer.
    var frame = FacecamFrame()
    /// Facecam only: effects that follow the face.
    var beauty = Beauty()
}

/// Layers are drawn in list order: first = bottom.
struct StudioScene: Identifiable, Codable, Equatable {
    var id: String
    var name: String
    var canvas: Canvas
    var layers: [Layer]

    func layer(_ id: String?) -> Layer? { layers.first { $0.id == id } }
    mutating func edit(_ id: String?, _ f: (inout Layer) -> Void) {
        if let i = layers.firstIndex(where: { $0.id == id }) { f(&layers[i]) }
    }
    mutating func move(_ id: String, by d: Int) {
        guard let i = layers.firstIndex(where: { $0.id == id }), layers.indices.contains(i + d) else { return }
        layers.swapAt(i, i + d)
    }
}

/// Boxes are whole pixels of a 1080p canvas, so a banner made at the size the app shows fits exactly.
enum Presets {
    private static func l(_ px: CGFloat) -> CGFloat { px / 1920 }
    private static func s(_ px: CGFloat) -> CGFloat { px / 1080 }

    private static func game(_ b: NRect, _ fit: FitMode, fill: CGFloat = 0, match: Bool = false) -> Layer {
        Layer(id: "game", name: "Game screen", kind: .video, source: SourceID.game, box: b, fit: fit, autoTrim: true, fillAmount: fill, matchShape: match)
    }
    private static func cam(_ b: NRect, round: Bool = false) -> Layer {
        Layer(id: "facecam", name: "Facecam", kind: .video, source: SourceID.facecam, box: b, shape: round ? .circle : .rectangle, border: round ? 6 : 0)
    }
    static func banner(_ b: NRect, visible: Bool = true) -> Layer {
        Layer(id: "banner", name: "Banner", kind: .image, source: SourceID.banner, box: b, fit: .fit, visible: visible, blurBars: false)
    }
    private static let dividerBanner = banner(NRect(s(60), 0, s(1020), 0.1), visible: false)

    static let all: [StudioScene] = [
        StudioScene(id: "landscape-game", name: "Full game, cam above banner", canvas: .landscape, layers: [
            game(NRect(0, 0, 1, s(880)), .fit), banner(NRect(0, s(880), 1, 1)), cam(NRect(0, s(520), l(480), s(880))),
        ]),
        StudioScene(id: "landscape-classic", name: "Game left, banner and cam on the right", canvas: .landscape, layers: [
            game(NRect(0, 0, l(1420), 1), .fill), banner(NRect(l(1420), 0, 1, s(450))), cam(NRect(l(1420), s(450), 1, 1)),
        ]),
        StudioScene(id: "landscape-full", name: "Full game, round cam in the corner", canvas: .landscape, layers: [
            game(.full, .fill), cam(NRect(0.80, 0.62, 0.98, 0.94), round: true), banner(NRect(l(40), s(30), l(680), s(190)), visible: false),
        ]),
        withSplit(StudioScene(id: "portrait-full-game", name: "Full game on top, cam below", canvas: .portrait, layers: [
            game(NRect(0, 0, 1, l(530)), .fit, match: true), cam(NRect(0, l(530), 1, 1)), dividerBanner,
        ]), l(530)),
        withSplit(StudioScene(id: "portrait-half", name: "Half game, half cam", canvas: .portrait, layers: [
            game(NRect(0, 0, 1, 0.5), .fit, fill: 1), cam(NRect(0, 0.5, 1, 1)), dividerBanner,
        ]), 0.5),
        withSplit(StudioScene(id: "portrait-stack", name: "Game over facecam (adjustable)", canvas: .portrait, layers: [
            game(NRect(0, 0, 1, 0.45), .fill), cam(NRect(0, 0.45, 1, 1)), dividerBanner,
        ]), 0.45),
        StudioScene(id: "portrait-float", name: "Full game, round cam floating", canvas: .portrait, layers: [
            game(.full, .fill), cam(NRect(0.62, 0.74, 0.95, 0.9256), round: true), banner(NRect(s(60), l(48), s(1020), l(208)), visible: false),
        ]),
    ]

    static func first(_ c: Canvas) -> StudioScene { all.first { $0.canvas == c }! }

    /// True when the game sits above the facecam, both full width: the divider can move.
    static func hasSplit(_ s: StudioScene) -> Bool {
        guard let g = s.layer("game")?.box, let f = s.layer("facecam")?.box else { return false }
        func full(_ b: NRect) -> Bool { abs(b.left) < 0.01 && abs(b.right - 1) < 0.01 }
        return full(g) && full(f) && abs(g.top) < 0.01 && abs(f.bottom - 1) < 0.01 && abs(g.bottom - f.top) < 0.01
    }

    static func withSplit(_ scene: StudioScene, _ split: CGFloat) -> StudioScene {
        let sp = min(0.8, max(0.2, split)), old = scene.layer("game")?.box.bottom ?? sp, h = l(140)
        var s = scene
        s.edit("game") { $0.box.top = 0; $0.box.bottom = sp }
        s.edit("facecam") { $0.box.top = sp; $0.box.bottom = 1 }
        s.edit("banner") { b in
            let centre = (b.box.top + b.box.bottom) / 2
            if scene.canvas == .portrait, abs(centre - old) < 0.06 || b.box.top <= 0 { b.box.top = sp - h / 2; b.box.bottom = sp + h / 2 }
        }
        return s
    }

    /// Gives a layer's box the height that matches the picture's real shape.
    static func matchShape(_ scene: StudioScene, _ id: String, aspect: CGFloat, _ f: OutputFormat) -> StudioScene {
        guard let g = scene.layer(id), aspect > 0 else { return scene }
        let a = g.rotation % 180 == 90 ? 1 / aspect : aspect
        let h = g.box.width * CGFloat(f.width) / a / CGFloat(f.height)
        if id == "game", hasSplit(scene) { return withSplit(scene, h) }
        var s = scene
        s.edit(id) { $0.box.bottom = min(1, max(g.box.top + 0.05, g.box.top + h)) }
        return s
    }
}

/// Where a layer is drawn (canvas pixels) and which part of the upright picture it shows (0..1).
struct DrawPlan {
    var quad: CGRect
    var window: CGRect

    init(_ l: Layer, picture: CGSize, canvas: CGSize) {
        let box = CGRect(x: l.box.left * canvas.width, y: l.box.top * canvas.height,
                         width: max(1, l.box.width * canvas.width), height: max(1, l.box.height * canvas.height))
        var u = CGRect(x: l.crop.left, y: l.crop.top, width: max(0.01, l.crop.width), height: max(0.01, l.crop.height))
        var q = box
        let have = (picture.width * u.width) / max(1, picture.height * u.height), want = box.width / box.height
        let px = 0.5 + 0.5 * min(1, max(-1, l.panX)), py = 0.5 + 0.5 * min(1, max(-1, l.panY))
        func cutSides(_ keep: CGFloat) { if keep < 0.999 { let w = u.width * keep; u.origin.x += (u.width - w) * px; u.size.width = w } }
        func cutEnds(_ keep: CGFloat) { if keep < 0.999 { let h = u.height * keep; u.origin.y += (u.height - h) * py; u.size.height = h } }
        switch l.fit {
        case .stretch: break
        case .fill: if have > want { cutSides(want / have) } else { cutEnds(have / want) }
        case .fit:
            let t = min(1, max(0, l.fillAmount))
            if have > want {
                let h = box.width / have + t * (box.height - box.width / have)
                q = CGRect(x: box.minX, y: box.midY - h / 2, width: box.width, height: h)
                cutSides(box.width / (h * have))
            } else {
                let w = box.height * have + t * (box.width - box.height * have)
                q = CGRect(x: box.midX - w / 2, y: box.minY, width: w, height: box.height)
                cutEnds(box.height / (w / have))
            }
        }
        let z = min(8, max(1, l.zoom))
        if z > 1 {
            let w = u.width / z, h = u.height / z
            u = CGRect(x: u.minX + (u.width - w) * px, y: u.minY + (u.height - h) * py, width: w, height: h)
        }
        quad = q; window = u
    }
}
