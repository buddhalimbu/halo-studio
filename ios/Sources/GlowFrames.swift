import CoreImage
import UIKit

/// The frames with racing lights, and Nepal Pride and Jade Dragon on top of them, the same as GlowFrames.kt in the
/// Android app. Everything is worked out from the facecam's own box, so it follows any size. Used from one queue only.
final class GlowFrames {
    static let race = CIKernel(source: raceSource)
    static let coil = CIKernel(source: coilSource)
    static let moving = CIKernel(source: movingSource)
    static var ready: Bool { race != nil && coil != nil && moving != nil }

    private var art: [String: CIImage] = [:]

    /// `box` in Core Image coordinates. `shape` 0...3 = which corners are cut; `light` leaves out the dots and flying sparks.
    func draw(_ f: FacecamFrame, _ box: CGRect, radius: CGFloat, shape: Int, seconds: Double, light: Bool) -> CIImage? {
        // The hour divides evenly into every movement, so nothing jumps when it starts again.
        let t = f.animated ? CGFloat(seconds.truncatingRemainder(dividingBy: 3600)) : 1.4
        let u = max(0.05, f.unit(box.size)), r = min(radius, min(box.width, box.height) / 2)
        switch f.style {
        case .nepal: return stacked([lights(box, r, 0, u, 0, 0xFFFF1432, 0xFF1E4BFF, false, f.dots && !light, t)] + nepal(box, u, t))
        case .dragon: return stacked([lights(box, r, 0, u, 0, 0xFF12E08A, 0xFF0FB4A0, false, false, t)] + dragon(box, r, u, t))
        default: return lights(box, r, shape, u, f.style == .energy ? 1 : 0, f.color, f.color2, f.rainbow, f.dots && !light, t)
        }
    }

    private func stacked(_ i: [CIImage?]) -> CIImage? {
        i.compactMap { $0 }.reduce(nil as CIImage?) { below, one in below.map { one.composited(over: $0) } ?? one }
    }

    private func colour(_ c: UInt32) -> CIVector { CIVector(x: CGFloat(c >> 16 & 255) / 255, y: CGFloat(c >> 8 & 255) / 255, z: CGFloat(c & 255) / 255) }

    private func lights(_ box: CGRect, _ r: CGFloat, _ shape: Int, _ u: CGFloat, _ style: CGFloat, _ one: UInt32, _ two: UInt32, _ rainbow: Bool, _ more: Bool, _ t: CGFloat) -> CIImage? {
        Self.race?.apply(extent: box.insetBy(dx: -70 * u, dy: -70 * u).integral, roiCallback: { _, r in r }, arguments: [
            CIVector(x: box.midX, y: box.midY), CIVector(x: box.width / 2, y: box.height / 2),
            CIVector(x: r, y: CGFloat(shape), z: FacecamFrame.cutSize(box.size), w: u), CIVector(x: style, y: rainbow ? 1 : 0, z: t, w: more ? 1 : 0),
            colour(one), colour(two),
        ])
    }

    // MARK: Pictures

    /// The artwork, made about as large as it is needed so that it stays smooth: `units` is its size, one unit about `u` pixels.
    private func picture(_ name: String, _ units: CGSize, _ u: CGFloat) -> CIImage? {
        let step = max(0.25, pow(1.12, ceil(log(Double(u)) / log(1.12)))), size = CGSize(width: max(2, (units.width * step).rounded()), height: max(2, (units.height * step).rounded()))
        let key = "\(name) \(size)"
        if let i = art[key] { return i }
        guard let file = Bundle.main.url(forResource: name, withExtension: "png") ?? Bundle.main.url(forResource: name, withExtension: "png", subdirectory: "Frames"),
              let i = UIImage(contentsOfFile: file.path) else { return nil }
        let made = Paint.image(size) { c in c.interpolationQuality = .high; i.draw(in: CGRect(origin: .zero, size: size)) }
        if art.count > 40 { art = [:] }
        art[key] = made
        return made
    }

    /// One picture turned clockwise by `turn` about `at`. `edges` = left, top, right, bottom from there, in units; the flips mirror it about that point.
    private func place(_ name: String, _ at: CGPoint, _ turn: CGFloat, _ u: CGFloat, _ edges: (CGFloat, CGFloat, CGFloat, CGFloat), flipX: Bool = false, flipY: Bool = false, move: CIVector? = nil) -> CIImage? {
        let units = CGSize(width: edges.2 - edges.0, height: edges.3 - edges.1)
        guard var i = picture(name, units, u) else { return nil }
        let e = i.extent
        if let move, let k = Self.moving {
            let area = e.insetBy(dx: 0, dy: -(e.height * 0.1).rounded(.up))
            i = k.apply(extent: area, roiCallback: { _, _ in e }, arguments: [i, CIVector(x: e.width, y: e.height), move])?.cropped(to: area) ?? i
        }
        var t = CGAffineTransform(scaleX: units.width / e.width, y: units.height / e.height)
        t = t.concatenating(CGAffineTransform(translationX: edges.0, y: -edges.3))
        t = t.concatenating(CGAffineTransform(scaleX: flipX ? -u : u, y: flipY ? -u : u))
        t = t.concatenating(CGAffineTransform(rotationAngle: -turn))
        return i.transformed(by: t.concatenating(CGAffineTransform(translationX: at.x, y: at.y)))
    }

    private func nepal(_ box: CGRect, _ u: CGFloat, _ t: CGFloat) -> [CIImage?] {
        let tau = 2 * CGFloat.pi
        var o: [CIImage?] = []
        for side in [CGFloat(-1), 1] {
            let left = side < 0, pole = (left ? box.minX : box.maxX) + side * 14 * u
            let phase: CGFloat = (tau * t / 2).truncatingRemainder(dividingBy: tau), shine: CGFloat = (t / 3).truncatingRemainder(dividingBy: 1) * 2.4 - 0.7
            o.append(place("flag", CGPoint(x: pole + side * 3 * u, y: box.maxY + 40 * u), 0, u, (0, 0, 78, 94), flipX: left, move: CIVector(x: 0.07, y: phase, z: -9)))
            o.append(place("pole", CGPoint(x: pole, y: box.maxY - 138 * u), 0, u, (-20, -212, 20, 22)))
            let turn: CGFloat = side * (0.17 + 0.025 * sin(tau * t / 3))
            o.append(place("khukuri", CGPoint(x: box.midX + side * 62 * u, y: box.minY - 25 * u), turn, u * 1.02, (-80, -36, 196, 72), flipX: left, flipY: true, move: CIVector(x: 0, y: 0, z: shine)))
        }
        o.append(place("badge", CGPoint(x: box.midX, y: box.minY - 16 * u), 0, u * (1 + 0.03 * sin(tau * t / 2)), (-50, -50, 50, 50)))
        return o
    }

    private func dragon(_ box: CGRect, _ radius: CGFloat, _ u: CGFloat, _ t: CGFloat) -> [CIImage?] {
        let hx = box.width / 2 + 10 * u, hy = box.height / 2 + 10 * u, r = min(max(radius + 10 * u, 46 * u), min(hx, hy))
        let straight: CGFloat = 4 * (hx - r + hy - r), whole: CGFloat = (straight + 2 * CGFloat.pi * r) / u
        let head: CGFloat = (t / 12).truncatingRemainder(dividingBy: 1), tau = 2 * CGFloat.pi
        var o: [CIImage?] = []
        if let k = Self.coil, let one = picture("dragon_skin", CGSize(width: 40, height: 52), u) {
            // Two pieces side by side, so the join between them is never at the picture's edge.
            let e = one.extent, two = one.composited(over: one.transformed(by: CGAffineTransform(translationX: e.width, y: 0))), all = CGRect(x: 0, y: 0, width: e.width * 2, height: e.height)
            o.append(k.apply(extent: box.insetBy(dx: -60 * u, dy: -60 * u).integral, roiCallback: { _, _ in all }, arguments: [
                two, CIVector(x: e.width, y: e.height), CIVector(x: box.midX, y: box.midY), CIVector(x: hx, y: hy), CIVector(x: r, y: u, z: head, w: t),
            ]))
        }
        /// The place on the outline and the way it runs there, both measured downwards.
        func spot(_ s: CGFloat) -> (CGPoint, CGFloat) {
            let a = Self.onOutline(s - 9 / whole, hx, hy, r), b = Self.onOutline(s + 9 / whole, hx, hy, r), m = Self.onOutline(s, hx, hy, r)
            return (m, atan2(b.y - a.y, b.x - a.x))
        }
        func up(_ p: CGPoint) -> CGPoint { CGPoint(x: box.midX + p.x, y: box.midY - p.y) }
        let tail = spot(head - 0.835 + 1), pearl = spot(head + min(0.105, 128 / whole)), front = spot(head)
        o.append(place("dragon_tail", up(tail.0), tail.1 + .pi, u, (-12, -24, 50, 24)))
        o.append(place("dragon_pearl", up(pearl.0), pearl.1, u * (1 + 0.06 * sin(t * tau)), (-30, -44, 30, 26)))
        let turn: CGFloat = front.1 - 0.06 + 0.05 * sin(tau * t / 1.5), c = cos(turn), s = sin(turn)
        let mouth = CGPoint(x: front.0.x + (7 * c + 3 * s) * u, y: front.0.y + (7 * s - 3 * c) * u)
        o.append(place("dragon_head", up(mouth), turn, u * 1.18, (-62, -62, 110, 44)))
        return o
    }

    /// The place `s` (0...1, clockwise from the middle of the top edge) on a rounded box, from its centre, measured downwards.
    static func onOutline(_ s: CGFloat, _ hx: CGFloat, _ hy: CGFloat, _ r: CGFloat) -> CGPoint {
        let sx = hx - r, sy = hy - r, arc = r * CGFloat.pi / 2, quarter = sx + arc + sy
        var d = (s - s.rounded(.down)) * 4 * quarter
        let q = min(Int(d / quarter), 3)
        d -= CGFloat(q) * quarter
        let t = q % 2 == 0 ? d : quarter - d        // from the middle of the top or bottom edge
        var x = hx, y = sy - (t - sx - arc)
        if t < sx { x = t; y = hy } else if t < sx + arc, r > 0 { let a = (t - sx) / r; x = sx + r * sin(a); y = sy + r * cos(a) }
        return CGPoint(x: q < 2 ? x : -x, y: q == 0 || q == 3 ? -y : y)
    }

    /// The facecam's outline with cut corners, for the picture's own mask; the same as `outline` in the shader.
    static func path(_ b: CGRect, _ cut: Int, _ c: CGFloat) -> UIBezierPath {
        let hx = b.width / 2, hy = b.height / 2, n = c * 0.4
        var q: [CGPoint] = [CGPoint(x: hx - c, y: hy), CGPoint(x: hx, y: hy - c)]       // the corner with x and y both positive
        if cut == 2 {
            q.insert(contentsOf: [CGPoint(x: hx * 0.34 - n, y: hy - n), CGPoint(x: hx * 0.34, y: hy)], at: 0)
            q += [CGPoint(x: hx, y: hy * 0.30), CGPoint(x: hx - n, y: hy * 0.30 - n)]
        }
        let plain = [CGPoint(x: hx, y: hy)], back = Array(q.reversed())
        var all = q                                                                        // bottom right, going up
        all += (cut == 3 ? plain : back).map { CGPoint(x: $0.x, y: -$0.y) }
        all += q.map { CGPoint(x: -$0.x, y: -$0.y) }
        all += (cut == 3 ? plain : back).map { CGPoint(x: -$0.x, y: $0.y) }
        let p = UIBezierPath()
        for (i, a) in all.enumerated() { let m = CGPoint(x: b.midX + a.x, y: b.midY + a.y); if i == 0 { p.move(to: m) } else { p.addLine(to: m) } }
        p.close()
        return p
    }

    // MARK: Shaders, the same formulas as in the Android app

    private static let edge = """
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

"""

    private static let raceSource = edge + """
// distance to the facecam's outline: 0 its own shape, 1 cut corners, 2 gaming, 3 two cut corners
float outline(vec2 p, vec2 h, float r, float kind, float cut) {
    if (kind < 0.5) return edge(p, h, r);
    vec2 a = abs(p);
    vec2 q = a - h;
    float n = cut * 0.4;
    if (kind > 1.5 && kind < 2.5) {
        // the step gets softer away from the line, so the light around it has no hard edge
        float far = max(max(q.x, q.y), 0.0) + max(-max(q.x, q.y) - n, 0.0);
        q.y += n * clamp((h.x * 0.34 - a.x + far * 0.5) / (n + far), 0.0, 1.0);
        q.x += n * clamp((h.y * 0.30 - a.y + far * 0.5) / (n + far), 0.0, 1.0);
    }
    float c = (kind > 2.5 && p.x * p.y < 0.0) ? 0.0 : cut;
    return max(max(q.x, q.y), (q.x + q.y + c) * 0.70710678);
}
float rnd(vec2 p) {
    vec3 q = fract(vec3(p.x, p.y, p.x) * 0.1031);
    q += vec3(dot(q, q.yzx + vec3(33.33)));
    return fract((q.x + q.y) * q.z);
}
vec2 rnd2(vec2 p) {
    vec3 q = fract(vec3(p.x, p.y, p.x) * vec3(0.1031, 0.1030, 0.0973));
    q += vec3(dot(q, q.yzx + vec3(33.33)));
    return fract((q.xx + q.yz) * q.zy);
}
float bump(vec2 p) {
    vec2 i = floor(p);
    vec2 f = p - i;
    vec2 u = f * f * (vec2(3.0) - 2.0 * f);
    float a = dot(rnd2(i) - vec2(0.5), f);
    float b = dot(rnd2(i + vec2(1.0, 0.0)) - vec2(0.5), f - vec2(1.0, 0.0));
    float c = dot(rnd2(i + vec2(0.0, 1.0)) - vec2(0.5), f - vec2(0.0, 1.0));
    float d = dot(rnd2(i + vec2(1.0, 1.0)) - vec2(0.5), f - vec2(1.0, 1.0));
    return 2.0 * mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}
vec3 hue(float t) {
    vec3 k = abs(fract(vec3(t) + vec3(0.0, 0.6666667, 0.3333333)) * 6.0 - vec3(3.0)) - vec3(1.0);
    k = clamp(k, 0.0, 1.0);
    return k * k * (vec3(3.0) - 2.0 * k);
}
float part(vec2 p, vec2 a, vec2 b) {
    vec2 e = b - a;
    vec2 v = p - a;
    vec2 q = v - e * clamp(dot(v, e) / max(dot(e, e), 0.0001), 0.0, 1.0);
    return dot(q, q);
}
// one moving dot of the net per cell; z = how bright it is
vec3 dotAt(vec2 c, float time) {
    vec2 r = rnd2(c + vec2(7.0, 3.0));
    float w = 0.10471976 * time;
    vec2 o = vec2(sin(w * floor(4.0 + r.x * 6.0) + r.y * 6.28), cos(w * floor(4.0 + r.y * 6.0) + r.x * 6.28));
    return vec3(c + vec2(0.5) + (r - vec2(0.5)) * 0.7 + o * 0.22, step(0.22, rnd(c)) * (0.7 + 0.3 * sin(w * 12.0 + r.x * 50.0)));
}
float joined(vec2 p, vec3 a, vec3 b, float th) {
    float far = distance(a.xy, b.xy);
    return a.z * b.z * (1.0 - smoothstep(0.7, 1.55, far)) * exp(part(p, a.xy, b.xy) / th * -1.0);   // an iPhone refuses a minus right before one of our own functions
}
// Two lights race round the outline. style 0 = neon with a net of dots, 1 = electric energy.
// u = one drawing unit in pixels, more = the dots or the far sparks
vec4 race(vec2 p, vec2 h, float r, float kind, float cut, float u, float style, vec3 one, vec3 two, float rainbow, float time, float more) {
    float d = outline(p, h, r, kind, cut) / u;
    float line = max(u, 1.05) / u;
    if (d > 70.0) return vec4(0.0);
    vec2 on = p / max(max(abs(p.x) / h.x, abs(p.y) / h.y), 0.001);
    vec2 al = along(on, h, r);
    float s = p.x > 0.0 ? (p.y < 0.0 ? al.x : 2.0 * al.y - al.x) : (p.y > 0.0 ? 2.0 * al.y + al.x : 4.0 * al.y - al.x);
    s /= 4.0 * al.y;
    float lap = time / (style < 0.5 ? 6.0 : 12.0);
    float q = fract(s - lap) * 2.0;
    float f = fract(q);
    vec3 col = q < 1.0 ? one : two;
    vec3 before = q < 1.0 ? two : one;
    if (rainbow > 0.5) { col = hue(s + 2.0 * lap); before = col; }
    float head = style < 0.5 ? 1.6 : 1.4;
    float b = style < 0.5 ? 0.1 + 1.15 * pow(f, 1.35) + 0.35 * pow(f, 14.0) : 0.2 + 0.55 * f * sqrt(f) + 0.65 * pow(f, 9.0);
    // the soft light runs a little past the head of each trail
    vec3 light = col * b * (1.0 - 0.5 * smoothstep(0.92, 1.0, f)) + before * (head * 0.5 * (1.0 - smoothstep(0.0, 0.08, f)) + (style < 0.5 ? 0.1 : 0.2) * smoothstep(0.92, 1.0, f));
    float sharp = b * clamp((1.0 - f) * 60.0, 0.0, 1.0);
    float soft = 0.50 / (1.0 + d * d / 260.0) + 0.60 * exp(-d * d / 2600.0);
    soft *= 1.0 - smoothstep(26.0, 68.0, d);
    vec3 sum = light * (soft * (d < 0.0 ? 0.62 * (0.45 + 0.55 * exp(d * 0.03)) : 1.0));
    float hot = 0.0;
    if (style < 0.5) {
        float l = max(abs(d) - (0.35 + 1.05 * min(b, 1.0)), 0.0) / line;
        float core = sharp * (2.4 * exp(-l * l * 1.7) + exp(-l * 0.42) + 0.35 * exp(-l * 0.12)) + 0.32 * exp(-l * l * 3.0);
        core *= step(abs(d), 45.0);
        sum += col * core;
        hot = clamp((core - 1.1) * 0.42, 0.0, 0.8);
        if (more > 0.5 && d > 3.0) {
            vec2 g = p / (u * 25.0) + vec2(0.37, 0.21);
            vec2 c = floor(g);
            float th = 0.0011 * line * line;
            vec3 m = dotAt(c, time);
            vec3 e = dotAt(c + vec2(1.0, 0.0), time);
            vec3 w = dotAt(c - vec2(1.0, 0.0), time);
            vec3 n = dotAt(c - vec2(0.0, 1.0), time);
            vec3 v = dotAt(c + vec2(0.0, 1.0), time);
            float net = 0.0;
            net += exp(-dot(g - m.xy, g - m.xy) / (th * 4.0)) * m.z * 1.7;
            net += exp(-dot(g - e.xy, g - e.xy) / (th * 4.0)) * e.z * 1.7 + exp(-dot(g - w.xy, g - w.xy) / (th * 4.0)) * w.z * 1.7;
            net += exp(-dot(g - n.xy, g - n.xy) / (th * 4.0)) * n.z * 1.7 + exp(-dot(g - v.xy, g - v.xy) / (th * 4.0)) * v.z * 1.7;
            float lines = joined(g, m, e, th) + joined(g, m, w, th) + joined(g, m, n, th) + joined(g, m, v, th);
            for (int i = 0; i < 4; i++) {
                vec2 k = vec2(i < 2 ? -1.0 : 1.0, (i == 0 || i == 2) ? -1.0 : 1.0);
                vec3 o = dotAt(c + k, time);
                lines += joined(g, m, o, th) + joined(g, i < 2 ? w : e, (i == 0 || i == 2) ? n : v, th);
                net += exp(-dot(g - o.xy, g - o.xy) / (th * 4.0)) * o.z * 1.7;
            }
            net = min(net + lines * 0.8, 1.4) * smoothstep(3.0, 9.0, d) * (1.0 - smoothstep(38.0, 66.0, d));
            sum += (col * 0.30 + light * 1.3) * net;
        }
    } else {
        float gap = 8.0;
        float l1 = max(abs(d) - 0.55, 0.0) / line;
        float l2 = max(abs(d + gap) - 0.8, 0.0) / line;
        float core = 1.5 * exp(-l1 * l1 * 2.2) + 2.1 * exp(-l2 * l2 * 1.6) + 0.55 * exp(-l1 * 0.32) + 0.6 * exp(-l2 * 0.32);
        float wisp = 0.0;
        if (d > -26.0 && d < 60.0) {
            vec2 g = p / u * 0.05;
            float t = time * 0.55;
            float w1 = bump(g + vec2(t, -t * 0.7)) + 0.5 * bump(g * 2.0 - vec2(t * 1.3, t));
            float w2 = bump(g + vec2(40.0 - t * 0.8, 5.0 + t)) + 0.5 * bump(g * 2.0 + vec2(11.0 + t, t * 1.4));
            float busy = clamp(0.45 + 1.5 * bump(g * 0.5 + vec2(90.0 + t * 0.4, 3.0 - t * 0.3)), 0.0, 1.0);
            busy *= busy;
            float e1 = abs(d + gap * 0.5 - 15.0 * w1 * (1.0 + busy)) / line;
            float e2 = abs(d + gap * 0.5 - 15.0 * w2 * (1.0 + busy)) / line;
            float e3 = abs(d - 2.0 - 20.0 * (w1 - w2)) / line;
            vec3 t3 = vec3(1.0) / (vec3(1.0) + vec3(e1, e2, e3) * 1.15);
            core += dot(t3 * t3, vec3(1.25, 1.25, 1.7)) * (0.18 + 1.7 * busy);
            if (more > 0.5 && d > -14.0) {
                vec2 k = g * 0.8 + vec2(w1, w2) * 0.45;
                float a1 = max(1.0 - abs(bump(k + vec2(3.0, t * 0.5)) + 0.4 * bump(k * 2.0 + vec2(t, 9.0))) * 2.3, 0.0);
                float a2 = max(1.0 - abs(bump(k * 1.7 + vec2(31.0 - t * 0.6, 2.0))) * 2.6, 0.0);
                a1 *= a1; a1 *= a1; a1 = a1 * a1 * a1;
                a2 *= a2; a2 *= a2; a2 = a2 * a2 * a2;
                float dd = d + 5.0;
                float fall = exp(-(dd < 0.0 ? -dd * 2.4 : dd) / (4.5 + 11.0 * busy)) * (1.0 - smoothstep(38.0, 58.0, d));
                float mist = max(0.45 + 0.8 * w2, 0.0);
                wisp = fall * ((2.3 * a1 + 1.1 * a2) * (0.15 + 1.5 * busy) + 0.5 * mist * mist);
            }
        }
        core *= sharp * (d < -gap ? exp((d + gap) * 0.17) : 1.0) * step(d, 60.0);
        sum += col * core + light * (wisp * 2.0);
        hot = clamp((core - 0.95) * 0.5, 0.0, 1.0) + clamp(wisp * max(light.r, max(light.g, light.b)) * 1.5 - 0.8, 0.0, 1.0) * 0.45;
    }
    vec3 v = vec3(1.0) - exp((sum + vec3(hot)) * -1.25);
    return vec4(v, max(v.r, max(v.g, v.b)));
}
kernel vec4 facecamRace(vec2 mid, vec2 h, vec4 k, vec4 m, vec3 one, vec3 two) {
    vec2 at = destCoord();
    return race(vec2(at.x - mid.x, mid.y - at.y), h, k.x, k.y, k.z, k.w, m.x, one, two, m.y, m.z, m.w);
}
"""

    private static let coilSource = edge + """
// The dragon's body lies on the outline: which spot of its skin (40 x 52 units) is at p.
// x, y = place in the skin picture 0..1, z = 1 on the body, w = the glow around it
vec4 coil(vec2 p, vec2 h, float r, float u, float headAt, float time) {
    float d = edge(p, h, r) / u;
    vec2 on = p / max(max(abs(p.x) / h.x, abs(p.y) / h.y), 0.001);
    vec2 al = along(on, h, r);
    float s = p.x > 0.0 ? (p.y < 0.0 ? al.x : 2.0 * al.y - al.x) : (p.y > 0.0 ? 2.0 * al.y + al.x : 4.0 * al.y - al.x);
    float whole = 4.0 * al.y / u;
    float back = fract(headAt - s / (4.0 * al.y)) * whole;
    float body = whole * 0.835;
    float k = 1.0 - back / body;
    float wide = k < 0.04 ? 2.0 + k * 120.0 : k < 0.25 ? 6.8 + (k - 0.04) * 36.0 : 14.4 + sin(k * 30.0) * 0.8;
    float v = (d - sin(k * 6.2831853 * floor(body / 146.0 + 0.5) + time * 2.0943951) * 6.5 * (1.0 - max(0.0, (k - 0.93) / 0.07))) * 14.4 / wide;
    float live = step(0.0, k);
    float l = max(abs(v) - 13.0, 0.0);
    return vec4(fract(-back / 40.0), clamp((34.0 - v) / 52.0, 0.0, 1.0), live * step(-17.0, v) * step(v, 33.5), live * exp(-l * 0.09) * 0.55 * (1.0 - smoothstep(20.0, 45.0, l)));
}
kernel vec4 facecamCoil(sampler skin, vec2 tile, vec2 mid, vec2 h, vec4 k) {
    vec2 at = destCoord();
    vec4 c = coil(vec2(at.x - mid.x, mid.y - at.y), h, k.x, k.y, k.z, k.w);
    vec4 s = sample(skin, samplerTransform(skin, vec2((c.x + 0.5) * tile.x, (1.0 - c.y) * tile.y))) * c.z;
    vec2 out1 = abs(at - mid) - h;                       // all gone before the picture ends
    vec4 glow = vec4(0.0, 0.85, 0.53, 1.0) * (c.w * (1.0 - smoothstep(30.0, 47.0, max(out1.x, out1.y) / k.y)));
    return s + glow * (1.0 - s.a);
}
"""

    private static let movingSource = """
kernel vec4 movingPicture(sampler src, vec2 size, vec4 move) {
    vec2 at = destCoord();
    vec2 k = vec2(at.x / size.x, 1.0 - at.y / size.y);
    float w = k.x * 6.2 - move.y;
    k.y -= sin(w) * k.x * move.x;
    vec4 c = sample(src, samplerTransform(src, vec2(k.x, 1.0 - clamp(k.y, 0.0, 1.0)) * size)) * step(abs(k.y - 0.5), 0.5) * step(abs(k.x - 0.5), 0.5);
    float shade = move.x > 0.0 ? 1.0 + 0.28 * cos(w) * k.x : 1.0;
    float s = (k.x + k.y * 0.18 - move.z) * 13.0;
    vec3 rgb = min(c.rgb * shade + vec3(0.75 * exp(-s * s) * c.a), vec3(c.a));
    return vec4(rgb, c.a);
}
"""
}
