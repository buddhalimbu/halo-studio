import AVFoundation
import CoreImage
import UIKit
import Vision

// The facecam's frame, name tag and face effects, the same as FacecamLook.kt in the Android app.

enum FrameStyle: String, Codable, CaseIterable, Identifiable {
    case none, neon, gradient, gaming, gold, minimal, nepali, custom, lights, energy, nepal, dragon
    var id: String { rawValue }
    var label: String {
        switch self {
        case .none: return "None"
        case .neon: return "Neon glow"
        case .gradient: return "Gradient"
        case .gaming: return "Gaming corners"
        case .gold: return "Gold"
        case .minimal: return "Minimal"
        case .nepali: return "Nepali style"
        case .custom: return "My PNG"
        case .lights: return "Neon lights"
        case .energy: return "Energy"
        case .nepal: return "Nepal Pride"
        case .dragon: return "Jade Dragon"
        }
    }
    /// What the frame shader reads.
    var code: CGFloat { CGFloat(FrameStyle.allCases.firstIndex(of: self)!) }
    var moves: Bool { [.neon, .gradient, .gaming, .gold].contains(self) || wide }
    /// The user picks two colours and the corners.
    var raced: Bool { self == .lights || self == .energy }
    /// Shines well outside the facecam's box.
    var wide: Bool { code >= 8 }
    /// The newest first, right after "None".
    static let shown: [FrameStyle] = [.none, .lights, .energy, .nepal, .dragon, .neon, .gradient, .gaming, .gold, .minimal, .nepali, .custom]
    var tinted: Bool { [.neon, .gaming, .minimal].contains(self) }
}

/// How a racing frame, and the facecam's picture with it, is cut at the corners.
enum FrameCorners: String, Codable, CaseIterable, Identifiable {
    case own, cut, gaming, slant
    var id: String { rawValue }
    var label: String { switch self { case .own: return "Facecam's shape"; case .cut: return "Cut corners"; case .gaming: return "Gaming"; case .slant: return "Two cut corners" } }
    /// What the shader reads.
    var code: Int { FrameCorners.allCases.firstIndex(of: self)! }
}

/// Drawn as part of the facecam: it always has the facecam's place, size and shape.
struct FacecamFrame: Codable, Equatable {
    var style = FrameStyle.none
    var color: UInt32 = 0xFF25D9FF
    /// 1 = normal thickness. The thickness also follows the facecam's size.
    var size: CGFloat = 1
    var animated = true
    var tagOn = false
    var tag = ""
    /// The second light of the racing frames.
    var color2: UInt32 = 0xFF1450FF
    var rainbow = false
    var corners = FrameCorners.own
    /// The moving dots, or the sparks that fly off.
    var dots = true
    var showsTag: Bool { tagOn && !tag.trimmingCharacters(in: .whitespaces).isEmpty }
    var isNone: Bool { style == .none && !showsTag }

    /// Which corners are cut off a facecam of this shape; a round one stays round.
    func cut(_ shape: LayerShape) -> Int { style.raced && shape != .circle ? corners.code : 0 }
    /// How much is cut off each corner of a facecam of this size.
    static func cutSize(_ s: CGSize) -> CGFloat { min(s.width, s.height) * 0.115 }

    /// One drawing unit in pixels: the frames were drawn around a facecam 292 units high.
    func unit(_ s: CGSize) -> CGFloat {
        let u = min(s.width, s.height) / 292, own = min(1.5, max(0.6, size))
        switch style {
        case .nepal: return min(u, s.width / 430) * own
        case .dragon: return u * own
        default: return u * min(2.5, max(0.4, size))
        }
    }

    /// `box` moved in from the edges of the canvas, so nothing of the frame is cut off.
    func movedIn(_ box: NRect, canvas: CGSize) -> NRect {
        let u = unit(CGSize(width: box.width * canvas.width, height: box.height * canvas.height))
        let room: (side: CGFloat, top: CGFloat, bottom: CGFloat) = style == .nepal ? (96, 72, 62) : style == .dragon ? (58, 58, 58) : (46, 46, 46)
        func shift(_ lo: CGFloat, _ hi: CGFloat, _ a: CGFloat, _ b: CGFloat) -> CGFloat {
            if hi - lo + a + b >= 1 { return (a + 1 - b) / 2 - (lo + hi) / 2 }
            if lo < a { return a - lo }
            return hi > 1 - b ? 1 - b - hi : 0
        }
        let side = room.side * u / canvas.width
        let dx = shift(box.left, box.right, side, side), dy = shift(box.top, box.bottom, room.top * u / canvas.height, room.bottom * u / canvas.height)
        return NRect(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy)
    }

    func thickness(_ box: CGSize) -> CGFloat {
        let side = min(box.width, box.height)
        return max(3, min(side * (style == .nepali ? 0.085 : 0.04) * min(2.5, max(0.4, size)), side * 0.2))
    }
}

extension FacecamFrame {
    /// Layouts saved by an older version don't have the newer settings.
    init(from decoder: Decoder) throws {
        self.init()
        let c = try decoder.container(keyedBy: CodingKeys.self)
        style = try c.decodeIfPresent(FrameStyle.self, forKey: .style) ?? style
        color = try c.decodeIfPresent(UInt32.self, forKey: .color) ?? color
        size = try c.decodeIfPresent(CGFloat.self, forKey: .size) ?? size
        animated = try c.decodeIfPresent(Bool.self, forKey: .animated) ?? animated
        tagOn = try c.decodeIfPresent(Bool.self, forKey: .tagOn) ?? tagOn
        tag = try c.decodeIfPresent(String.self, forKey: .tag) ?? tag
        color2 = try c.decodeIfPresent(UInt32.self, forKey: .color2) ?? color2
        rainbow = try c.decodeIfPresent(Bool.self, forKey: .rainbow) ?? rainbow
        corners = try c.decodeIfPresent(FrameCorners.self, forKey: .corners) ?? corners
        dots = try c.decodeIfPresent(Bool.self, forKey: .dots) ?? dots
    }
}

/// A ready-made mix of colours and corners for the racing frames.
struct FrameLook: Identifiable {
    let label: String, style: FrameStyle, one: UInt32, two: UInt32
    var corners = FrameCorners.own, rainbow = false, shape: LayerShape?
    var id: String { style.rawValue + label }
    func on(_ f: FacecamFrame) -> FacecamFrame {
        var r = f
        r.style = style; r.color = one; r.color2 = two; r.corners = corners; r.rainbow = rainbow
        return r
    }
    /// Only the circle looks make the facecam round; a shape the user chose is kept otherwise.
    func shape(_ now: LayerShape) -> LayerShape { shape == .circle ? .circle : shape == .rounded && now == .rectangle ? .rounded : now }

    static let all: [FrameLook] = [
        FrameLook(label: "Blue", style: .lights, one: 0xFF1450FF, two: 0xFF1450FF),
        FrameLook(label: "Red", style: .lights, one: 0xFFFF1420, two: 0xFFFF1420),
        FrameLook(label: "Nepal", style: .lights, one: 0xFFFF1432, two: 0xFF1E4BFF, corners: .cut),
        FrameLook(label: "Purple", style: .lights, one: 0xFF8C28FF, two: 0xFF8C28FF, shape: .rounded),
        FrameLook(label: "Green Gamer", style: .lights, one: 0xFF1EFF3C, two: 0xFF1EFF3C, corners: .gaming),
        FrameLook(label: "Gold", style: .lights, one: 0xFFFF9614, two: 0xFFFF9614, corners: .cut),
        FrameLook(label: "Rainbow", style: .lights, one: 0xFFFF1432, two: 0xFF1E4BFF, rainbow: true, shape: .rounded),
        FrameLook(label: "Pink x Aqua", style: .lights, one: 0xFFFF1E96, two: 0xFF14D2FF, corners: .gaming),
        FrameLook(label: "Circle", style: .lights, one: 0xFF1450FF, two: 0xFFA01EFF, shape: .circle),
        FrameLook(label: "Pink x Aqua", style: .energy, one: 0xFFFF1464, two: 0xFF14E6DC),
        FrameLook(label: "Fire x Ice", style: .energy, one: 0xFFFF5A0A, two: 0xFF1E8CFF, shape: .rounded),
        FrameLook(label: "Nepal", style: .energy, one: 0xFFFF1432, two: 0xFF2350FF, corners: .cut),
        FrameLook(label: "Violet Storm", style: .energy, one: 0xFFA032FF, two: 0xFF28D2FF, corners: .gaming),
        FrameLook(label: "Toxic x Purple", style: .energy, one: 0xFF5AFF14, two: 0xFFB428FF, corners: .slant),
        FrameLook(label: "RGB Flow", style: .energy, one: 0xFFFF1464, two: 0xFF14E6DC, rainbow: true, shape: .rounded),
        FrameLook(label: "Gold", style: .energy, one: 0xFFFFAA1E, two: 0xFFFF4614, corners: .cut),
        FrameLook(label: "Blood Moon", style: .energy, one: 0xFFFF0F28, two: 0xFFFF5A78, corners: .gaming),
        FrameLook(label: "Circle", style: .energy, one: 0xFFFF28B4, two: 0xFF28B4FF, shape: .circle),
    ]
}

/// Face effects, 0...1 each. All 0 = off, and then nothing extra runs.
struct Beauty: Codable, Equatable {
    var smooth: CGFloat = 0
    /// Softer lines, dark circles and spots, and an even skin tone.
    var young: CGFloat = 0
    var glow: CGFloat = 0
    var eyes: CGFloat = 0
    var teeth: CGFloat = 0
    var slim: CGFloat = 0
    var jaw: CGFloat = 0
    var bigEyes: CGFloat = 0
    var isNone: Bool { self == Beauty() }
    static let presets: [(String, Beauty)] = [
        ("Off", Beauty()),
        ("Natural", Beauty(smooth: 0.35, young: 0.15, eyes: 0.1)),
        ("Smooth", Beauty(smooth: 0.8, young: 0.3, glow: 0.1, eyes: 0.2, teeth: 0.2)),
        ("Young", Beauty(smooth: 0.8, young: 1, glow: 0.2, eyes: 0.6, teeth: 0.6, slim: 0.15, jaw: 0.1, bigEyes: 0.1)),
        ("Glow", Beauty(smooth: 0.8, young: 0.8, glow: 1, eyes: 0.6, teeth: 0.6, slim: 0.15, jaw: 0.1, bigEyes: 0.1)),
    ]
}

/// Kept between layouts and between two starts of the app.
struct FaceLook: Codable, Equatable { var frame = FacecamFrame(), beauty = Beauty() }

/// Where the face is, in pixels of the upright facecam picture (`size`), origin top-left. Eye 0 is on the left of the picture.
struct FaceMap: Equatable {
    var size: CGSize
    var eye0: CGPoint, eye1: CGPoint, eyeR: CGFloat
    var mouth: CGPoint, mouthW: CGFloat, mouthOpen: CGFloat
    var face: CGPoint, faceW: CGFloat, faceH: CGFloat
    var skin: (CGFloat, CGFloat, CGFloat)

    static func == (a: FaceMap, b: FaceMap) -> Bool { a.size == b.size && a.eye0 == b.eye0 && a.eye1 == b.eye1 && a.face == b.face && a.mouth == b.mouth && a.skin == b.skin }

    init?(size: CGSize, contour: [CGPoint], eyeA: [CGPoint], eyeB: [CGPoint], lips: [CGPoint], inner: [CGPoint], colour: (CGPoint) -> (CGFloat, CGFloat, CGFloat)?) {
        guard contour.count > 5, eyeA.count > 2, eyeB.count > 2, lips.count > 2 else { return nil }
        func mid(_ p: [CGPoint]) -> CGPoint { CGPoint(x: p.map(\.x).reduce(0, +) / CGFloat(p.count), y: p.map(\.y).reduce(0, +) / CGFloat(p.count)) }
        let m = mid(lips)
        var a = mid(eyeA), b = mid(eyeB)
        // Eye 0 to eye 1 must run so that the mouth is on the "down" side.
        let left: CGFloat = (b.x - a.x) * (m.y - a.y), right: CGFloat = (b.y - a.y) * (m.x - a.x)
        if left < right { swap(&a, &b) }
        let d = hypot(b.x - a.x, b.y - a.y)
        guard d > 8 else { return nil }
        let ux = (b.x - a.x) / d, uy = (b.y - a.y) / d
        func span(_ p: [CGPoint], _ x: CGFloat, _ y: CGFloat) -> (CGFloat, CGFloat) { let v = p.map { $0.x * x + $0.y * y }; return (v.min()!, v.max()!) }
        func width(_ p: [CGPoint]) -> CGFloat { let s = span(p, ux, uy); return s.1 - s.0 }
        let across = span(contour, ux, uy), chin = span(contour, -uy, ux).1
        // Vision's outline runs along the jaw only, so the forehead is placed from the eyes and the chin.
        let ex: CGFloat = (a.x + b.x) / 2, ey: CGFloat = (a.y + b.y) / 2
        let eyeLine: CGFloat = ux * ey - uy * ex, top: CGFloat = eyeLine - (chin - eyeLine) * 0.72
        let cx: CGFloat = (across.0 + across.1) / 2, cy: CGFloat = (chin + top) / 2
        self.size = size
        eye0 = a; eye1 = b; eyeR = (width(eyeA) + width(eyeB)) / 4
        mouth = m; mouthW = width(lips) / 2
        if inner.count > 2 { let s = span(inner, -uy, ux); mouthOpen = (s.1 - s.0) / 2 } else { mouthOpen = 0 }
        face = CGPoint(x: cx * ux - cy * uy, y: cx * uy + cy * ux); faceW = (across.1 - across.0) / 2; faceH = (chin - top) / 2
        var sum: (CGFloat, CGFloat, CGFloat) = (0, 0, 0), n: CGFloat = 0
        for e in [a, b] { for dx in -1...1 { for dy in -1...1 {
            let i = CGFloat(dx) * eyeR * 0.35, j = CGFloat(dy) * eyeR * 0.35, down = eyeR * 2.1 + j
            let x: CGFloat = e.x + ux * i - uy * down
            let y: CGFloat = e.y + uy * i + ux * down
            if let c = colour(CGPoint(x: x, y: y)) { sum.0 += c.0; sum.1 += c.1; sum.2 += c.2; n += 1 }
        } } }
        guard n > 0 else { return nil }
        skin = (sum.0 / n, sum.1 / n, sum.2 / n)
    }

    /// Steady while the head is still, quick when it moves.
    func after(_ o: FaceMap?) -> FaceMap {
        guard let o, o.size == size else { return self }
        let moved = max(abs(face.x - o.face.x), abs(face.y - o.face.y), abs(eye0.y - o.eye0.y), abs(eye1.y - o.eye1.y)) / max(1, eyeR)
        if moved > 4 { return self }
        let k = min(1, 0.35 + moved)
        func n(_ a: CGFloat, _ b: CGFloat) -> CGFloat { a + (b - a) * k }
        func p(_ a: CGPoint, _ b: CGPoint) -> CGPoint { CGPoint(x: n(a.x, b.x), y: n(a.y, b.y)) }
        var r = self
        r.eye0 = p(o.eye0, eye0); r.eye1 = p(o.eye1, eye1); r.eyeR = n(o.eyeR, eyeR); r.mouth = p(o.mouth, mouth); r.mouthW = n(o.mouthW, mouthW); r.mouthOpen = n(o.mouthOpen, mouthOpen)
        r.face = p(o.face, face); r.faceW = n(o.faceW, faceW); r.faceH = n(o.faceH, faceH)
        r.skin = (n(o.skin.0, skin.0), n(o.skin.1, skin.1), n(o.skin.2, skin.2))
        return r
    }

    /// A point of the upright picture in the camera's own picture of `s` pixels, which is shown turned clockwise by `turn`. Both top-left.
    static func stored(_ p: CGPoint, _ turn: Int, _ s: CGSize) -> CGPoint {
        switch turn {
        case 90: return CGPoint(x: p.y, y: s.height - p.x)
        case 180: return CGPoint(x: s.width - p.x, y: s.height - p.y)
        case 270: return CGPoint(x: s.width - p.y, y: p.x)
        default: return p
        }
    }
}

/// Follows the face in the facecam, about 12 times a second and only while a face effect is on.
/// Pictures stay on this device and are not kept.
final class FaceTracker: @unchecked Sendable {
    private let q = DispatchQueue(label: "face", qos: .userInitiated)
    private let lock = NSLock()
    private var busy = false, next = 0.0
    private var found: [(at: Double, map: FaceMap)] = []

    func offer(_ b: CVPixelBuffer, turn: Int, light: Bool) {
        let now = Compositor.now
        let go: Bool = lock.withLock { if busy || now < next { return false }; busy = true; next = now + (light ? 0.16 : 0.08); return true }
        guard go else { return }
        q.async { [self] in
            let m = Self.find(b, turn)
            lock.withLock {
                busy = false
                if let m { found.append((now, m.after(found.last?.map))) }
                while let f = found.first, now - f.at > 2 { found.removeFirst() }
            }
        }
    }

    func forget() { lock.withLock { found = [] } }

    /// The face as it was at `t`, which matters while the facecam is held back by the voice delay.
    func face(at t: Double) -> FaceMap? {
        lock.withLock {
            guard let f = found.last(where: { $0.at <= t + 0.02 }) ?? found.first, abs(t - f.at) < 0.6 else { return nil }
            return f.map
        }
    }

    private static func find(_ b: CVPixelBuffer, _ turn: Int) -> FaceMap? {
        let s = CGSize(width: CVPixelBufferGetWidth(b), height: CVPixelBufferGetHeight(b)), size = turn % 180 == 0 ? s : CGSize(width: s.height, height: s.width)
        let way: CGImagePropertyOrientation = turn == 90 ? .right : turn == 180 ? .down : turn == 270 ? .left : .up
        let r = VNDetectFaceLandmarksRequest()
        try? VNImageRequestHandler(cvPixelBuffer: b, orientation: way, options: [:]).perform([r])
        guard let f = r.results?.max(by: { $0.boundingBox.width < $1.boundingBox.width }), let l = f.landmarks,
              let contour = l.faceContour, let e0 = l.leftEye, let e1 = l.rightEye, let lips = l.outerLips else { return nil }
        // Vision measures from the bottom.
        func points(_ x: VNFaceLandmarkRegion2D?) -> [CGPoint] { x?.pointsInImage(imageSize: size).map { CGPoint(x: $0.x, y: size.height - $0.y) } ?? [] }
        CVPixelBufferLockBaseAddress(b, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(b, .readOnly) }
        return FaceMap(size: size, contour: points(contour), eyeA: points(e0), eyeB: points(e1), lips: points(lips), inner: points(l.innerLips)) { p in colour(b, FaceMap.stored(p, turn, s)) }
    }

    /// One pixel's colour; the buffer is locked.
    private static func colour(_ b: CVPixelBuffer, _ p: CGPoint) -> (CGFloat, CGFloat, CGFloat)? {
        let x = Int(p.x), y = Int(p.y), f = CVPixelBufferGetPixelFormatType(b)
        guard p.x >= 0, p.y >= 0, x < CVPixelBufferGetWidth(b), y < CVPixelBufferGetHeight(b) else { return nil }
        if f == kCVPixelFormatType_32BGRA {
            guard let d = CVPixelBufferGetBaseAddress(b)?.assumingMemoryBound(to: UInt8.self) else { return nil }
            let i = y * CVPixelBufferGetBytesPerRow(b) + x * 4
            return (CGFloat(d[i + 2]) / 255, CGFloat(d[i + 1]) / 255, CGFloat(d[i]) / 255)
        }
        let video = f == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        guard video || f == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange,
              let l = CVPixelBufferGetBaseAddressOfPlane(b, 0)?.assumingMemoryBound(to: UInt8.self), let c = CVPixelBufferGetBaseAddressOfPlane(b, 1)?.assumingMemoryBound(to: UInt8.self) else { return nil }
        let i = y / 2 * CVPixelBufferGetBytesPerRowOfPlane(b, 1) + x / 2 * 2, k: CGFloat = video ? 224 : 255
        var v = CGFloat(l[y * CVPixelBufferGetBytesPerRowOfPlane(b, 0) + x])
        v = video ? (v - 16) / 219 : v / 255
        let cb = (CGFloat(c[i]) - 128) / k, cr = (CGFloat(c[i + 1]) - 128) / k
        func one(_ x: CGFloat) -> CGFloat { min(1, max(0, x)) }
        return (one(v + 1.402 * cr), one(v - 0.344 * cb - 0.714 * cr), one(v + 1.772 * cb))
    }
}

/// Draws the face effects and the frames. The formulas are the same as in the Android app.
enum LookKernels {
    static let beauty = CIKernel(source: beautySource)
    static let frame = CIKernel(source: frameSource)

    /// `m` in the upright picture; `image` is the camera's own picture, shown turned clockwise by `turn`.
    static func apply(_ b: Beauty, _ m: FaceMap, turn: Int, strength: CGFloat, light: Bool, to image: CIImage) -> CIImage {
        let e = image.extent
        guard let k = beauty, strength > 0, e.width > 1, e.height > 1 else { return image }
        let shown = turn % 180 == 0 ? e.width : e.height, z = shown / m.size.width
        // Core Image measures from the bottom.
        func at(_ p: CGPoint) -> CGPoint {
            let s = FaceMap.stored(CGPoint(x: p.x * z, y: p.y * z), turn, e.size)
            return CGPoint(x: e.minX + s.x, y: e.maxY - s.y)
        }
        let e0 = at(m.eye0), e1 = at(m.eye1), c = at(m.face), mouth = at(m.mouth), d = max(1, hypot(e1.x - e0.x, e1.y - e0.y))
        let ax = CGPoint(x: (e1.x - e0.x) / d, y: (e1.y - e0.y) / d), ay = CGPoint(x: ax.y, y: -ax.x)
        func v(_ x: CGFloat) -> CGFloat { min(1, max(0, x)) * strength }
        let reach = m.faceW * z * 0.6
        let out = k.apply(extent: e, roiCallback: { _, r in r.insetBy(dx: -reach, dy: -reach) }, arguments: [
            image.clampedToExtent(),
            CIVector(x: c.x, y: c.y, z: max(1, m.faceW * z), w: max(1, m.faceH * z)), CIVector(x: ax.x, y: ax.y, z: ay.x, w: ay.y),
            CIVector(x: e0.x, y: e0.y, z: e1.x, w: e1.y), CIVector(x: mouth.x, y: mouth.y, z: max(1, m.mouthW * z), w: m.mouthOpen * z),
            CIVector(x: m.skin.0, y: m.skin.1, z: m.skin.2, w: max(1, m.eyeR * z)),
            CIVector(x: v(b.smooth), y: v(b.young), z: v(b.glow), w: v(b.eyes)), CIVector(x: v(b.slim), y: v(b.jaw), z: v(b.bigEyes), w: v(b.teeth)),
            light ? 1.0 : 0.0,
        ])
        return out?.cropped(to: e) ?? image
    }

    /// `box` in Core Image coordinates.
    static func draw(_ f: FacecamFrame, _ box: CGRect, radius: CGFloat, seconds: Double) -> CIImage? {
        let w = f.thickness(box.size), room = f.style == .neon ? w * 2.6 : 1, c = argb(f.color)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        c.getRed(&r, green: &g, blue: &b, alpha: &a)
        let area = box.insetBy(dx: -room, dy: -room).integral
        return frame?.apply(extent: area, roiCallback: { _, r in r }, arguments: [
            CIVector(x: box.midX, y: box.midY), CIVector(x: box.width / 2, y: box.height / 2),
            CIVector(x: min(radius, min(box.width, box.height) / 2), y: w, z: f.style.code, w: f.animated ? CGFloat(seconds.truncatingRemainder(dividingBy: 60)) : 0),
            CIVector(x: r, y: g, z: b),
        ])
    }

    private static let beautySource = """
float lum(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float blob(vec2 d, vec2 ax, vec2 ay, vec2 r) { return length(vec2(dot(d, ax), dot(d, ay)) / max(r, vec2(1.0))); }
vec2 warp(vec2 p, vec2 c, vec2 a, vec2 ax, vec2 ay, vec2 e0, vec2 e1, float er, float slim, float jaw, float big) {
    vec2 q = p - c;
    float x = dot(q, ax);
    float y = dot(q, ay) / a.y;
    float reach = length(vec2(x / a.x / 1.5, y / 1.35));
    float close = 1.0 - smoothstep(0.55, 1.0, reach);
    float k = slim * 0.16 * smoothstep(-0.5, 0.35, y) + jaw * 0.16 * smoothstep(0.25, 0.9, y);
    p += ax * (x * k * close);
    vec2 d0 = p - e0;
    vec2 d1 = p - e1;
    float r0 = 1.0 - min(length(d0) / (er * 2.6), 1.0);
    float r1 = 1.0 - min(length(d1) / (er * 2.6), 1.0);
    return p - d0 * (big * 0.3 * r0 * r0) - d1 * (big * 0.3 * r1 * r1);
}
kernel vec4 facecamBeauty(sampler src, vec4 place, vec4 axes, vec4 eyes, vec4 lipsAt, vec4 tone, vec4 look0, vec4 face1, float light) {
    vec2 at = destCoord();
    vec2 c = place.xy;
    vec2 a = place.zw;
    vec2 ax = axes.xy;
    vec2 ay = axes.zw;
    vec2 e0 = eyes.xy;
    vec2 e1 = eyes.zw;
    vec2 m = lipsAt.xy;
    vec2 mh = lipsAt.zw;
    vec3 skin = tone.rgb;
    float er = tone.a;
    vec2 p = warp(at, c, a, ax, ay, e0, e1, er, face1.x, face1.y, face1.z);
    vec4 px = sample(src, samplerTransform(src, p));
    vec3 col = px.rgb;
    vec2 q = p - c;
    float oval = 1.0 - smoothstep(0.80, 1.04, blob(q, ax, ay, a));
    float eye = min(blob(p - e0, ax, ay, vec2(er * 1.2, er * 0.58)), blob(p - e1, ax, ay, vec2(er * 1.2, er * 0.58)));
    float lips = blob(p - m, ax, ay, vec2(mh.x * 1.15, mh.y + mh.x * 0.34));
    float skinArea = oval * smoothstep(0.75, 1.25, eye) * smoothstep(0.7, 1.2, lips);
    float skinLum = max(lum(skin), 0.08);
    if (oval > 0.0) {
        float need = max(look0.x, max(look0.y * 0.85, look0.z * 0.4));
        vec3 avg = col;
        if (skinArea > 0.0 && need > 0.0) {
            float n = 1.0;
            for (int ring = 1; ring <= 3; ring++) {
                float on = (light > 0.5 && ring != 2) ? 0.0 : 1.0;
                if (on > 0.5) {
                    float rr = a.x * (0.012 + 0.022 * float(ring));
                    for (int k = 0; k < 8; k++) {
                        float ang = float(k) * 0.7853982 + float(ring) * 0.39;
                        vec3 t = sample(src, samplerTransform(src, p + vec2(cos(ang), sin(ang)) * rr)).rgb;
                        float w = 1.0 - smoothstep(0.14 + 0.10 * look0.y, 0.36 + 0.16 * look0.y, distance(t, col));
                        avg += t * w;
                        n += w;
                    }
                }
            }
            avg /= n;
        }
        // hair, brows and beard are much darker than this person's own skin: they keep their detail
        float area = skinArea * smoothstep(0.42, 0.68, lum(avg) / skinLum);
        vec3 detail = col - avg;
        float keep = max(smoothstep(0.12 + 0.07 * look0.y, 0.28 + 0.10 * look0.y, abs(lum(detail))), 0.16 * (1.0 - 0.5 * look0.y));
        vec3 done = avg + detail * mix(1.0, keep, need);
        float under = 1.0 - smoothstep(0.45, 1.0, min(blob(p - e0 - ay * er * 1.25, ax, ay, vec2(er * 1.4, er * 0.8)), blob(p - e1 - ay * er * 1.25, ax, ay, vec2(er * 1.4, er * 0.8))));
        float lift = clamp(skinLum / max(lum(done), 0.05), 1.0, 1.4);
        done *= mix(1.0, lift, under * look0.y * 0.6);
        done = mix(done, skin * (lum(done) / skinLum), 0.2 * look0.y);
        done = 1.0 - (1.0 - done) * (1.0 - avg * 0.24 * look0.z);
        col = mix(col, clamp(done, 0.0, 1.0), area);

        float hi = max(col.r, max(col.g, col.b));
        float lo = min(col.r, min(col.g, col.b));
        float pale = 1.0 - smoothstep(0.14, 0.36, hi - lo);
        float ball = 1.0 - smoothstep(0.75, 1.05, min(blob(p - e0, ax, ay, vec2(er, er * 0.5)), blob(p - e1, ax, ay, vec2(er, er * 0.5))));
        col += vec3(0.15, 0.15, 0.17) * (ball * pale * smoothstep(0.25, 0.55, lum(col)) * look0.w);
        float inside = (1.0 - smoothstep(0.8, 1.05, blob(p - m, ax, ay, vec2(mh.x * 0.95, max(mh.y, 1.0))))) * step(er * 0.12, mh.y);
        float tooth = inside * smoothstep(0.45, 0.8, lum(col) / skinLum) * (1.0 - smoothstep(0.10, 0.28, col.r - col.g));
        float white = min(1.0, (col.r + col.g) * 0.5 + 0.05);
        col = mix(col, vec3(white, white, white * 0.98), tooth * face1.w * 0.7);
    }
    return vec4(col, 1.0);
}
"""

    private static let frameSource = """
float edge(vec2 p, vec2 h, float r) {
    vec2 q = abs(p) - h + vec2(r);
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}
// distance along the outline from the middle of the top or bottom edge, and the length of one quarter
vec2 along(vec2 p, vec2 h, float r) {
    vec2 q = abs(p);
    vec2 s = h - vec2(r);
    float arc = r * 1.5707963;
    float t = q.x;
    if (q.x > s.x && q.y > s.y && r > 0.5) t = s.x + r * atan(q.x - s.x, q.y - s.y);
    else if (h.x - q.x < h.y - q.y) t = s.x + arc + max(s.y - q.y, 0.0);
    return vec2(min(t, s.x + arc + s.y), s.x + arc + s.y);
}
vec3 wheel(float t) {
    vec3 a = vec3(1.0, 0.24, 0.43);
    vec3 b = vec3(1.0, 0.70, 0.18);
    vec3 c = vec3(0.21, 0.84, 0.54);
    vec3 d = vec3(0.18, 0.61, 1.0);
    vec3 e = vec3(0.64, 0.36, 1.0);
    float x = fract(t) * 5.0;
    vec3 o = mix(a, b, clamp(x, 0.0, 1.0));
    o = mix(o, c, clamp(x - 1.0, 0.0, 1.0));
    o = mix(o, d, clamp(x - 2.0, 0.0, 1.0));
    o = mix(o, e, clamp(x - 3.0, 0.0, 1.0));
    return mix(o, a, clamp(x - 4.0, 0.0, 1.0));
}
vec4 frame(vec2 p, vec2 h, float r, float w, float look, vec3 tint, float time) {
    float d = edge(p, h, r);
    float band = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w + 0.5, 0.0, 1.0);
    float turn = atan(p.y, p.x) / 6.2831853;
    if (look < 1.5) {
        float l = abs(d + w * 0.5) - w * 0.18;
        float core = clamp(0.5 - l, 0.0, 1.0);
        float glow = exp(-max(l, 0.0) / max(w * 0.55, 1.0)) * (0.72 + 0.28 * cos(6.2831853 * (turn * 2.0 - time / 4.0)));
        glow *= 1.0 - smoothstep(w * 1.6, w * 2.4, l);
        float al = max(core, glow * 0.95);
        return vec4(mix(tint, vec3(1.0), core * 0.8) * al, al);
    }
    if (look < 2.5) return vec4(wheel(turn - time / 12.0) * band, band);
    if (look < 3.5) {
        vec2 s = along(p, h, r);
        float mid = h.x - r + r * 0.7853982;
        float len = min(h.x, h.y) * (0.42 + 0.05 * sin(6.2831853 * time / 3.0)) + r * 0.4;
        float corner = clamp(len - abs(s.x - mid) + 0.5, 0.0, 1.0);
        bool main1 = p.x * p.y > 0.0;
        float thin = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w * 0.6 + 0.5, 0.0, 1.0);
        float al = corner * (main1 ? band : thin);
        return vec4((main1 ? tint : vec3(1.0)) * al, al);
    }
    if (look < 4.5) {
        float x = (p.x + p.y) / (h.x + h.y);
        vec3 g = mix(vec3(0.56, 0.36, 0.07), vec3(1.0, 0.90, 0.62), pow(0.5 + 0.5 * sin(x * 7.0 + 0.6), 1.4));
        float shine = (x - (fract(time / 5.0) * 5.0 - 1.6)) * 5.0;
        g = mix(g, vec3(1.0, 0.99, 0.93), exp(-shine * shine) * 0.9);
        g *= 1.0 - 0.55 * smoothstep(w * 0.80, w * 0.92, -d);
        return vec4(g * band, band);
    }
    if (look < 5.5) {
        float al = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w * 0.3 + 0.5, 0.0, 1.0);
        return vec4(tint * al, al);
    }
    vec2 s = along(p, h, r);
    float n = max(floor(s.y / (w * 0.75) + 0.5), 1.0);
    float u = s.x / s.y * n;
    float v = -d / w;
    float cell = mod(floor(u), 4.0);
    vec3 yarn = cell < 0.5 ? vec3(1.0) : cell < 1.5 ? vec3(0.95, 0.70, 0.16) : cell < 2.5 ? vec3(1.0) : vec3(0.08, 0.19, 0.43);
    float tri = clamp((1.0 - abs(2.0 * fract(u) - 1.0) - (v - 0.08) / 0.66) * w * 0.35 + 0.5, 0.0, 1.0) * step(0.08, v);
    vec3 cloth = mix(vec3(0.70, 0.12, 0.17), yarn, tri);
    cloth = mix(cloth, vec3(1.0), smoothstep(0.86, 0.90, v));
    return vec4(cloth * band, band);
}
kernel vec4 facecamFrame(vec2 mid, vec2 h, vec4 k, vec3 tint) {
    vec2 at = destCoord();
    return frame(vec2(at.x - mid.x, mid.y - at.y), h, k.x, k.y, k.z, tint, k.w);
}
"""
}

extension Paint {
    /// The facecam's name tag, in the look of its frame.
    static func tag(_ f: FacecamFrame, height: CGFloat, room: CGFloat) -> CIImage {
        let font = UIFont.systemFont(ofSize: height * 0.52, weight: .bold), pad = height * 0.55
        let text = f.tag.trimmingCharacters(in: .whitespaces) as NSString
        let want = ceil(text.size(withAttributes: [.font: font]).width), w = max(height, min(room, want + 2 * pad)).rounded()
        return image(CGSize(width: w, height: height)) { c in
            let line = max(1.5, height * 0.06), r = CGRect(x: line / 2, y: line / 2, width: w - line, height: height - line)
            let path = UIBezierPath(roundedRect: r, cornerRadius: f.style == .gaming ? 0 : r.height / 2)
            path.lineWidth = line
            var ink = UIColor.white, fill = UIColor(white: 0, alpha: 0.67), edge: UIColor?
            switch f.style {
            case .neon: fill = argb(0xFF05141C); edge = argb(f.color)
            case .gradient: fill = .white; ink = argb(0xFF16181F)
            case .gaming:
                fill = argb(f.color)
                let v = f.color, l = 0.299 * Double(v >> 16 & 255) + 0.587 * Double(v >> 8 & 255) + 0.114 * Double(v & 255)
                ink = l > 160 ? argb(0xFF101218) : .white
            case .gold: fill = argb(0xFFE6BE64); edge = argb(0xFF7B530F); ink = argb(0xFF3B2604)
            case .nepali: fill = argb(0xFF14306E); edge = .white
            case .lights, .energy: fill = argb(0xFF080A14); edge = argb(f.color)
            case .nepal: fill = argb(0xFFC8102E); edge = .white
            case .dragon: fill = argb(0xFF043C2C); edge = argb(0xFFFFD56A)
            default: break
            }
            fill.setFill(); path.fill()
            if let edge { edge.setStroke(); path.stroke() }
            let p = NSMutableParagraphStyle(); p.alignment = .center; p.lineBreakMode = .byTruncatingTail
            text.draw(in: CGRect(x: pad / 2, y: (height - font.lineHeight) / 2, width: w - pad, height: font.lineHeight), withAttributes: [.font: font, .foregroundColor: ink, .paragraphStyle: p])
        }
    }
}
