import AVFoundation
import SwiftUI

@main
struct SajiloLiveApp: App {
    @StateObject private var studio = Studio()
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            StudioView(studio: studio, broadcast: studio.broadcast)
                .preferredColorScheme(.dark).tint(Look.red)
                .fullScreenCover(isPresented: Binding(get: { studio.sendOpen }, set: { if !$0 { studio.closeSend() } })) { SendScreen { studio.closeSend() } }
                .task { UIApplication.shared.isIdleTimerDisabled = true; await studio.open() }
                .onChange(of: phase) { p in
                    if p == .background { studio.pause() } else if p == .active { studio.resume() }
                }
        }
    }
}

enum Look {
    private static func c(_ v: UInt32) -> Color { Color(uiColor: argb(0xFF000000 | v)) }
    static let bg = c(0x0E1014), surface = c(0x15181E), card = c(0x1E222A), line = c(0x343A45)
    static let red = c(0xFF4D5A), green = c(0x3DD68C), amber = c(0xFFB547), text = c(0xECEEF3), muted = c(0xA3AAB8)
}

struct StudioView: View {
    @ObservedObject var studio: Studio
    @ObservedObject var broadcast: Broadcast
    @State private var tab = 0
    private static let tabs = ["Sources", "Layer", "Audio", "Go live", "Chat", "Layouts", "About"]

    init(studio: Studio, broadcast: Broadcast) {
        self.studio = studio; self.broadcast = broadcast
        #if targetEnvironment(simulator)
        _tab = State(initialValue: ProcessInfo.processInfo.environment["SAJILO_TAB"].flatMap(Int.init) ?? 0)
        #endif
    }

    var body: some View {
        GeometryReader { g in
            Group {
                if g.size.width > g.size.height {
                    HStack(alignment: .top, spacing: 8) {
                        VStack(spacing: 6) { header; preview(CGSize(width: g.size.width * 0.56 - 16, height: g.size.height - 44)); Spacer(minLength: 0) }.frame(width: g.size.width * 0.56)
                        controls
                    }
                } else {
                    VStack(spacing: 6) { header; preview(CGSize(width: g.size.width - 24, height: g.size.height * 0.42)); controls }
                }
            }
            .onChange(of: g.size) { _ in turned() }
            .onAppear { turned() }
        }
        .background(Look.bg.ignoresSafeArea())
        .foregroundColor(Look.text)
        .alert("Camera and microphone are off", isPresented: $studio.denied) {
            Button("Open Settings") { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } }
            Button("Not now", role: .cancel) {}
        } message: { Text("Turn both on for Sajilo Live in Settings, so viewers can see and hear you.") }
    }

    private func turned() {
        let s = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        studio.capture.setOrientation(s?.interfaceOrientation ?? .portrait)
    }

    private var header: some View {
        HStack {
            if studio.full == nil { Text("Sajilo Live Beta").font(.system(size: 18, weight: .bold)) } else { FullBackButton(studio: studio) }
            Spacer()
            if let s = broadcast.startedAt {
                TimelineView(.periodic(from: s, by: 1)) { t in
                    Text((broadcast.live ? "● LIVE  " : "● REC  ") + clock(t.date.timeIntervalSince(s))).monospacedDigit()
                }
                .font(.system(size: 14, weight: .semibold)).foregroundColor(Look.red)
            }
        }
        .frame(height: 30).padding(.horizontal, 14)
    }

    private func preview(_ room: CGSize) -> some View {
        let ratio: CGFloat = studio.scene.canvas == .landscape ? 16 / 9 : 9 / 16, w = max(60, min(room.width, room.height * ratio))
        return PreviewEditor(studio: studio) { if $0 != nil { tab = 1 } }
            .frame(width: w, height: w / ratio)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Look.line))
    }

    private var controls: some View {
        VStack(spacing: 0) {
            ScrollViewReader { r in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 4) {
                        ForEach(Self.tabs.indices, id: \.self) { i in
                            Button { tab = i } label: {
                                Text(Self.tabs[i]).font(.system(size: 15, weight: tab == i ? .semibold : .regular)).foregroundColor(tab == i ? Look.red : Look.muted)
                                    .padding(.horizontal, 11).frame(height: 44)
                                    .overlay(alignment: .bottom) { Capsule().fill(tab == i ? Look.red : .clear).frame(height: 3) }
                            }
                            .accessibilityAddTraits(tab == i ? .isSelected : []).id(i)
                        }
                    }
                    .padding(.horizontal, 8)
                }
                .onAppear { r.scrollTo(tab) }
                .onChange(of: tab) { t in withAnimation { r.scrollTo(t, anchor: .center) } }
            }
            Divider().overlay(Look.line)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    switch tab {
                    case 0: SourcesPanel(studio: studio, broadcast: broadcast)
                    case 1: LayerPanel(studio: studio)
                    case 2: AudioPanel(studio: studio)
                    case 3: GoLivePanel(studio: studio, broadcast: broadcast)
                    case 4: ChatPanel(studio: studio, chat: studio.chat)
                    case 5: LayoutsPanel(studio: studio, busy: broadcast.running)
                    default: AboutPanel()
                    }
                }
                .padding(14)
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }
}

func clock(_ t: TimeInterval) -> String {
    let n = max(0, Int(t))
    return n >= 3600 ? String(format: "%d:%02d:%02d", n / 3600, n / 60 % 60, n % 60) : String(format: "%d:%02d", n / 60, n % 60)
}

// MARK: - Preview

struct PreviewLayer: UIViewRepresentable {
    let layer: AVSampleBufferDisplayLayer
    final class Host: UIView {
        var video: CALayer?
        override func layoutSubviews() {
            super.layoutSubviews()
            CATransaction.begin(); CATransaction.setDisableActions(true); video?.frame = bounds; CATransaction.commit()
        }
    }
    func makeUIView(context: Context) -> Host { let h = Host(); h.backgroundColor = .black; h.video = layer; h.layer.addSublayer(layer); return h }
    func updateUIView(_ v: Host, context: Context) {}
}

/// The live picture with an editing layer on top: tap to select, drag to move, drag a corner to resize, pinch to zoom.
struct PreviewEditor: View {
    @ObservedObject var studio: Studio
    let picked: (String?) -> Void
    private enum Grab { case none, move, corner(Int) }
    @State private var grab: Grab?
    @State private var start: Layer?
    @State private var zoomStart: CGFloat?

    var body: some View {
        GeometryReader { g in
            ZStack {
                PreviewLayer(layer: studio.preview)
                if studio.full == nil, let l = studio.scene.layer(studio.selected) {
                    let r = CGRect(x: l.box.left * g.size.width, y: l.box.top * g.size.height, width: l.box.width * g.size.width, height: l.box.height * g.size.height)
                    Path(r).stroke(Look.red, style: StrokeStyle(lineWidth: 2, dash: l.locked ? [6, 5] : []))
                    if !l.locked {
                        ForEach(0..<4, id: \.self) { i in
                            Circle().fill(.white).overlay(Circle().stroke(Look.red, lineWidth: 3)).frame(width: 13, height: 13)
                                .position(x: i % 2 == 0 ? r.minX : r.maxX, y: i < 2 ? r.minY : r.maxY)
                        }
                    }
                }
            }
            .contentShape(Rectangle())
            .allowsHitTesting(studio.full == nil)   // nothing is moved while the facecam is big
            .gesture(drag(g.size).simultaneously(with: MagnificationGesture()
                .onChanged { m in
                    guard let l = studio.scene.layer(studio.selected), !l.locked, l.kind != .text else { return }
                    if zoomStart == nil { zoomStart = l.zoom }
                    let z = zoomStart! * m
                    studio.edit(l.id) { $0.zoom = min(8, max(1, z)) }
                }
                .onEnded { _ in zoomStart = nil }))
        }
        .accessibilityLabel("Stream preview")
    }

    private func drag(_ s: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { v in
                let p = CGPoint(x: v.startLocation.x / s.width, y: v.startLocation.y / s.height)
                if grab == nil {
                    start = studio.scene.layer(studio.selected)
                    grab = Grab.none
                    if let l = start, !l.locked {
                        let b = l.box, c = [CGPoint(x: b.left, y: b.top), CGPoint(x: b.right, y: b.top), CGPoint(x: b.left, y: b.bottom), CGPoint(x: b.right, y: b.bottom)]
                        if let i = c.firstIndex(where: { hypot(($0.x - p.x) * s.width, ($0.y - p.y) * s.height) < 28 }) { grab = .corner(i) }
                        else if b.contains(p) { grab = .move }
                    }
                }
                guard zoomStart == nil, let l = start, let grab, hypot(v.translation.width, v.translation.height) > 4 else { return }
                let dx = v.translation.width / s.width, dy = v.translation.height / s.height, least: CGFloat = 0.05
                var b = l.box
                switch grab {
                case .none: return
                case .move:
                    let x = min(1 - b.right, max(-b.left, dx)), y = min(1 - b.bottom, max(-b.top, dy))
                    b = NRect(b.left + x, b.top + y, b.right + x, b.bottom + y)
                case .corner(let i):
                    if i % 2 == 0 { b.left = min(b.right - least, max(0, b.left + dx)) } else { b.right = max(b.left + least, min(1, b.right + dx)) }
                    if i < 2 { b.top = min(b.bottom - least, max(0, b.top + dy)) } else { b.bottom = max(b.top + least, min(1, b.bottom + dy)) }
                }
                studio.edit(l.id) { $0.box = b }
            }
            .onEnded { v in
                if hypot(v.translation.width, v.translation.height) <= 4 {
                    let p = CGPoint(x: v.location.x / s.width, y: v.location.y / s.height)
                    studio.selected = studio.scene.layers.last { $0.visible && $0.id != SourceID.cover && $0.box.contains(p) }?.id
                    picked(studio.selected)
                }
                grab = nil; start = nil
            }
    }
}
