import CoreImage

/// What the frame shader needs to draw one frame at one moment. Lengths are in frame units.
/// `hx`, `hy` = half the facecam, `r` = its corner radius, `u` = 0...1 through a six second round.
/// The Android app has the same table in LinePlan.kt: change both together.
struct LinePlan {
    /// Middle of the road the pieces travel on, outside the facecam.
    private(set) var mid: CGFloat = 0
    /// Strength of the soft light.
    private(set) var glow: CGFloat = 0
    /// Moving pieces: start, length, step to the next one, thin tail (1) or fading tail (2). Then their distance outside, thickness, direction and strength.
    private(set) var a1: [CGFloat], b1: [CGFloat] = [0, 0, 1, 0], a2: [CGFloat], b2: [CGFloat] = [0, 0, 1, 0]
    /// Where four pieces are that walk from corner to corner; last one 0 = not used.
    private(set) var corner: [CGFloat] = [0, 0, 0, 0]
    /// Still lines: distance, thickness, strength.
    private(set) var r1: [CGFloat] = [0, 0, 0, 0], r2: [CGFloat] = [0, 0, 0, 0]
    /// Kind of pattern, number of colours, dark edge, strength.
    private(set) var k: [CGFloat] = [0, 1, 0, 1], q: [CGFloat] = [0, 0, 0, 0]
    private(set) var c: [UInt32] = [0xffffff, 0xffffff, 0xffffff, 0xffffff], rc: UInt32 = 0xffffff, gc: UInt32 = 0xdfe9ff

    private let hx: CGFloat, hy: CGFloat, r: CGFloat, u: CGFloat, base: CGFloat
    private var L: CGFloat

    init(_ style: FrameStyle, hx: CGFloat, hy: CGFloat, r: CGFloat, u: CGFloat, tint: UInt32?) {
        self.hx = hx; self.hy = hy; self.r = r; self.u = u
        let straight: CGFloat = 4 * (hx - r) + 4 * (hy - r)
        base = straight + 2 * r * .pi
        L = base
        a1 = [0, 0, base, 0]; a2 = [0, 1, base, 0]
        lines(style); white(style)
        if !style.drawn { k[3] = 0 }
        if let tint, style.tinted { c[0] = tint; if glow > 0 { gc = tint } }
    }

    private func vec(_ a: CGFloat, _ b: CGFloat, _ c: CGFloat, _ d: CGFloat) -> [CGFloat] { [a, b, c, d] }
    private func ez(_ x: CGFloat) -> CGFloat { let t = min(1, max(0, x)); return t * t * (3 - 2 * t) }
    private mutating func road(_ m: CGFloat) { mid = m; L = base + 2 * m * .pi }
    private mutating func col(_ x: UInt32...) { for (i, n) in x.enumerated() { c[i] = n }; k[1] = CGFloat(x.count) }
    private mutating func ring(_ o: CGFloat, _ w: CGFloat, _ a: CGFloat = 1) { r1 = [o, w, a, 0] }
    private mutating func ring2(_ o: CGFloat, _ w: CGFloat, _ a: CGFloat = 1) { r2 = [o, w, a, 0] }
    private mutating func one(_ p: ([CGFloat], [CGFloat])) { a1 = p.0; b1 = p.1 }
    private mutating func two(_ p: ([CGFloat], [CGFloat])) { a2 = p.0; b2 = p.1 }

    /// Evenly spaced pieces, about `per` apart; `mult` keeps their colours in step all the way round.
    private func cells(_ per: CGFloat, _ mult: CGFloat, _ duty: CGFloat, _ moves: CGFloat, _ off: CGFloat, _ w: CGFloat) -> ([CGFloat], [CGFloat]) {
        let n = max(1, (L / per / mult + 0.5).rounded(.down)) * mult, d = L / n
        return ([d * u * moves, d * duty, d, 0], [off, w, 1, 1])
    }

    /// `n` pieces of `len` times the whole way round.
    private func run(_ n: CGFloat, _ len: CGFloat, _ laps: CGFloat, _ off: CGFloat, _ w: CGFloat, _ dir: CGFloat = 1, _ tail: CGFloat = 0) -> ([CGFloat], [CGFloat]) {
        let back: CGFloat = tail > 0 ? len * L : 0
        return ([L * u * laps - back, len * L, L / n, tail], [off, w, dir, 1])
    }

    private mutating func walk(_ half: CGFloat, _ off: CGFloat, _ w: CGFloat) {
        let a = 2 * (hx - r), b = 2 * (hy - r), q = (r + mid) * .pi / 2, L = self.L
        let z = u * 8, k = Int(z), e = ez((z - CGFloat(k) - 0.35) / 0.65)
        let stops: [CGFloat] = [a + q / 2, a + 1.5 * q + b, 2 * a + 2.5 * q + b, 2 * a + 3.5 * q + 2 * b]
        func at(_ j: Int) -> CGFloat { stops[j % 4] + CGFloat(j / 4) * L }
        func p(_ i: Int) -> CGFloat { let from = at(k + i); return (from + (at(k + i + 1) - from) * e).truncatingRemainder(dividingBy: L) + 0.001 }
        corner = [p(0), p(1), p(2), p(3)]; a1 = [0, half, L, 0]; b1 = [off, w, 1, 1]
    }

    private mutating func draw(_ off: CGFloat, _ w: CGFloat) {
        let p = (u * 2).truncatingRemainder(dividingBy: 1), h = ez(p / 0.55), t = ez((p - 0.45) / 0.55)
        a1 = [t * 0.5 * L, (h - t) * 0.5 * L, L / 2, 0]; b1 = [off, w, 1, h - t > 0.003 ? 1 : 0]
    }

    private mutating func lines(_ s: FrameStyle) {
        switch s {
        case .f1: road(7); rc = 0x10131b; ring(1.5,3); one(cells(34,1,0.55,6,7,5))
        case .f2: road(4); col(0xff7a1a); ring(1.5,3); one(run(2,0.2,1,4,10))
        case .f3: road(7); col(0xe3173e,0x1f4fd8); one(run(2,0.5,1,7,9)); a1[1] -= 16
        case .f4: road(8.5); k[0] = 1; c = [0xe3173e,0xffffff,0x7d0c22,0]; one(cells(32,1,0.5,6,0,0)); q = vec(17,13,1,2.5)
        case .f5: road(11); k[0] = 2; col(0xffd23f,0xff6b6b,0x4dd4ac,0x5aa9ff); ring(1.25,2.5); one(cells(26,4,0.5,8,11,0)); q = vec(4.6,2,4,u * 2)
        case .f6: road(9.5); k[0] = 3; col(0xffb400,0xffb400,0xffffff); rc = 0x151924; one(cells(24,3,0.5,6,0,0)); q = vec(19,0,0,0)
        case .f7: road(12.5); k[0] = 4; col(0xffffff,0xf6a800,0x1d7a4c); rc = 0xb3122e; one(cells(30,3,0.5,3,0,0))
        case .f8: road(11.5); k[0] = 5; col(0xf4f1e8); rc = 0x0d0f14; one(cells(21,1,0.5,6,0,0)); q = vec(23,0,0,0)
        case .f9: road(12); col(0xff5d5d,0x19b5a5); ring(2,4); one(cells(60,2,0.62,4,12,7)); two(cells(30,1,0.4,4,23,3.4)); b2[2] = -1
        case .f10: road(5); col(0x00a99d); ring(1,2); one(run(2,0.3,2,5,10.5,1,1))
        case .f11: road(4); col(0xff4d4d,0xffc22e,0x2fbf71,0x3d8bff); ring(1.25,2.5); one(run(4,0.11,1,4,9))
        case .f12: road(6); col(0xff7a1a,0xffffff); ring(1,2,0.33); walk(34,6,8)
        case .f13: road(9); col(0xff2e63); c[3] = 0x22b8cf; ring(4,2.5); ring2(14,2.5); one(run(2,0.17,1,4,7)); two(run(2,0.17,1,14,7,-1))
        case .f14: road(4); ring(1,2,0.25); draw(4,8)
        case .f15: road(6); col(0xffd23f); rc = 0x10131b; ring(1.25,2.5); one(cells(58,1,0.4,5,6,6)); two(cells(58,1,0,5,6,6)); a2[0] += a2[2] * 0.7
        case .f16: road(7); col(0xe3173e,0xffffff,0x1f4fd8); one(run(3,1.0 / 3,1,7,9)); a1[1] -= 16
        case .f17: road(4); col(0x8b5cf6); ring(1.5,3); let g = (u * 3).truncatingRemainder(dividingBy: 1); let h = ez(g / 0.5); let t = ez((g - 0.5) / 0.5); let b = (u * 3).rounded(.down) / 3; a1 = vec(L*(b + t/3),L*(0.07 + (h-t)/3),L / 2,0); b1 = vec(4,11,1,1)
        case .f18: road(8); col(0xff7a1a); ring(1.5,3); one(run(2,0.24,1,5,10)); two(run(2,0.12,1,17,5,-1))
        default: break
        }
    }

    private mutating func white(_ s: FrameStyle) {
        switch s {
        case .g1: road(5); glow = 1.0; ring(5,2,0.38); one(run(2,0.36,1,5,4.6,1,2))
        case .g2: road(2); let g = 0.72 + 0.28 * sin(4 * u * .pi); glow = 0.35 + 0.6 * g; a1 = vec(0,L,L,0); b1 = vec(2,3.4,1,0.62 + 0.38 * g)
        case .g3: road(2); glow = 0.55; one(cells(40,1,0.55,6,2,3.8))
        case .g4: road(9); glow = 1.0; ring(4,1.8,0.42); ring2(15,1.8,0.42); one(run(2,0.24,1,4,3.8,1,2)); two(run(2,0.24,1,15,3.8,-1,2))
        case .g5: road(3); glow = 0.8; ring(3,1.6,0.25); draw(3,4.4)
        case .g6: road(5); glow = 0.8; ring(5,1.8,0.4); walk(38,5,5)
        case .g7: road(5); glow = 1.1; rc = 0xffeccf; gc = 0xffd9a0; ring(5,2,0.45); one(run(2,0.42,1,5,5,1,2))
        case .g8: road(5); glow = 1.1; rc = 0xd6f0ff; gc = 0x9edcff; ring(5,2,0.45); one(run(4,0.17,1,5,4.6,1,2))
        case .g9: road(10); glow = 1.0; ring(5,2,0.4); one(run(2,0.34,1,5,4.6,1,2)); two(run(2,0.14,1,18,2.8,-1,2))
        case .h1: road(5); k[2] = 1; ring(5,1.5); one(run(2,0.32,1,5,8,1,1))
        case .h2: road(4); k[2] = 1; ring(4,2); one(run(2,0.2,1,4,8))
        case .h3: road(2); k[2] = 1; one(cells(24,1,0.5,8,2,3.2))
        case .h4: road(8); k[2] = 1; ring(3,1.6); ring2(14,1.6); one(run(2,0.17,1,3,5)); two(run(2,0.17,1,14,5,-1))
        case .h5: road(4); k[0] = 2; k[2] = 1; one(cells(17,1,0.5,4,4,0)); q = vec(2,1.9,3,u * 2)
        case .h6: road(5); k[2] = 1; ring(5,1.4); walk(38,5,6)
        case .h7: road(7); k[0] = 1; c = [0xffffff,0x080a10,0xffffff,0]; one(cells(26,1,0.5,6,0,0)); q = vec(14,11,0.6,2)
        case .h8: road(6); k[2] = 1; one(run(6,1.0 / 6,1,6,6.5)); a1[1] -= 18
        case .h9: road(10); k[2] = 1; ring(4,2); one(run(2,0.22,1,4,7)); two(cells(37,1,0.5,3,17,2.6)); b2[2] = -1
        default: break
        }
    }
}

/// Draws the facecam's frame. Everything is worked out from the facecam's own box, so it follows any size.
enum LineFrames {
    static let kernel = CIKernel(source: lines + main)

    /// `box` in Core Image coordinates.
    static func draw(_ f: FacecamFrame, _ box: CGRect, radius: CGFloat, seconds: Double) -> CIImage? {
        let unit = f.unit(box.size)
        guard f.style.drawn, unit > 0, box.width > 1, box.height > 1, let kernel else { return nil }
        let hx = box.width / 2 / unit, hy = box.height / 2 / unit, r = min(radius / unit, min(hx, hy))
        let round = f.animated ? CGFloat((seconds / 6 * f.speed.times).truncatingRemainder(dividingBy: 1)) : 0.09
        let p = LinePlan(f.style, hx: hx, hy: hy, r: r, u: round, tint: f.color), room = (f.style.room + 4) * unit
        func four(_ v: [CGFloat]) -> CIVector { CIVector(x: v[0], y: v[1], z: v[2], w: v[3]) }
        func colour(_ c: UInt32) -> CIVector { CIVector(x: CGFloat(c >> 16 & 255) / 255, y: CGFloat(c >> 8 & 255) / 255, z: CGFloat(c & 255) / 255) }
        let area = box.insetBy(dx: -room, dy: -room).integral
        return kernel.apply(extent: area, roiCallback: { _, r in r }, arguments: [
            CIVector(x: box.midX, y: box.midY), CIVector(x: hx, y: hy, z: r, w: unit), CIVector(x: p.mid, y: p.glow),
            four(p.a1), four(p.b1), four(p.a2), four(p.b2), four(p.corner), four(p.r1), four(p.r2), four(p.k), four(p.q),
            colour(p.c[0]), colour(p.c[1]), colour(p.c[2]), colour(p.c[3]), colour(p.rc), colour(p.gc),
        ])?.cropped(to: area)
    }

    // An iPhone refuses a minus right before a call of one of these functions, for example -shine(x).
    private static let main = """
kernel vec4 facecamLines(vec2 mid, vec4 size, vec2 road1, vec4 a1, vec4 b1, vec4 a2, vec4 b2, vec4 cor, vec4 r1, vec4 r2, vec4 k, vec4 q, vec3 c0, vec3 c1, vec3 c2, vec3 c3, vec3 rc, vec3 gc) {
    vec2 at = destCoord();
    vec2 p = vec2(at.x - mid.x, mid.y - at.y) / size.w;
    return lineFrame(p, size.xy, vec4(size.z, size.w, road1.x, road1.y), a1, b1, a2, b2, cor, r1, r2, k, q, c0, c1, c2, c3, rc, gc);
}
"""

    /// The same text runs on Android (LineFrames.kt): change both together.
    private static let lines = """
// Where a point lies along the frame: x = how far outside the line o, y = the way travelled
// clockwise from the top left corner, z = the whole way round. h = half size, r = corner radius.
vec3 road(vec2 p, vec2 h, float r) {
    vec2 c = h - vec2(r);
    float a = c.x * 2.0;
    float b = c.y * 2.0;
    float q = r * 1.5707963;
    float all = (a + b) * 2.0 + q * 4.0;
    vec2 e = abs(p) - h;
    if (abs(p.x) > c.x && abs(p.y) > c.y) {
        vec2 v = vec2(p.x > 0.0 ? p.x - c.x : p.x + c.x, p.y > 0.0 ? p.y - c.y : p.y + c.y);
        float o = length(v) - r;
        if (p.x > 0.0 && p.y < 0.0) return vec3(o, a + r * atan(abs(v.x), abs(v.y) + 0.0001), all);
        if (p.x > 0.0) return vec3(o, a + q + b + r * atan(abs(v.y), abs(v.x) + 0.0001), all);
        if (p.y > 0.0) return vec3(o, a * 2.0 + q * 2.0 + b + r * atan(abs(v.x), abs(v.y) + 0.0001), all);
        return vec3(o, a * 2.0 + q * 3.0 + b * 2.0 + r * atan(abs(v.y), abs(v.x) + 0.0001), all);
    }
    if (e.x > e.y) {
        if (p.x > 0.0) return vec3(e.x, a + q + p.y + c.y, all);
        return vec3(e.x, a * 2.0 + q * 3.0 + b + c.y - p.y, all);
    }
    if (p.y < 0.0) return vec3(e.y, p.x + c.x, all);
    return vec3(e.y, a + q * 2.0 + b + c.x - p.x, all);
}
// The nearest moving piece: x = distance to its edge, y = which one, z = 0 at its tail to 1 at its front.
// a = start, length, step to the next one, thin tail; b = distance outside, thickness, direction.
vec3 track(float s, float o, float all, vec4 a, vec4 b) {
    float t = mod((b.z < 0.0 ? all - s : s) - a.x, all);
    float i = floor(t / a.z);
    float x = t - i * a.z;
    float f = clamp(x / max(a.y, 0.001), 0.0, 1.0);
    float ds = 0.0;
    if (x > a.y) {
        if (x - a.y < a.z - x) ds = x - a.y;
        else { ds = a.z - x; i = i + 1.0; f = 0.0; }
    }
    float w = a.w > 0.5 ? 1.5 + (b.y - 1.5) * f : b.y;
    return vec3(length(vec2(ds, o - b.x)) - w * 0.5, i, f);
}
// Four pieces that rest at the corners k.
vec3 corners(float s, float o, float all, vec4 a, vec4 b, vec4 k) {
    vec4 d = abs(mod(vec4(s) - k + vec4(all * 0.5), vec4(all)) - vec4(all * 0.5));
    float m = min(min(d.x, d.y), min(d.z, d.w));
    float i = (m == d.x || m == d.z) ? 0.0 : 1.0;
    return vec3(length(vec2(max(m - a.y, 0.0), o - b.x)) - b.y * 0.5, i, 1.0);
}
float cover(float d, float px) { return clamp(0.5 - d * px, 0.0, 1.0); }
vec4 put(vec4 under, vec3 c, float a) { return vec4(c * a, a) + under * (1.0 - a); }
vec3 pickOf(float i, float n, vec3 c0, vec3 c1, vec3 c2, vec3 c3) {
    float k = mod(i + 0.5, n);
    if (k < 1.0) return c0;
    if (k < 2.0) return c1;
    if (k < 3.0) return c2;
    return c3;
}
float shine(float d) { float e = max(d, 0.0); return 0.50 * exp(e * -0.30) + 0.26 * exp(e * -0.10); }
float diamond(float x, float y, float r) { return (abs(x) * 0.8 + abs(y) - r) * 0.78; }

// p = point from the middle (y down), h = half the facecam, both in frame units; g = corner radius,
// pixels per unit, middle of the road outside the facecam, strength of the light.
// r1, r2 = still lines: distance, thickness, strength; k = kind, number of colours, dark edge, strength.
vec4 lineFrame(vec2 p, vec2 h, vec4 g, vec4 a1, vec4 b1, vec4 a2, vec4 b2, vec4 cor, vec4 r1, vec4 r2, vec4 k, vec4 q,
               vec3 c0, vec3 c1, vec3 c2, vec3 c3, vec3 rc, vec3 gc) {
    vec3 w = road(p, h + vec2(g.z), g.x + g.z);
    float o = w.x + g.z;
    float px = g.y;
    vec4 c = vec4(0.0);
    vec3 dark = vec3(0.03, 0.04, 0.06);
    if (o < -30.0) return c;
    if (k.x > 0.5) {
        // patterns that fill a band
        float t = mod(w.y - a1.x, w.z);
        float i = floor(t / a1.z);
        float x = t - (i + 0.5) * a1.z;
        float y = o - g.z;
        if (k.x < 1.5) {
            float band = cover(abs(y) - q.x * 0.5, px);
            float z = mod(w.y - a1.x - (y / q.x + 0.5) * q.y, a1.z);
            float st = clamp(0.5 - (abs(z - a1.z * 0.25) - a1.z * 0.25) * px * 0.75, 0.0, 1.0);
            st = max(st, clamp(0.5 - (a1.z - z) * px * 0.75, 0.0, 1.0));
            c = put(c, c1, band * q.z);
            c = put(c, c0, band * st);
            c = put(c, c2, cover(abs(abs(y) - q.x * 0.5) - q.w * 0.5, px));
        } else if (k.x < 2.5) {
            float wave = sin(6.2831853 * (i / floor(w.z / a1.z + 0.5) * q.z - q.w));
            if (k.z > 0.5) wave = max(wave, 0.0);
            float z = q.x + q.y * wave;
            float d = length(vec2(x, o - b1.x)) - z;
            c = put(c, rc, cover(abs(o - r1.x) - r1.y * 0.5, px) * r1.z);
            if (k.z > 0.5) c = put(c, dark, cover(d - 1.2, px) * 0.55);
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(d, px));
        } else if (k.x < 3.5) {
            c = put(c, rc, cover(abs(y) - q.x * 0.5, px));
            float z = abs(y);
            float d = max(z - 6.5, (abs(x + z * 1.077 - 3.5) - 3.5) * 0.68);
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(d, px));
        } else if (k.x < 4.5) {
            // woven pattern: rows of teeth, and diamonds with crosses between them
            c = put(c, rc, cover(abs(y) - 12.5, px));
            float z = abs(y);
            float tooth = abs(mod(t, a1.z * 0.5) - a1.z * 0.25);
            float d = max(max(4.0 - z, z - 10.0), (tooth / (a1.z * 0.25) * 6.0 - (z - 4.0)) * 0.72);
            c = put(c, dark, cover(d, px));
            c = put(c, dark, cover(diamond(x, y, 9.0), px));
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(diamond(x, y, 7.2), px));
            c = put(c, rc, cover(diamond(x, y, 4.0), px));
            c = put(c, vec3(1.0), cover(diamond(x, y, 1.9), px));
            float v = a1.z * 0.5 - abs(x);
            float cross = min(max(v - 1.1, z - 4.5), max(v - 4.5, z - 1.1));
            c = put(c, vec3(1.0), cover(cross, px));
            c = put(c, dark, cover(abs(z - 12.0) - 1.5, px));
        } else {
            c = put(c, rc, cover(abs(y) - q.x * 0.5, px));
            vec2 e = abs(vec2(x, y)) - vec2(3.1, 2.6);
            c = put(c, c0, cover(length(max(e, vec2(0.0))) + min(max(e.x, e.y), 0.0) - 2.4, px));
            c = put(c, c0, cover(abs(o - 1.0) - 1.0, px));
        }
        return c * k.w;
    }
    float n1 = abs(o - r1.x) - r1.y * 0.5;
    float n2 = abs(o - r2.x) - r2.y * 0.5;
    if (k.z > 0.5) c = put(c, dark, max(cover(n1 - 1.2, px) * step(0.01, r1.z), cover(n2 - 1.2, px) * step(0.01, r2.z)) * 0.55);
    c = put(c, rc, max(cover(n1, px) * r1.z, cover(n2, px) * r2.z));
    vec3 m1 = cor.w > 0.0 ? corners(w.y, o, w.z, a1, b1, cor) : track(w.y, o, w.z, a1, b1);
    vec3 m2 = b2.w > 0.5 ? track(w.y, o, w.z, a2, b2) : vec3(999.0, 0.0, 0.0);
    // the tail of a soft light also fades
    float f1 = a1.w > 1.5 ? m1.z * sqrt(m1.z) : 1.0;
    float f2 = a2.w > 1.5 ? m2.z * sqrt(m2.z) : 1.0;
    if (k.z > 0.5) c = put(c, dark, max(cover(m1.x - 1.2, px) * b1.w, cover(m2.x - 1.2, px)) * 0.55);
    if (g.w > 0.0) {
        float l = (shine(m1.x) * f1 * b1.w + shine(m2.x) * f2) * g.w * (o < 0.0 ? 0.75 : 1.0);
        l = l * clamp((40.0 - abs(o - g.z)) / 14.0, 0.0, 1.0);
        c = c + vec4(gc * l, l * 0.7) * (1.0 - c.a * 0.5);
    }
    c = put(c, c3, cover(m2.x, px) * f2);
    c = put(c, pickOf(m1.y, k.y, c0, c1, c2, c3), cover(m1.x, px) * f1 * b1.w);
    return min(c, vec4(1.0)) * k.w;
}
"""
}
