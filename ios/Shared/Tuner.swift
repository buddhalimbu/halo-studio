import Foundation

/// A picture quality for sending this phone's screen. The same steps as in Sajilo Live for Android (SendTuner.kt).
enum SendLevel: String, CaseIterable, Identifiable, Codable {
    case light = "LIGHT", normal = "NORMAL", smooth = "SMOOTH", high = "HIGH", max = "MAX"
    var id: String { rawValue }
    var shortSide: Int { switch self { case .light: return 540; case .normal, .smooth: return 720; case .high, .max: return 1080 } }
    var fps: Int { self == .smooth || self == .max ? 60 : 30 }
    var bitrate: Int { switch self { case .light: return 2_500_000; case .normal: return 4_000_000; case .smooth: return 5_000_000; case .high: return 7_000_000; case .max: return 8_000_000 } }
    var label: String { "\(shortSide)p \(fps) fps" }
    /// The next lighter quality, or nil at the bottom.
    var lower: SendLevel? { switch self { case .light: return nil; case .normal: return .light; case .smooth, .high: return .normal; case .max: return .high } }

    /// A sensible start for a phone that also has to run the game. iPhones report a little less memory than they have.
    static func forPhone(memoryGb: Double) -> SendLevel { memoryGb < 2.6 ? .light : memoryGb < 5.2 ? .normal : .high }
    static var automatic: SendLevel { forPhone(memoryGb: Double(ProcessInfo.processInfo.physicalMemory) / 1_073_741_824) }
}

/// Lowers the sending quality when the phone is hot or the Wi-Fi can't keep up, and brings it back later. Fed once a second.
struct SendTuner {
    let start: SendLevel
    private(set) var level: SendLevel
    private(set) var share = 1.0
    /// Why the quality is lower than chosen; empty when it isn't.
    private(set) var reason = ""
    private var slow = 0, good = 0, sinceHeat = 20, sinceRaise = 1000, raiseAfter = 60
    var bitrate: Int { Int(Double(level.bitrate) * share) }
    private static let wifi = "the Wi-Fi is slow"

    init(_ s: SendLevel) { start = s; level = s }

    /// `late`: 0 = the network takes everything at once, 1 = it is completely behind. True when something changed.
    mutating func second(late: Double, hot: Bool) -> Bool {
        sinceHeat += 1; sinceRaise += 1
        good = !hot && late < 0.2 ? good + 1 : 0
        slow = late > 0.5 ? slow + 1 : 0
        if hot, sinceHeat >= 20, level.lower != nil { sinceHeat = 0; return down("the phone is hot") }
        if slow >= 2 {
            slow = 0
            if share > 0.55 { share *= 0.7; reason = Self.wifi; return true }
            return down(Self.wifi)
        }
        if share < 1, good >= 10 { good = 0; share = min(1, share * 1.25); if share == 1, level == start { reason = "" }; return true }
        if level != start, share == 1, good >= raiseAfter {
            good = 0; sinceRaise = 0
            var up = start
            while let l = up.lower, l != level { up = l }
            level = up
            if level == start { reason = "" }
            return true
        }
        return false
    }

    private mutating func down(_ why: String) -> Bool {
        guard let l = level.lower else { return false }
        // It went wrong soon after going up: wait longer before trying that again.
        if sinceRaise < 40 { raiseAfter = min(600, raiseAfter * 2) }
        level = l; share = 1; good = 0; reason = why
        return true
    }

    /// The same checks as SendTunerTest.kt; run by the cloud check. Returns what failed.
    static func selfTest() -> [String] {
        var bad: [String] = []
        func check(_ ok: Bool, _ what: String) { if !ok { bad.append(what) } }
        func run(_ t: inout SendTuner, _ n: Int, _ late: Double, hot: Bool = false) -> Int { (0..<n).filter { _ in t.second(late: late, hot: hot) }.count }
        var t = SendTuner(.high)
        check(run(&t, 600, 0) == 0 && t.level == .high && t.reason.isEmpty, "still when all is well")
        _ = run(&t, 2, 1); check(t.level == .high && t.bitrate < SendLevel.high.bitrate, "bitrate first")
        _ = run(&t, 6, 1); check(t.level == .normal && t.reason == wifi, "then size")
        _ = run(&t, 60, 1); check(t.level == .light && t.bitrate > 900_000, "down to light")
        _ = run(&t, 400, 0); check(t.level == .high && t.bitrate == SendLevel.high.bitrate && t.reason.isEmpty, "comes back")
        t = SendTuner(.max)
        _ = run(&t, 5, 0, hot: true); check(t.level == .high, "heat, one step")
        _ = run(&t, 20, 0, hot: true); check(t.level == .normal, "heat, two steps")
        _ = run(&t, 100, 0, hot: true); check(t.level == .light && t.reason == "the phone is hot", "heat, light")
        t = SendTuner(.normal)
        _ = run(&t, 1, 0, hot: true); _ = run(&t, 60, 0); check(t.level == .normal, "back after heat")
        _ = run(&t, 1, 0, hot: true); _ = run(&t, 70, 0); check(t.level == .light, "waits longer")
        _ = run(&t, 60, 0); check(t.level == .normal, "back after the longer wait")
        check(forPhone(1.9) == .light && forPhone(3.7) == .normal && forPhone(5.5) == .high, "start by phone")
        return bad
    }
    private static func forPhone(_ g: Double) -> SendLevel { SendLevel.forPhone(memoryGb: g) }
}
