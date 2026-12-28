import CoreGraphics
import Foundation

// The facecam's frame and name tag, the same as FacecamLook.kt in the Android app.

/// The frame lists the user picks from.
enum FrameGroup: CaseIterable, Identifiable {
    case lines, white, soft
    var id: Self { self }
    var label: String { switch self { case .lines: return "Moving lines"; case .white: return "White"; case .soft: return "Soft white glow" } }
}

/// The facecam frames. Every one is drawn by the same small shader; see `LinePlan`.
enum FrameStyle: String, Codable, CaseIterable, Identifiable {
    case none
    case f1, f2, f3, f4, f5, f6, f7, f8, f9, f10, f11, f12, f13, f14, f15, f16, f17, f18
    case g1, g2, g3, g4, g5, g6, g7, g8, g9, h1, h2, h3, h4, h5, h6, h7, h8, h9
    /// The user's own PNG, stretched over the facecam.
    case custom

    struct Facts {
        let label: String, group: FrameGroup?, tinted: Bool, round: Bool, room: CGFloat
        init(_ label: String, _ group: FrameGroup? = nil, tinted: Bool = true, round: Bool = false, room: CGFloat = 0) {
            self.label = label; self.group = group; self.tinted = tinted; self.round = round; self.room = room
        }
    }
    private static let facts: [FrameStyle: Facts] = [
        .none: Facts("None", tinted: false), .custom: Facts("My PNG", tinted: false),
        .f1: Facts("Moving Dashes", .lines, room: 16),
        .f2: Facts("Snake Line", .lines, room: 16),
        .f3: Facts("Two Colour Chase", .lines, tinted: false, room: 16),
        .f4: Facts("Candy Stripes", .lines, room: 21),
        .f5: Facts("Running Dots", .lines, tinted: false, room: 21),
        .f6: Facts("Arrows", .lines, room: 22),
        .f7: Facts("Dhaka Border", .lines, tinted: false, room: 28),
        .f8: Facts("Film Strip", .lines, tinted: false, room: 26),
        .f9: Facts("Circle Dashes", .lines, tinted: false, round: true, room: 28),
        .f10: Facts("Fading Tail", .lines, room: 16),
        .f11: Facts("Four Runners", .lines, tinted: false, room: 16),
        .f12: Facts("Corner Walk", .lines, room: 16),
        .f13: Facts("Double Line", .lines, room: 20),
        .f14: Facts("Draw and Erase", .lines, room: 16),
        .f15: Facts("Dash and Dot", .lines, room: 16),
        .f16: Facts("Three Colour Chase", .lines, tinted: false, room: 16),
        .f17: Facts("Stretch Line", .lines, room: 16),
        .f18: Facts("Circle Snake", .lines, round: true, room: 23),
        .g1: Facts("White Runner", .soft, room: 44),
        .g2: Facts("White Breathing", .soft, room: 44),
        .g3: Facts("White Dashes", .soft, room: 44),
        .g4: Facts("White Double", .soft, room: 44),
        .g5: Facts("White Draw and Erase", .soft, room: 44),
        .g6: Facts("White Corner Walk", .soft, room: 44),
        .g7: Facts("Warm White", .soft, room: 44),
        .g8: Facts("Ice White", .soft, room: 44),
        .g9: Facts("White Circle", .soft, round: true, room: 44),
        .h1: Facts("White Tail", .white, room: 16),
        .h2: Facts("White Snake", .white, room: 16),
        .h3: Facts("Small Dashes", .white, room: 16),
        .h4: Facts("Double Line", .white, room: 20),
        .h5: Facts("White Dots", .white, room: 16),
        .h6: Facts("Corner Walk", .white, room: 16),
        .h7: Facts("White Stripes", .white, room: 17),
        .h8: Facts("Six Lines", .white, room: 16),
        .h9: Facts("White Circle", .white, round: true, room: 22),
    ]
    var id: String { rawValue }
    private var facts: Facts { Self.facts[self]! }
    var label: String { facts.label }
    var group: FrameGroup? { facts.group }
    /// The user can give it another colour.
    var tinted: Bool { facts.tinted }
    /// Made for a round facecam.
    var round: Bool { facts.round }
    /// How far it reaches outside the facecam, in frame units.
    var room: CGFloat { facts.room }
    var drawn: Bool { facts.group != nil }
}

enum FrameSpeed: String, Codable, CaseIterable, Identifiable {
    case slow, normal, fast
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
    var times: Double { switch self { case .slow: return 0.5; case .normal: return 1; case .fast: return 2 } }
}

/// Drawn as part of the facecam: it always has the facecam's place, size and shape.
struct FacecamFrame: Codable, Equatable {
    var style = FrameStyle.none
    /// nil = the frame's own colours.
    var color: UInt32?
    /// 1 = normal. The frame also follows the facecam's size.
    var size: CGFloat = 1
    var speed = FrameSpeed.normal
    var animated = true
    var tagOn = false
    var tag = ""
    var showsTag: Bool { tagOn && !tag.trimmingCharacters(in: .whitespaces).isEmpty }
    var isNone: Bool { style == .none && !showsTag }
    static let sizes: ClosedRange<CGFloat> = 0.6...1.8

    /// One drawing unit in pixels: the frames were drawn around a facecam 292 units high.
    func unit(_ s: CGSize) -> CGFloat { min(s.width, s.height) / 292 * min(Self.sizes.upperBound, max(Self.sizes.lowerBound, size)) }

    /// `box` moved in from the edges of the canvas, so nothing of the frame is cut off.
    func movedIn(_ box: NRect, canvas: CGSize) -> NRect {
        let room = style.room * unit(CGSize(width: box.width * canvas.width, height: box.height * canvas.height))
        func shift(_ lo: CGFloat, _ hi: CGFloat, _ a: CGFloat) -> CGFloat {
            if hi - lo + 2 * a >= 1 { return 0.5 - (lo + hi) / 2 }
            if lo < a { return a - lo }
            return hi > 1 - a ? 1 - a - hi : 0
        }
        let dx = shift(box.left, box.right, room / canvas.width), dy = shift(box.top, box.bottom, room / canvas.height)
        return NRect(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy)
    }
}

extension FacecamFrame {
    /// Frames from before 0.7.2 no longer exist: those facecams keep their name tag and start without a frame.
    init(from decoder: Decoder) throws {
        self.init()
        let c = try decoder.container(keyedBy: CodingKeys.self)
        style = (try? c.decode(String.self, forKey: .style)).flatMap(FrameStyle.init(rawValue:)) ?? .none
        if let s = try? c.decode(FrameSpeed.self, forKey: .speed) {
            speed = s
            color = try c.decodeIfPresent(UInt32.self, forKey: .color)
            size = try c.decodeIfPresent(CGFloat.self, forKey: .size) ?? size
        }
        animated = try c.decodeIfPresent(Bool.self, forKey: .animated) ?? animated
        tagOn = try c.decodeIfPresent(Bool.self, forKey: .tagOn) ?? tagOn
        tag = try c.decodeIfPresent(String.self, forKey: .tag) ?? tag
    }
}

/// Kept between layouts and between two starts of the app.
struct FaceLook: Codable, Equatable { var frame = FacecamFrame() }
