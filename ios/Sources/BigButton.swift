import ReplayKit
import SwiftUI

enum Look {
    private static func c(_ v: UInt32) -> Color { Color(red: Double(v >> 16 & 255) / 255, green: Double(v >> 8 & 255) / 255, blue: Double(v & 255) / 255) }
    static let bg = c(0x0E1014), panel = c(0x15181E), card = c(0x1E222A), line = c(0x343A45), text = c(0xECEEF3), muted = c(0xA3AAB8)
    static let red = c(0xFF4D5A), soft = c(0xFF7A84), green = c(0x3DD68C), amber = c(0xFFB547), ring = c(0x4A2129)
}

/// Play between radio waves, on a 24 x 24 grid.
struct Waves: View {
    let color: Color, thick: CGFloat
    var body: some View {
        Canvas { g, s in
            g.scaleBy(x: s.width / 24, y: s.height / 24)
            let style = StrokeStyle(lineWidth: thick, lineCap: .round, lineJoin: .round)
            for (r, from, sweep) in [(6.4, 140.0, 80.0), (6.4, -40, 80), (10.4, 136, 88), (10.4, -44, 88)] {
                g.stroke(Path { $0.addArc(center: CGPoint(x: 12, y: 12), radius: r, startAngle: .degrees(from), endAngle: .degrees(from + sweep), clockwise: false) }, with: .color(color), style: style)
            }
            let play = Path { $0.move(to: CGPoint(x: 10.4, y: 9.4)); $0.addLine(to: CGPoint(x: 14.8, y: 12)); $0.addLine(to: CGPoint(x: 10.4, y: 14.6)); $0.closeSubpath() }
            g.fill(play, with: .color(color)); g.stroke(play, with: .color(color), style: style)
        }
    }
}

/// The one big round button.
struct BigCircle: View {
    let title: String, scan: Bool
    var body: some View {
        GeometryReader { p in
            let u = min(p.size.width, p.size.height) / 300
            ZStack {
                Circle().stroke(Look.ring, lineWidth: 2 * u).frame(width: 296 * u, height: 296 * u)
                Circle().fill(Look.red).frame(width: 246 * u, height: 246 * u)
                VStack(spacing: 12 * u) {
                    if scan { Image(systemName: "qrcode.viewfinder").font(.system(size: 66 * u, weight: .medium)) } else { Waves(color: Look.bg, thick: 1.8).frame(width: 76 * u, height: 76 * u) }
                    Text(title).font(.system(size: 25 * u, weight: .bold))
                }.foregroundColor(Look.bg)
            }.frame(width: p.size.width, height: p.size.height)
        }.aspectRatio(1, contentMode: .fit)
    }
}

/// Shows that it's sharing.
struct LiveCircle: View {
    let color: Color
    var body: some View {
        GeometryReader { p in
            let u = min(p.size.width, p.size.height) / 230
            ZStack {
                Circle().fill(color.opacity(0.12)); Circle().stroke(color, lineWidth: 7 * u).padding(4 * u)
                Waves(color: color, thick: 1.6).frame(width: 112 * u, height: 112 * u)
            }.frame(width: p.size.width, height: p.size.height)
        }.aspectRatio(1, contentMode: .fit).accessibilityHidden(true)
    }
}

/// Apple's own broadcast button, the only one allowed to start or stop sharing the screen. It is see-through here and
/// lies over the app's own button.
struct BroadcastTap: UIViewRepresentable {
    let title: String

    final class Host: UIView {
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 300, height: 60))
        var title = ""
        override init(frame: CGRect) {
            super.init(frame: frame)
            picker.showsMicrophoneButton = false
            picker.preferredExtension = Self.broadcast
            addSubview(picker)
        }
        required init?(coder: NSCoder) { nil }
        override func layoutSubviews() {
            super.layoutSubviews()
            picker.frame = bounds
            for case let b as UIButton in picker.subviews { b.frame = picker.bounds; b.setImage(nil, for: .normal); b.setImage(nil, for: .highlighted); b.accessibilityLabel = title }
        }
        /// The broadcast's real id. Tools that install the app often change it, so it is read from the app itself.
        static let broadcast: String? = {
            guard let u = Bundle.main.builtInPlugInsURL, let f = (try? FileManager.default.contentsOfDirectory(at: u, includingPropertiesForKeys: nil))?.first(where: { $0.pathExtension == "appex" }) else { return nil }
            return Bundle(url: f)?.bundleIdentifier
        }()
    }

    func makeUIView(context: Context) -> Host { Host() }
    func updateUIView(_ v: Host, context: Context) { v.title = title; v.setNeedsLayout() }
}
