import CoreGraphics
import Foundation
import SwiftUI

/// The ways the facecam can be big for a while.
enum FullStyle: String, CaseIterable, Identifiable {
    case screen = "Full screen", framed = "Big with frame", side = "Side by side"
    var id: String { rawValue }
}

/// The facecam's shape while it is big; auto = the app picks it.
enum FaceFormat: String, CaseIterable, Identifiable {
    case auto = "Auto", w16x9 = "16:9", w3x2 = "3:2", w4x3 = "4:3", square = "1:1", t3x4 = "3:4", t2x3 = "2:3", t9x16 = "9:16"
    var id: String { rawValue }
    var aspect: CGFloat? {
        switch self {
        case .auto: return nil
        case .w16x9: return 16 / 9
        case .w3x2: return 1.5
        case .w4x3: return 4 / 3
        case .square: return 1
        case .t3x4: return 0.75
        case .t2x3: return 2 / 3
        case .t9x16: return 9 / 16
        }
    }
}

/// What the banner does while the facecam is big.
enum BannerMove: String, CaseIterable, Identifiable {
    case top = "Stay on top", wipe = "Light wipe", slide = "Slide", fade = "Fade", flip = "Flip", side = "Side slide"
    var id: String { rawValue }
}

/// The banner on its way: `v` 0 = hidden, 1 = in its place. `leaving` = the facecam is getting big.
struct Bar { var move: BannerMove, v: CGFloat, leaving: Bool, bounce: Bool }

/// `fill` 1 = no gaps, 0 = the whole picture. `move` -1...1: which part shows when the top and bottom are cut.
struct FullLook: Equatable { var format = FaceFormat.auto, fill: CGFloat = 1, move: CGFloat = 0 }

/// The facecam big for a while. This only works out what to draw: the user's own layout goes in,
/// is never changed or saved, and is exactly what is drawn again afterwards.
/// The Android app has the same in FullFace.kt: change both together.
enum FullFace {
    static let move = 0.7
    /// Seconds a full facecam can last.
    static let seconds = 5...300

    /// `soft` 0...1: how blurred and dark the layers in `softIds` are.
    struct View { var scene: StudioScene; var soft: CGFloat = 0; var softIds: Set<String> = []; var bar: Bar? }

    /// `m` 0 = the user's layout, 1 = full. `banner` = the banner stays on top.
    /// `camAspect` and `canvas` = width / height of the upright facecam picture and of the stream.
    /// `fades` = a banner that goes fades with the facecam; else `bar` moves it.
    /// `wide` = the camera gives 4:3; `s` has been through `normal` then.
    static func view(_ s: StudioScene, _ style: FullStyle, _ m: CGFloat, banner: Bool, camAspect: CGFloat, canvas: CGFloat, look: FullLook = FullLook(), wide: Bool = false, fades: Bool = true) -> View {
        guard m > 0, let at = s.layers.firstIndex(where: { $0.source == SourceID.facecam }) else { return View(scene: s) }
        let cam = s.layers[at], t = min(1, m)
        let bar = s.layers.first { $0.source == SourceID.banner && $0.visible && $0.opacity > 0 }
        let game = s.layers.first { $0.source == SourceID.game && $0.visible && $0.opacity > 0 }
        let a = camAspect > 0 ? camAspect : 16 / 9
        let room = free(banner ? bar?.box : nil)

        let natural: CGFloat = wide ? (a >= 1 ? 16 / 9 : 9 / 16) : a
        let target: NRect
        switch style {
        case .screen: target = .full
        case .framed: target = centred(room, look.format.aspect ?? min(1.7, max(0.8, natural)), canvas, 0.86, 0.9)
        case .side: target = centred(half(room, canvas, true), look.format.aspect ?? min(1.45, max(0.8, natural)), canvas, 0.93, 0.9)
        }
        // The picture's own shape goes over into the box's as "fill" goes up; at 1 nothing of the box stays empty.
        let box = target.width * canvas / target.height, own = look.format.aspect ?? a, g = min(1, max(0, look.fill))
        let shown = own < box ? own + (box - own) * g : 1 / (1 / own + (1 / box - 1 / own) * g)
        let fill: CGFloat = abs(shown / box - 1) < 0.01 ? 1 : 0
        let side = min(cam.box.width * canvas, cam.box.height) / min(1, canvas) * 1080   // the box's short side, as corner radii are measured
        let round = cam.shape == .rectangle ? 0 : cam.shape == .circle ? side / 2 : min(cam.cornerRadius, side / 2)
        let wantRound: CGFloat = style == .screen ? 0 : 40
        var big = cam
        big.box = mix(cam.box, target, t)
        big.opacity = mix(cam.opacity, 1, t)
        big.crop = mix(cam.crop, part(shown, a, look.move), t)
        big.zoom = mix(cam.zoom, 1, t)
        big.fit = .fit; big.blurBars = true
        big.fillAmount = mix(cam.fit == .fit ? cam.fillAmount : 1, fill, t)
        big.shape = round == 0 && wantRound == 0 ? .rectangle : .rounded
        big.cornerRadius = mix(round, wantRound, t)
        if style == .screen { big.border = cam.border * (1 - t) }
        // A frame grows with the facecam; around a big one it would be very thick.
        big.frame.size = mix(cam.frame.size, max(FacecamFrame.sizes.lowerBound, cam.frame.size * 0.6), t)

        var o = s
        if !banner, fades, let bar { o.edit(bar.id) { $0.opacity *= 1 - t } }
        // The facecam comes above the game.
        o.layers.remove(at: at)
        let above = game.flatMap { g in o.layers.firstIndex { $0.id == g.id } }.map { $0 + 1 } ?? 0
        var place = max(at, above)
        o.layers.insert(big, at: place)
        if style == .screen, banner, let bar, let b = o.layers.firstIndex(where: { $0.id == bar.id }), b < place {
            o.layers.remove(at: b); place -= 1
            o.layers.insert(bar, at: place + 1)
        }
        guard style != .screen, let game else { return View(scene: o) }
        if style == .side {
            // The game shrinks into its half as it is; a blurred copy fills the rest.
            var small = game
            small.id = game.id + "-small"
            small.box = mix(game.box, centred(half(room, canvas, false), game.box.width * canvas / game.box.height, canvas, 0.93, 0.9), t)
            if game.shape == .rectangle { small.shape = .rounded }
            small.cornerRadius = mix(game.shape == .rounded ? game.cornerRadius : 0, 30, t)
            if let g = o.layers.firstIndex(where: { $0.id == game.id }) { o.layers.insert(small, at: g + 1) }
        }
        return View(scene: o, soft: t, softIds: [game.id])
    }

    /// The banner of `s` on its way out or back. Its place and size in the user's layout stay; only what is drawn moves.
    /// Light wipe and flip are drawn by the compositor, which gets the banner's layer as it is.
    static func bar(_ s: StudioScene, _ b: Bar) -> StudioScene {
        guard b.move != .top, b.v < 1 || b.leaving, let i = s.layers.firstIndex(where: { $0.source == SourceID.banner && $0.visible && $0.opacity > 0 }) else { return s }
        var o = s
        let bar = o.layers.remove(at: i)
        if b.v <= 0 { return o }
        let e = b.bounce ? back(b.v) : ease(b.v), low = (bar.box.top + bar.box.bottom) / 2 > 0.5
        var moved = bar
        switch b.move {
        case .slide: let d = (1 - e) * (low ? 1 - bar.box.top : -bar.box.bottom); moved.box.top += d; moved.box.bottom += d
        case .side: let d = -(1 - e) * bar.box.right; moved.box.left += d; moved.box.right += d
        case .fade: moved.opacity = bar.opacity * ease(b.v)
        default: break
        }
        // Going out it is above the facecam, or the growing facecam would cover it before anyone sees it go.
        let cam = o.layers.firstIndex { $0.source == SourceID.facecam } ?? -1
        let at = b.leaving ? max(i, cam + 1) : i
        o.layers.insert(moved, at: at)
        // A bounce goes a little past the place; the banner itself fills the gap behind it.
        if e > 1, moved.box != bar.box { var behind = bar; behind.id = bar.id + "-behind"; o.layers.insert(behind, at: at) }
        return o
    }

    static func ease(_ v: CGFloat) -> CGFloat { let u = min(1, max(0, v)); return u * u * u * (u * (6 * u - 15) + 10) }
    private static func back(_ v: CGFloat) -> CGFloat { let u = min(1, max(0, v)) - 1; return 1 + 2.25 * u * u * u + 1.25 * u * u }

    /// The largest part of shape `e` of a picture of shape `a`.
    private static func part(_ e: CGFloat, _ a: CGFloat, _ move: CGFloat) -> NRect {
        if e <= a { let w = e / a; return NRect((1 - w) / 2, 0, (1 + w) / 2, 1) }
        let h = a / e, y = (1 - h) * (0.5 + 0.5 * min(1, max(-1, move)))
        return NRect(0, y, 1, y + h)
    }

    /// The camera gives 4:3, which shows more at the sides of an upright phone. The user's layout keeps using the 16:9
    /// middle of it, so it looks as it always did. `k` = how much of the 4:3 picture's length the old 16:9 picture showed.
    static func normal(_ s: StudioScene, camAspect: CGFloat, k: CGFloat) -> StudioScene {
        let long = min(1, k), short = long * 0.75
        let w = camAspect < 1 ? short : long, h = camAspect < 1 ? long : short
        let b = NRect((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
        var o = s
        for i in o.layers.indices where o.layers[i].source == SourceID.facecam { o.layers[i].crop = o.layers[i].crop.within(b) }
        return o
    }

    /// The part of the canvas above or below a wide banner.
    private static func free(_ bar: NRect?) -> NRect {
        guard let bar, bar.width >= 0.6, bar.height <= 0.4 else { return .full }
        return (bar.top + bar.bottom) / 2 > 0.5 ? NRect(0, 0, 1, min(1, bar.top)) : NRect(0, max(0, bar.bottom), 1, 1)
    }

    /// Left and right on a wide canvas, top and bottom on a tall one.
    private static func half(_ r: NRect, _ canvas: CGFloat, _ first: Bool) -> NRect {
        var o = r
        let x = (r.left + r.right) / 2, y = (r.top + r.bottom) / 2
        if canvas >= 1 { if first { o.right = x } else { o.left = x } } else { if first { o.bottom = y } else { o.top = y } }
        return o
    }

    /// The largest box of shape `a` in the middle of `r`, leaving some space around it.
    private static func centred(_ r: NRect, _ a: CGFloat, _ canvas: CGFloat, _ w: CGFloat, _ h: CGFloat) -> NRect {
        let bw = min(r.width * w, r.height * h * a / canvas), bh = bw * canvas / a
        let x = (r.left + r.right) / 2, y = (r.top + r.bottom) / 2
        return NRect(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2)
    }

    private static func mix(_ a: CGFloat, _ b: CGFloat, _ t: CGFloat) -> CGFloat { a + (b - a) * t }
    private static func mix(_ a: NRect, _ b: NRect, _ t: CGFloat) -> NRect {
        NRect(mix(a.left, b.left, t), mix(a.top, b.top, t), mix(a.right, b.right, t), mix(a.bottom, b.bottom, t))
    }

    /// Every ready-made layout with every style: starts at the user's corner and stays inside the canvas. Empty = fine.
    static func selfTest() -> String {
        var bad: [String] = []
        func near(_ a: NRect, _ b: NRect) -> Bool { abs(a.left - b.left) + abs(a.top - b.top) + abs(a.right - b.right) + abs(a.bottom - b.bottom) < 0.006 }
        for s in Presets.all {
            let canvas: CGFloat = s.canvas == .landscape ? 16 / 9 : 9 / 16
            guard let mine = s.layers.first(where: { $0.source == SourceID.facecam }) else { continue }
            for style in FullStyle.allCases {
                for a: CGFloat in [16 / 9, 9 / 16, 0] {
                    if view(s, style, 0, banner: true, camAspect: a, canvas: canvas).scene != s { bad.append("\(s.id) \(style) changed") }
                    guard let f = view(s, style, 0.0005, banner: true, camAspect: a, canvas: canvas).scene.layer(mine.id),
                          let g = view(s, style, 1, banner: true, camAspect: a, canvas: canvas).scene.layer(mine.id) else { bad.append("\(s.id) \(style) lost"); continue }
                    if !near(f.box, mine.box) { bad.append("\(s.id) \(style) start") }
                    if g.box.left < 0 || g.box.top < 0 || g.box.right > 1 || g.box.bottom > 1 || g.box.width < 0.25 { bad.append("\(s.id) \(style) box") }
                }
            }
        }
        // The banner goes, comes back to its own place, and the layout is as it was.
        for s in Presets.all {
            guard s.layer(SourceID.facecam) != nil, let mine = s.layers.first(where: { $0.source == SourceID.banner && $0.visible }) else { continue }
            let canvas: CGFloat = s.canvas == .landscape ? 16 / 9 : 9 / 16
            for move in BannerMove.allCases where move != .top {
                var f = FullShow(style: .screen, move: move, since: 0)
                func at(_ t: Double) -> StudioScene { bar(view(s, .screen, f.amount(t), banner: false, camAspect: 16 / 9, canvas: canvas, fades: false).scene, f.bar(t)) }
                if at(0.6).layers.contains(where: { $0.source == SourceID.banner }) { bad.append("\(s.id) \(move) stays") }
                f.close(5)
                if f.closed(5.8) || !f.closed(6.14) || at(5.9).layer(mine.id) == nil || at(6.14) != s { bad.append("\(s.id) \(move) back") }
            }
        }
        // Every format fills its box without gaps and without stretching, and the corner shows the same with a 4:3 camera.
        let s = Presets.all[1], canvas: CGFloat = 16 / 9
        for a: CGFloat in [0.75, 4 / 3] {
            let n = normal(s, camAspect: a, k: 1)
            for style in FullStyle.allCases { for f in FaceFormat.allCases { for m: CGFloat in [-1, 0, 1] {
                guard let l = view(n, style, 1, banner: true, camAspect: a, canvas: canvas, look: FullLook(format: f, fill: 1, move: m), wide: true).scene.layer(SourceID.facecam) else { bad.append("no cam"); continue }
                let box = l.box.width * canvas / l.box.height, seen = l.crop.width * a / l.crop.height
                if abs(box - seen) > 0.02 || l.fillAmount != 1 || l.crop.top < -0.001 || l.crop.bottom > 1.001 { bad.append("\(style) \(f) \(a) gap") }
            } } }
            if let l = n.layer(SourceID.facecam), let mine = s.layer(SourceID.facecam) {
                let old: CGFloat = a < 1 ? 9 / 16 : 16 / 9
                if abs(l.crop.width * a / l.crop.height - mine.crop.width * old / mine.crop.height) > 0.001 { bad.append("corner") }
            }
        }
        return bad.joined(separator: ", ")
    }
}

/// Where a full facecam is on its way: opens and closes smoothly, also when it's turned round halfway. Times in seconds.
struct FullShow {
    let style: FullStyle, move: BannerMove, since: Double
    private var closing: Double?, from = 1.0, barFrom = 0.0

    init(style: FullStyle, move: BannerMove, since: Double) { self.style = style; self.move = move; self.since = since }

    private func linear(_ now: Double) -> Double {
        if let c = closing { return max(0, min(1, from - (now - c) / FullFace.move)) }
        return max(0, min(1, (now - since) / FullFace.move))
    }
    /// The banner is gone before the facecam is full, and comes back while the facecam reaches its corner.
    private func barLinear(_ now: Double) -> Double {
        if let c = closing { return max(barFrom, min(1, max(0, (now - c - 0.33) / 0.8))) }
        return 1 - min(1, max(0, (now - since) / 0.45))
    }
    mutating func close(_ now: Double) { if closing == nil { from = linear(now); barFrom = barLinear(now); closing = now } }
    func closed(_ now: Double) -> Bool { closing != nil && linear(now) <= 0 && (move == .top || barLinear(now) >= 1) }
    func bar(_ now: Double) -> Bar { Bar(move: move, v: CGFloat(barLinear(now)), leaving: closing == nil, bounce: closing != nil && barFrom <= 0) }
    /// 0...1, eased at both ends.
    func amount(_ now: Double) -> CGFloat { let v = linear(now); return CGFloat(v * v * v * (v * (6 * v - 15) + 10)) }
}

/// The user's choices, kept on this phone.
struct FullSettings: Equatable {
    var style = FullStyle.screen, seconds = 30, onLive = false, untilGame = true, bar = BannerMove.wipe, look = FullLook()

    static func load(_ d: UserDefaults) -> FullSettings {
        var f = FullSettings()
        f.style = d.string(forKey: "fullStyle").flatMap(FullStyle.init(rawValue:)) ?? f.style
        f.seconds = min(FullFace.seconds.upperBound, max(FullFace.seconds.lowerBound, d.object(forKey: "fullSeconds") as? Int ?? f.seconds))
        f.onLive = d.bool(forKey: "fullOnLive")
        f.untilGame = d.object(forKey: "fullUntilGame") as? Bool ?? true
        f.bar = d.string(forKey: "fullBar").flatMap(BannerMove.init(rawValue:)) ?? .wipe
        f.look.format = d.string(forKey: "fullFormat").flatMap(FaceFormat.init(rawValue:)) ?? .auto
        f.look.fill = min(1, max(0, d.object(forKey: "fullFill") as? CGFloat ?? 1))
        f.look.move = min(1, max(-1, d.object(forKey: "fullMove") as? CGFloat ?? 0))
        return f
    }
    func save(_ d: UserDefaults) {
        d.set(style.rawValue, forKey: "fullStyle"); d.set(seconds, forKey: "fullSeconds"); d.set(onLive, forKey: "fullOnLive")
        d.set(untilGame, forKey: "fullUntilGame"); d.set(bar.rawValue, forKey: "fullBar")
        d.set(look.format.rawValue, forKey: "fullFormat"); d.set(Double(look.fill), forKey: "fullFill"); d.set(Double(look.move), forKey: "fullMove")
    }
}

/// The facecam is big now. `ends` nil = until the user taps.
struct FullNow: Equatable { var ends: Double? }

/// What is left, "0:23". Only the user sees it.
struct TimeLeft: View {
    let ends: Double
    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.25)) { _ in Text(clock(max(0, ends - Compositor.now).rounded(.up))).monospacedDigit() }
    }
}

/// Where the app's name is, on every tab, while the facecam is big. Viewers don't see it.
struct FullBackButton: View {
    @ObservedObject var studio: Studio
    var body: some View {
        if let f = studio.full {
            Button { studio.hideFull() } label: {
                HStack(spacing: 6) { Text("Back to corner"); if let e = f.ends { TimeLeft(ends: e) } }.font(.system(size: 15, weight: .semibold))
            }.buttonStyle(.bordered)
        }
    }
}

struct FullFaceControls: View {
    @ObservedObject var studio: Studio
    private func on(_ t: String, _ p: WritableKeyPath<FullSettings, Bool>) -> some View {
        Toggle(t, isOn: Binding(get: { studio.fullSettings[keyPath: p] }, set: { studio.fullSettings[keyPath: p] = $0 })).font(.system(size: 15))
    }
    /// Format, gaps and place of the big facecam. They work while it is open too.
    @ViewBuilder private func looks(_ f: FullSettings) -> some View {
        Head("Format")
        Row { ForEach(FaceFormat.allCases) { a in Chip(a.rawValue, f.look.format == a) { studio.fullSettings.look.format = a } } }
        if f.style == .screen {
            SliderRow("Fill", f.look.fill, 0...1, shown: f.look.fill >= 0.995 ? "no gaps" : nil) { studio.fullSettings.look.fill = $0 }
        }
        SliderRow("Move up/down", f.look.move, -1...1) { studio.fullSettings.look.move = abs($0) < 0.04 ? 0 : $0 }
    }

    private static func words(_ s: Int) -> String { s < 60 ? "\(s) s" : s % 60 == 0 ? "\(s / 60) min" : "\(s / 60) min \(s % 60) s" }

    var body: some View {
        let f = studio.fullSettings
        Head("Full facecam")
        if let now = studio.full {
            Note(now.ends == nil ? "Stays until you tap." : "Back to your corner in")
            if let e = now.ends { TimeLeft(ends: e).font(.system(size: 34, weight: .bold)) }
            Button { studio.hideFull() } label: { Text("Back to corner now").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
            if now.ends != nil {
                HStack {
                    Button("+ 30 seconds") { studio.moreFull(30) }.buttonStyle(.bordered)
                    Button("Stay until I tap") { studio.keepFull() }.buttonStyle(.bordered)
                }
            }
            looks(f)
            Note("Your layout isn't changed: the facecam goes back to the same place and size.")
        } else {
            Row { ForEach(FullStyle.allCases) { s in Chip(s.rawValue, f.style == s) { studio.fullSettings.style = s } } }
            looks(f)
            SliderRow("How long", CGFloat(f.seconds), 5...300, shown: Self.words(f.seconds)) { studio.fullSettings.seconds = Int(($0 / 5).rounded()) * 5 }
            Row { ForEach([10, 30, 60, 120], id: \.self) { s in Chip(Self.words(s), f.seconds == s) { studio.fullSettings.seconds = s } } }
            on("Start live or recording with it", \.onLive)
            on("Go back when the game phone turns sideways", \.untilGame)
            Head("Banner while it is full")
            Row { ForEach(BannerMove.allCases) { b in Chip(b.rawValue, f.bar == b) { studio.fullSettings.bar = b } } }
            Note(f.bar == .top ? "The banner stays where it is." : "The banner hides, and comes back when the facecam goes to its corner.")
            Button { studio.showFull() } label: { Text("Show full facecam now").frame(maxWidth: .infinity) }.buttonStyle(.borderedProminent)
            Note("Your layout isn't changed. For the best picture, stand this phone sideways.")
        }
    }
}
