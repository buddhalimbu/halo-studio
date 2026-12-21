import AVFoundation
import PhotosUI
import SwiftUI

@main
struct SajiloLiveApp: App {
    @StateObject private var studio = Studio()
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            StudioView(studio: studio, engine: studio.engine)
                .preferredColorScheme(.dark).tint(Halo.accent)
                .task { UIApplication.shared.isIdleTimerDisabled = true; await studio.open() }
                .onChange(of: phase) { p in
                    if p == .background { studio.pause() } else if p == .active { studio.resume() }
                }
        }
    }
}

enum Halo {
    private static func c(_ v: UInt32) -> Color { Color(red: Double(v >> 16 & 255) / 255, green: Double(v >> 8 & 255) / 255, blue: Double(v & 255) / 255) }
    static let bg = c(0x07080C), surface = c(0x10131B), high = c(0x171B26), line = c(0x232838), accent = c(0x5B8CFF)
    static let live = c(0xFF3B5C), good = c(0x2EE6A6), warn = c(0xFFB547), text = c(0xE9ECF5), muted = c(0x8A91A8)
}

struct StudioView: View {
    @ObservedObject var studio: Studio
    @ObservedObject var engine: StreamEngine
    @State private var tab = 0
    @State private var inside = false

    init(studio: Studio, engine: StreamEngine) {
        self.studio = studio; self.engine = engine
        #if targetEnvironment(simulator)
        _tab = State(initialValue: ProcessInfo.processInfo.environment["SAJILO_TAB"].flatMap(Int.init) ?? 0)
        #endif
    }

    var body: some View {
        GeometryReader { g in
            VStack(spacing: 0) {
                TopBar(stats: engine.stats)
                if g.size.width > g.size.height {
                    HStack(alignment: .top, spacing: 12) {
                        preview(maxHeight: g.size.height - 110).frame(maxWidth: .infinity)
                        panels.frame(width: g.size.width * 0.45)
                    }
                } else {
                    preview(maxHeight: g.size.height * (studio.scene.canvas == .portrait ? 0.4 : 0.35))
                    panels
                }
            }
            .onChange(of: g.size) { _ in turned() }
            .onAppear { turned() }
        }
        .background(Halo.bg.ignoresSafeArea())
        .foregroundColor(Halo.text)
        .alert("Camera and microphone are off", isPresented: $studio.denied) {
            Button("Open Settings") { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } }
            Button("Not now", role: .cancel) {}
        } message: { Text("Turn both on for Sajilo Live in Settings, so viewers can see and hear you.") }
    }

    private func turned() {
        let s = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        studio.capture.setOrientation(s?.interfaceOrientation ?? .portrait)
    }

    private func preview(maxHeight: CGFloat) -> some View {
        VStack(spacing: 8) {
            PreviewEditor(studio: studio, inside: inside)
                .aspectRatio(studio.scene.canvas == .landscape ? 16 / 9 : 9 / 16, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Halo.line))
                .frame(maxHeight: maxHeight)
            HStack { Chip("Move / resize", !inside) { inside = false }; Chip("Pan / zoom inside", inside) { inside = true }; Spacer() }
        }
        .padding(.horizontal, 16).padding(.bottom, 8)
    }

    private var panels: some View {
        VStack(spacing: 0) {
            Picker("Panel", selection: $tab) {
                ForEach(Array(["Sources", "Layer", "Audio", "Go live"].enumerated()), id: \.offset) { Text($1).tag($0) }
            }
            .pickerStyle(.segmented).padding(.horizontal, 16).padding(.vertical, 8)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    switch tab {
                    case 0: SourcesPanel(studio: studio)
                    case 1: LayerPanel(studio: studio)
                    case 2: AudioPanel(studio: studio)
                    default: LivePanel(studio: studio, engine: engine)
                    }
                }
                .padding(16)
            }
            .scrollDismissesKeyboard(.interactively)
        }
    }
}

// MARK: - Pieces

struct TopBar: View {
    let stats: LiveStats
    var body: some View {
        HStack(spacing: 6) {
            Text("SAJILO").font(.system(size: 19, weight: .black)).foregroundColor(Halo.accent).tracking(3)
            Text("LIVE").font(.system(size: 19, weight: .light)).tracking(3)
            Spacer()
            HStack(spacing: 8) {
                Circle().fill(color).frame(width: 8, height: 8)
                Text(label).foregroundColor(color).fontWeight(.medium)
                if stats.state != .idle, let s = stats.startedAt {
                    TimelineView(.periodic(from: s, by: 1)) { t in
                        let n = max(0, Int(t.date.timeIntervalSince(s)))
                        Text(String(format: "%d:%02d:%02d", n / 3600, n / 60 % 60, n % 60)).monospacedDigit()
                    }
                }
            }
            .font(.system(size: 12)).lineLimit(1).padding(.horizontal, 12).padding(.vertical, 7)
            .background(Capsule().fill(color.opacity(0.14)))
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
    }
    private var label: String {
        switch stats.state {
        case .live: return "LIVE"
        case .connecting: return "CONNECTING"
        case .reconnecting: return "RECONNECTING"
        case .failed: return "FAILED"
        case .recording: return "REC"
        case .idle: return "OFFLINE"
        }
    }
    private var color: Color {
        switch stats.state {
        case .live, .failed, .recording: return Halo.live
        case .connecting, .reconnecting: return Halo.warn
        case .idle: return Halo.muted
        }
    }
}

struct Chip: View {
    let title: String, on: Bool, action: () -> Void
    init(_ t: String, _ on: Bool, _ a: @escaping () -> Void) { title = t; self.on = on; action = a }
    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 13, weight: .medium)).lineLimit(1).padding(.horizontal, 12).frame(height: 36)
                .background(Capsule().fill(on ? Halo.accent.opacity(0.24) : Halo.high))
                .overlay(Capsule().stroke(on ? Halo.accent : Halo.line))
                .foregroundColor(on ? Halo.text : Halo.muted)
        }
        .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct Card<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 12) { Text(title).font(.system(size: 16, weight: .semibold)); content }
            .frame(maxWidth: .infinity, alignment: .leading).padding(16)
            .background(RoundedRectangle(cornerRadius: 20).fill(Halo.surface))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(Halo.line))
    }
}

struct Chips<T: Identifiable>: View {
    let items: [T], label: (T) -> String, on: (T) -> Bool, pick: (T) -> Void
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) { ForEach(items) { i in Chip(label(i), on(i)) { pick(i) } } }.padding(1)
        }
    }
}

struct Labeled: View {
    let label: String
    @Binding var value: CGFloat
    let range: ClosedRange<CGFloat>
    var format = "%.0f%%", scale: CGFloat = 100
    var body: some View {
        VStack(spacing: 2) {
            HStack { Text(label).foregroundColor(Halo.muted); Spacer(); Text(String(format: format, Double(value * scale))).monospacedDigit() }.font(.system(size: 13))
            Slider(value: $value, in: range).accessibilityLabel(label)
        }
    }
}

private struct Note: View {
    let s: String
    init(_ s: String) { self.s = s }
    var body: some View { Text(s).font(.system(size: 13)).foregroundColor(Halo.muted).fixedSize(horizontal: false, vertical: true) }
}

// MARK: - Panels

struct SourcesPanel: View {
    @ObservedObject var studio: Studio
    @State private var bannerPick: PhotosPickerItem?
    @State private var photoPick: PhotosPickerItem?
    @State private var text = ""

    var body: some View {
        let used = Set(studio.scene.layers.map(\.source))
        if used.contains(SourceID.main) {
            Card(title: "Main picture") {
                Chips(items: MainInput.available, label: \.label, on: { studio.input == $0 }, pick: { studio.input = $0 })
                if studio.input == .photo {
                    PhotosPicker("Choose photo", selection: $photoPick, matching: .images).buttonStyle(.bordered)
                } else { status(SourceID.main) }
                if studio.input == .captureCard { Note("Game device HDMI out → capture card → USB-C on this iPad.") }
            }
        }
        if used.contains(SourceID.facecam) {
            Card(title: "Facecam") {
                status(SourceID.facecam)
                Button { studio.faceBack.toggle() } label: { Label("Switch camera", systemImage: "arrow.triangle.2.circlepath.camera") }.buttonStyle(.bordered)
            }
        }
        Card(title: "Banner and text") {
            PhotosPicker("Choose banner image", selection: $bannerPick, matching: .images).buttonStyle(.borderedProminent)
            TextField("Text on the stream", text: $text).textFieldStyle(.roundedBorder).submitLabel(.done)
            Button("Add text") { studio.addText(text.trimmingCharacters(in: .whitespaces)); text = "" }
                .buttonStyle(.bordered).disabled(text.trimmingCharacters(in: .whitespaces).isEmpty)
        }
        .onChange(of: bannerPick) { load($0, SourceID.banner) }
        .onChange(of: photoPick) { load($0, SourceID.main) }
    }

    private func load(_ i: PhotosPickerItem?, _ id: String) {
        Task { if let d = try? await i?.loadTransferable(type: Data.self) { studio.setImage(d, as: id) } }
    }

    private func status(_ id: String) -> some View {
        let s = studio.status[id] ?? SourceStatus()
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Circle().fill([.connected: Halo.good, .connecting: Halo.warn, .error: Halo.live, .off: Halo.muted][s.state]!).frame(width: 10, height: 10)
                Text(s.state == .connected ? s.device : s.state == .connecting ? "Connecting…" : s.state == .error ? "Problem" : "Off")
                Spacer()
                Button("Reconnect") { studio.setup() }.buttonStyle(.bordered).controlSize(.small)
            }
            if s.width > 0 { Text("\(s.width)×\(s.height) · \(s.fps) fps").font(.system(size: 13)).monospacedDigit().foregroundColor(Halo.muted) }
            if !s.message.isEmpty { Text(s.message).font(.system(size: 13)).foregroundColor(Halo.live) }
        }
    }
}

struct LayerPanel: View {
    @ObservedObject var studio: Studio

    var body: some View {
        Card(title: "Layout") { Chips(items: Presets.all, label: \.name, on: { studio.scene.id == $0.id }, pick: { studio.apply($0) }) }
        Card(title: "Layers") {
            ForEach(studio.scene.layers.reversed()) { l in
                HStack(spacing: 2) {
                    Button { studio.selected = l.id } label: { Text(l.name).lineLimit(1).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle()) }
                    icon(l.visible ? "eye" : "eye.slash", l.visible ? "Hide" : "Show") { studio.edit(l.id) { $0.visible.toggle() } }
                    icon("arrow.up", "Bring forward") { studio.scene.move(l.id, by: 1) }
                    icon("arrow.down", "Send back") { studio.scene.move(l.id, by: -1) }
                    if l.id.hasPrefix("text-") { icon("trash", "Remove") { studio.remove(l.id) } }
                }
                .buttonStyle(.plain).padding(.leading, 10)
                .background(RoundedRectangle(cornerRadius: 12).fill(l.id == studio.selected ? Halo.accent.opacity(0.14) : .clear))
            }
        }
        if let l = studio.current {
            Card(title: "\(l.name) · fill") {
                Chips(items: FitMode.allCases, label: \.label, on: { l.fit == $0 }, pick: { m in studio.edit(l.id) { $0.fit = m } })
                Labeled(label: "Zoom", value: studio.binding(\.zoom, 1), range: 1...8, format: "%.1f×", scale: 1)
                Labeled(label: "Pan left / right", value: studio.binding(\.panX, 0), range: -1...1)
                Labeled(label: "Pan up / down", value: studio.binding(\.panY, 0), range: -1...1)
                Button("Fill entire canvas") { studio.edit(l.id) { $0.box = .full } }.buttonStyle(.bordered)
            }
            Card(title: "Crop") {
                Labeled(label: "Left", value: studio.binding(\.crop.left, 0), range: 0...0.45)
                Labeled(label: "Right", value: flipped(\.crop.right), range: 0...0.45)
                Labeled(label: "Top", value: studio.binding(\.crop.top, 0), range: 0...0.45)
                Labeled(label: "Bottom", value: flipped(\.crop.bottom), range: 0...0.45)
                Button("Reset crop and zoom") { studio.edit(l.id) { $0.crop = .full; $0.zoom = 1; $0.panX = 0; $0.panY = 0 } }.buttonStyle(.bordered)
            }
            Card(title: "Look") {
                Chips(items: LayerShape.allCases, label: { $0.rawValue.capitalized }, on: { l.shape == $0 }, pick: { s in studio.edit(l.id) { $0.shape = s } })
                if l.shape == .rounded { Labeled(label: "Corner radius", value: studio.binding(\.cornerRadius, 32), range: 0...120, format: "%.0f", scale: 1) }
                Labeled(label: "Border", value: studio.binding(\.border, 0), range: 0...16, format: "%.0f px", scale: 1)
                Labeled(label: "Opacity", value: studio.binding(\.opacity, 1), range: 0.1...1)
                if l.isVideo { Toggle("Mirror", isOn: studio.binding(\.mirror, false)) }
            }
        } else { Note("Tap a layer in the preview to edit it.") }
    }

    private func flipped(_ p: WritableKeyPath<Layer, CGFloat>) -> Binding<CGFloat> {
        let b = studio.binding(p, 1)
        return Binding(get: { 1 - b.wrappedValue }, set: { b.wrappedValue = 1 - $0 })
    }

    private func icon(_ n: String, _ label: String, _ a: @escaping () -> Void) -> some View {
        Button(action: a) { Image(systemName: n).foregroundColor(Halo.muted).frame(width: 40, height: 44).contentShape(Rectangle()) }.accessibilityLabel(label)
    }
}

struct AudioPanel: View {
    @ObservedObject var studio: Studio
    var body: some View {
        Card(title: "Microphone") {
            HStack(spacing: 12) {
                GeometryReader { g in
                    ZStack(alignment: .leading) {
                        Capsule().fill(Halo.high)
                        Capsule().fill(studio.micLevel > 0.9 ? Halo.live : studio.micLevel > 0.6 ? Halo.warn : Halo.good)
                            .frame(width: g.size.width * CGFloat(min(1, studio.micLevel)))
                    }
                }
                .frame(height: 8)
                Button { studio.micMuted.toggle() } label: {
                    Image(systemName: studio.micMuted ? "mic.slash.fill" : "mic.fill").foregroundColor(studio.micMuted ? Halo.live : Halo.text).frame(width: 44, height: 44)
                }
                .accessibilityLabel(studio.micMuted ? "Unmute" : "Mute")
            }
            Labeled(label: "Volume", value: Binding(get: { CGFloat(studio.micGain) }, set: { studio.micGain = Float($0) }), range: 0...2)
        }
    }
}

struct LivePanel: View {
    @ObservedObject var studio: Studio
    @ObservedObject var engine: StreamEngine
    @AppStorage("dest") private var dest = Destination.youtube
    @AppStorage("kbps") private var kbps = 4500
    @AppStorage("record") private var record = false
    @State private var server = ""
    @State private var key = ""

    var body: some View {
        let idle = engine.stats.state == .idle
        Group {
            Card(title: "Destination") {
                Chips(items: Destination.allCases, label: \.label, on: { dest == $0 }, pick: { dest = $0; load() })
                Note(dest.help)
                TextField("Server URL", text: $server).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled().textFieldStyle(.roundedBorder)
                SecureField("Stream key", text: $key).textContentType(.oneTimeCode).textFieldStyle(.roundedBorder)
            }
            Card(title: "Quality") {
                HStack(spacing: 8) {
                    ForEach(Resolution.allCases) { r in Chip(r.label, studio.format.resolution == r) { studio.format.resolution = r } }
                    ForEach([30, 60], id: \.self) { f in Chip("\(f) fps", studio.format.fps == f) { studio.format.fps = f } }
                }
                Labeled(label: "Video bitrate", value: Binding(get: { CGFloat(kbps) }, set: { kbps = Int($0 / 100) * 100 }), range: 1500...9000, format: "%.0f kbps", scale: 1)
                Note("Good values: 720p30 about 3000, 720p60 or 1080p30 about 4500, 1080p60 about 6000 to 9000. Your upload speed must be higher.")
                Toggle("Also save a recording to Photos", isOn: $record)
            }
        }
        .disabled(!idle).opacity(idle ? 1 : 0.5)
        .onAppear(perform: load)

        if !engine.stats.message.isEmpty { Text(engine.stats.message).font(.system(size: 14)).foregroundColor(engine.stats.state == .failed ? Halo.live : Halo.muted) }
        if engine.stats.state == .live { Text("Sending \(engine.stats.kbps) kbps · target \(engine.stats.targetKbps) kbps").font(.system(size: 14)).monospacedDigit() }
        if idle {
            let url = clean(server), k = clean(key), ok = !url.isEmpty && !k.isEmpty
            big(ok ? "GO LIVE" : "RECORD ONLY", Halo.live, .white) {
                UserDefaults.standard.set(url, forKey: "server_\(dest.rawValue)"); Keychain.set(dest.rawValue, k)
                engine.start(LiveConfig(server: ok ? url : nil, key: k, format: studio.format, kbps: kbps, record: record))
            }
            .disabled(!ok && !record).opacity(ok || record ? 1 : 0.4)
            Note("Keep Sajilo Live open while you stream. iPhone stops the camera when you leave the app.")
        } else {
            HStack {
                if engine.stats.state != .recording { Button("Reconnect") { engine.reconnect() }.buttonStyle(.bordered).controlSize(.large) }
                big("END", Halo.high, Halo.live) { engine.stop() }
            }
        }
    }

    private func clean(_ s: String) -> String {
        var t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        while t.hasSuffix("/") { t.removeLast() }
        return t
    }
    private func load() {
        server = UserDefaults.standard.string(forKey: "server_\(dest.rawValue)") ?? dest.server
        if server.isEmpty { server = dest.server }
        key = Keychain.get(dest.rawValue)
    }
    private func big(_ t: String, _ bg: Color, _ fg: Color, _ a: @escaping () -> Void) -> some View {
        Button(action: a) { Text(t).font(.system(size: 17, weight: .bold)).tracking(2).foregroundColor(fg).frame(maxWidth: .infinity, minHeight: 52).background(Capsule().fill(bg)) }.buttonStyle(.plain)
    }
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

/// The live picture with an editing layer on top: tap to select, drag to move, drag a corner to resize.
struct PreviewEditor: View {
    @ObservedObject var studio: Studio
    let inside: Bool
    private enum Grab { case none, move, corner(Int) }
    @State private var grab: Grab?
    @State private var start: Layer?
    @State private var zoomStart: CGFloat?

    var body: some View {
        GeometryReader { g in
            ZStack {
                PreviewLayer(layer: studio.preview)
                if let l = studio.current {
                    let r = CGRect(x: l.box.left * g.size.width, y: l.box.top * g.size.height, width: l.box.width * g.size.width, height: l.box.height * g.size.height)
                    Path(r).stroke(Halo.accent, style: StrokeStyle(lineWidth: 2, dash: inside ? [7, 5] : []))
                    if !inside {
                        ForEach(0..<4, id: \.self) { i in
                            Circle().fill(Halo.bg).overlay(Circle().stroke(Halo.accent, lineWidth: 3)).frame(width: 12, height: 12)
                                .position(x: i % 2 == 0 ? r.minX : r.maxX, y: i < 2 ? r.minY : r.maxY)
                        }
                    }
                }
            }
            .contentShape(Rectangle())
            .gesture(drag(g.size).simultaneously(with: MagnificationGesture()
                .onChanged { m in
                    guard inside, let l = studio.current else { return }
                    if zoomStart == nil { zoomStart = l.zoom }
                    let z = zoomStart! * m
                    studio.edit(l.id) { $0.zoom = min(8, max(1, z)) }
                }
                .onEnded { _ in zoomStart = nil }))
        }
    }

    private func drag(_ s: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { v in
                let p = CGPoint(x: v.startLocation.x / s.width, y: v.startLocation.y / s.height)
                if grab == nil {
                    start = studio.current
                    grab = Grab.none
                    if let b = start?.box {
                        let c = [CGPoint(x: b.left, y: b.top), CGPoint(x: b.right, y: b.top), CGPoint(x: b.left, y: b.bottom), CGPoint(x: b.right, y: b.bottom)]
                        if let i = c.firstIndex(where: { hypot(($0.x - p.x) * s.width, ($0.y - p.y) * s.height) < 28 }) { grab = .corner(i) }
                        else if b.contains(p) { grab = .move }
                    }
                }
                guard let l = start, hypot(v.translation.width, v.translation.height) > 4 else { return }
                let dx = v.translation.width / s.width, dy = v.translation.height / s.height
                if inside {
                    if zoomStart != nil { return }
                    studio.edit(l.id) {
                        $0.panX = min(1, max(-1, l.panX - 2 * dx / max(0.05, l.box.width) / l.zoom))
                        $0.panY = min(1, max(-1, l.panY - 2 * dy / max(0.05, l.box.height) / l.zoom))
                    }
                    return
                }
                var b = l.box
                let least: CGFloat = 0.06
                switch grab {
                case .move:
                    let x = min(1 - b.right, max(-b.left, dx)), y = min(1 - b.bottom, max(-b.top, dy))
                    b = NRect(b.left + x, b.top + y, b.right + x, b.bottom + y)
                case .corner(let i):
                    if i % 2 == 0 { b.left = min(b.right - least, max(0, b.left + dx)) } else { b.right = max(b.left + least, min(1, b.right + dx)) }
                    if i < 2 { b.top = min(b.bottom - least, max(0, b.top + dy)) } else { b.bottom = max(b.top + least, min(1, b.bottom + dy)) }
                default: return
                }
                studio.edit(l.id) { $0.box = b }
            }
            .onEnded { v in
                if hypot(v.translation.width, v.translation.height) <= 4 {
                    let p = CGPoint(x: v.location.x / s.width, y: v.location.y / s.height)
                    studio.selected = studio.scene.layers.last { $0.visible && $0.box.contains(p) }?.id
                }
                grab = nil; start = nil
            }
    }
}
