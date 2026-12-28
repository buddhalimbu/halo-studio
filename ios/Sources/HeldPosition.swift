import AVFoundation

/// Which way up the phone is held. A new way counts only when it is clear and stays for a moment, so the picture doesn't jump around;
/// a phone that lies flat changes nothing.
struct HeldPosition {
    private(set) var now: AVCaptureVideoOrientation?
    private var next: AVCaptureVideoOrientation?, seen = 0

    /// One reading of gravity, five times a second. Returns the new position once it has changed.
    mutating func see(_ x: Double, _ y: Double, _ z: Double) -> AVCaptureVideoOrientation? {
        let side = max(abs(x), abs(y)), all = (x * x + y * y + z * z).squareRoot()
        // Lying flat, or in between two positions.
        guard all > 0.5, side > 0.5, side > 1.7 * min(abs(x), abs(y)) else { next = nil; return nil }
        let w: AVCaptureVideoOrientation = abs(x) > abs(y) ? (x > 0 ? .landscapeLeft : .landscapeRight) : (y < 0 ? .portrait : .portraitUpsideDown)
        if w == now { next = nil; return nil }
        if w == next { seen += 1 } else { next = w; seen = 1 }
        guard now == nil || seen >= 3 else { return nil }
        now = w; next = nil
        return w
    }

    /// Empty = all fine.
    static func selfTest() -> [String] {
        var bad: [String] = [], p = HeldPosition()
        func check(_ n: String, _ ok: Bool) { if !ok { bad.append(n) } }
        check("first", p.see(0, -1, 0) == .portrait)
        check("same", p.see(0.1, -0.98, 0) == nil)
        check("too short", p.see(-1, 0, 0) == nil && p.see(0, -1, 0) == nil && p.see(-1, 0, 0) == nil && p.see(-1, 0, 0) == nil)
        check("sideways", p.see(-1, 0, 0) == .landscapeRight)
        for _ in 0..<9 { check("flat", p.see(0.05, 0.1, -1) == nil) }
        for _ in 0..<2 { _ = p.see(1, 0, 0) }
        check("other side", p.see(1, 0, 0) == .landscapeLeft && p.now == .landscapeLeft)
        return bad
    }
}
