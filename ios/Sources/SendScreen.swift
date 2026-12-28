import Network
import ReplayKit
import SwiftUI

/// This phone as the game phone: picks a studio and a quality, and hands them to the screen broadcast.
@MainActor
final class SendModel: ObservableObject {
    @Published private(set) var found: [String] = []
    @Published private(set) var state: SendState?
    @Published private(set) var blocked = false
    @Published var plan: SendPlan { didSet { UserDefaults.standard.set(try? JSONEncoder().encode(plan), forKey: "sendPlan"); share() } }
    /// nil = automatic.
    @Published var picked: SendLevel? { didSet { UserDefaults.standard.set(picked?.rawValue, forKey: "sendLevel"); plan.level = picked ?? .automatic } }
    @Published var address = "" { didSet { UserDefaults.standard.set(address, forKey: "sendAddress"); readAddress() } }
    private var browser: NWBrowser?, server: NWListener?, watch: Task<Void, Never>?
    private let box = PlanBox()

    /// What the broadcast is given; read from the network queue.
    private final class PlanBox: @unchecked Sendable {
        private let lock = NSLock(); private var d = Data()
        var data: Data { get { lock.withLock { d } } set { lock.withLock { d = newValue } } }
    }

    init() {
        let s = UserDefaults.standard
        plan = s.data(forKey: "sendPlan").flatMap { try? JSONDecoder().decode(SendPlan.self, from: $0) } ?? SendPlan()
        picked = SendLevel(rawValue: s.string(forKey: "sendLevel") ?? "")
        address = s.string(forKey: "sendAddress") ?? ""
        plan.level = picked ?? .automatic
        plan.name = UIDevice.current.name
        #if targetEnvironment(simulator)
        if let a = ProcessInfo.processInfo.environment["SAJILO_STUDIO"] { address = a; useAddress() }
        #endif
        share()
    }

    private func share() { box.data = (try? JSONEncoder().encode(plan)) ?? Data() }

    var sending: Bool { state.map { $0.phase != .failed } ?? false }
    var chosen: Bool { plan.service != nil || plan.host != nil }

    func open() {
        guard watch == nil else { return }
        watch = Task { [weak self] in
            while !Task.isCancelled {
                self?.listen()
                let s = await Inside.ask(Inside.state, SendState.self)
                if self?.state != s { self?.state = s }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
        browse()
        #if targetEnvironment(simulator)
        if let t = ProcessInfo.processInfo.environment["SAJILO_PRETEND"] {
            let g = PretendGame(); game = g
            Task { try? await Task.sleep(nanoseconds: 3_000_000_000); g.start(quiet: t == "quiet") }
        }
        #endif
    }
    #if targetEnvironment(simulator)
    private var game: PretendGame?
    #endif

    /// iOS closes these while the app is in the background, so they are opened again when needed.
    private func listen() {
        if let s = server { switch s.state { case .failed, .cancelled: server = nil; default: break } }
        if server == nil { let box = box; server = Inside.serve(Inside.plan, on: .global()) { box.data } }
    }

    func browse() {
        browser?.cancel()
        let b = NWBrowser(for: .bonjour(type: "_halomirror._tcp", domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] r, _ in
            let names = r.compactMap { if case .service(let n, _, _, _) = $0.endpoint { return n } else { return nil } }.sorted()
            MainActor.assumeIsolated {
                guard let self else { return }
                self.found = names
                if !self.chosen, let n = names.first { self.pick(n) }
            }
        }
        b.stateUpdateHandler = { [weak self] s in
            MainActor.assumeIsolated { if case .waiting(let e) = s, case .dns(let c) = e, c == -65570 { self?.blocked = true } else if case .ready = s { self?.blocked = false } }
        }
        b.start(queue: .main); browser = b
    }

    func close() { watch?.cancel(); watch = nil; browser?.cancel(); browser = nil; server?.cancel(); server = nil }

    func pick(_ name: String) { plan.service = name; plan.host = nil }
    func useAddress() { readAddress(always: true) }

    private func readAddress(always: Bool = false) {
        guard always || plan.host != nil else { return }
        let p = address.trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard let h = p.first else { plan.host = nil; return }
        plan.host = String(h); plan.port = p.count > 1 ? UInt16(p[1]) ?? 47800 : 47800; plan.service = nil
    }
}

struct SendScreen: View {
    @StateObject private var m = SendModel()
    @Environment(\.scenePhase) private var phase
    @State private var scanning = false
    @State private var note = ""
    let done: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("Send this \(UIDevice.current.model)'s screen").font(.system(size: 20, weight: .bold)).fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    Button("Close") { done() }.buttonStyle(.bordered).disabled(m.sending)
                }
                Note("This is the game phone. On the streaming phone (Android or iPhone), open Sajilo Live and pick \"Phone (Wi-Fi)\" as the game input. Keep both phones on the same Wi-Fi.")
                if let s = m.state { status(s) }
                Head("1. Pick the streaming phone")
                if m.blocked { Text("Turn on Local Network for Sajilo Live in Settings, so it can find the streaming phone.").font(.system(size: 14)).foregroundColor(Look.amber) }
                if !m.sending {
                    if scanning {
                        Note("Point the camera at the QR code on the streaming phone.")
                        QrScanner(found: scanned) { note = $0; scanning = false }.frame(height: 280).clipShape(RoundedRectangle(cornerRadius: 14))
                        Button("Cancel scanning") { scanning = false }.buttonStyle(.bordered)
                    } else { Button { note = ""; scanning = true } label: { Label("Scan QR code", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity, minHeight: 32) }.buttonStyle(.bordered) }
                    if !note.isEmpty { Text(note).font(.system(size: 14)).foregroundColor(Look.amber) }
                }
                if m.found.isEmpty { Note("Looking on this Wi-Fi… It shows here when Sajilo Live is open there.") }
                Group {
                    ForEach(m.found, id: \.self) { n in choice(n, m.plan.service == n) { m.pick(n) } }
                    if let s = m.plan.service, !m.found.contains(s) { choice(s + " (not found right now)", true) {} }
                    HStack {
                        TextField("Not listed? Type 192.168.1.20", text: $m.address).textFieldStyle(.roundedBorder).keyboardType(.numbersAndPunctuation).autocorrectionDisabled()
                        Chip("Use", m.plan.host != nil) { m.useAddress() }
                    }
                    Head("2. Quality")
                    Row {
                        Chip("Automatic", m.picked == nil) { m.picked = nil }
                        ForEach(SendLevel.allCases) { l in Chip(l == .light ? "Light (\(l.label))" : l.label, m.picked == l) { m.picked = l } }
                    }
                    Note((m.picked == nil ? "This phone starts at \(SendLevel.automatic.label). " : "") + "If the game feels slow, pick Light. The quality also goes down by itself when the phone gets hot or the Wi-Fi is slow, and comes back later.")
                    Toggle("Send game sound", isOn: $m.plan.sound)
                }.disabled(m.sending)
                Head(m.sending ? "Stop" : "3. Start")
                BroadcastButton(title: m.sending ? "Stop sending" : "Start sending").frame(height: 52)
                    .disabled(!m.chosen && !m.sending).opacity(m.chosen || m.sending ? 1 : 0.4)
                Note("iPhone asks once more: tap Start Broadcast, then open your game. Your whole screen is sent, so hide private things and turn on Do Not Disturb.")
                Note("You hear the game on this phone as usual. Use earphones here, so the streaming phone's mic doesn't pick the game up a second time.")
                Note("Don't use Screen Mirroring at the same time: it moves the sound off this phone.")
            }
            .padding(16)
        }
        .background(Look.bg.ignoresSafeArea()).foregroundColor(Look.text).preferredColorScheme(.dark).tint(Look.red)
        .onAppear { m.open() }.onDisappear { m.close() }
        .onChange(of: phase) { if $0 == .active { m.browse() } }
        .interactiveDismissDisabled()
    }

    private func scanned(_ t: String) {
        guard scanning else { return }
        guard let c = PairCode(t), let a = c.best else { note = "That isn't a Sajilo Live code. Open the code on the streaming phone: Sources, Phone (Wi-Fi), Show QR code."; return }
        scanning = false
        m.address = "\(a.host):\(a.port)"; m.useAddress()
        note = "Ready to send to \(c.name.isEmpty ? a.host : c.name). Tap Start sending."
    }

    private func status(_ s: SendState) -> some View {
        Box {
            Text(s.message).fontWeight(.semibold).foregroundColor(s.phase == .sending ? Look.green : s.phase == .failed ? Look.red : Look.amber)
            if s.width > 0 { Note("\(String(s.width)) × \(String(s.height)), up to \(s.level.fps) fps" + (s.lowered.isEmpty ? "" : ". Lowered for now because \(s.lowered)")) }
            switch s.sound {
            case .on: Note("Game sound: sending")
            case .silent: Note("Game sound: silent. Start the game; if it stays silent, this game blocks sound sharing. Use Speaker mode on the streaming phone.")
            case .off: Note("Game sound: turned off")
            }
        }
    }

    private func choice(_ t: String, _ on: Bool, _ a: @escaping () -> Void) -> some View {
        Button(action: a) {
            HStack { Text(t).multilineTextAlignment(.leading); Spacer(); if on { Image(systemName: "checkmark").foregroundColor(Look.red) } }
                .padding(12).background(RoundedRectangle(cornerRadius: 12).fill(Look.card)).overlay(RoundedRectangle(cornerRadius: 12).stroke(on ? Look.red : Look.line)).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }
}

/// Apple's own broadcast button, the only one allowed to start sending the screen, drawn to look like the app's.
struct BroadcastButton: UIViewRepresentable {
    let title: String
    @Environment(\.isEnabled) private var enabled

    final class Host: UIView {
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 300, height: 52)), label = UILabel()
        override init(frame: CGRect) {
            super.init(frame: frame)
            backgroundColor = argb(0xFFFF4D5A); layer.cornerRadius = 14; clipsToBounds = true
            label.textAlignment = .center; label.font = .systemFont(ofSize: 17, weight: .bold); label.textColor = argb(0xFF0E1014)
            label.isUserInteractionEnabled = false
            picker.showsMicrophoneButton = false
            picker.preferredExtension = Self.broadcast
            addSubview(picker); addSubview(label)
        }
        required init?(coder: NSCoder) { nil }
        override func layoutSubviews() {
            super.layoutSubviews()
            picker.frame = bounds; label.frame = bounds
            for case let b as UIButton in picker.subviews { b.frame = picker.bounds; b.setImage(nil, for: .normal); b.setImage(nil, for: .highlighted); b.accessibilityLabel = label.text }
        }
        /// The broadcast's real id. Tools that install the app often change it, so it is read from the app itself.
        static let broadcast: String? = {
            guard let u = Bundle.main.builtInPlugInsURL, let f = (try? FileManager.default.contentsOfDirectory(at: u, includingPropertiesForKeys: nil))?.first(where: { $0.pathExtension == "appex" }) else { return nil }
            return Bundle(url: f)?.bundleIdentifier
        }()
    }

    func makeUIView(context: Context) -> Host { Host() }
    func updateUIView(_ v: Host, context: Context) { v.label.text = title; v.isUserInteractionEnabled = enabled; v.setNeedsLayout() }
}

#if targetEnvironment(simulator)
/// The virtual iPhone can't share its screen, so the cloud check gives the real sending code a pretend game:
/// a phone held sideways (a red bar along the game's top edge) with a 660 Hz tone in the form iOS uses.
final class PretendGame: @unchecked Sendable {
    private let job = SendJob(), pictures = DispatchQueue(label: "pretend.video"), tones = DispatchQueue(label: "pretend.audio")
    private var timers: [DispatchSourceTimer] = [], frames: [CMSampleBuffer] = [], i = 0, sent = 0

    func start(quiet: Bool) {
        job.start { print("gave up:", $0) }
        pictures.async { [self] in
            for n in 0..<8 { if let s = Self.picture(n) { frames.append(s) } }
            repeating(pictures, 1 / 60) { [self] in i += 1; job.sender?.video(frames[i % frames.count]) }
        }
        repeating(tones, 1024 / 44100) { [self] in
            let pcm = (0..<2048).map { Int16(quiet ? 0 : sin(Double(sent + $0 / 2) * 2 * .pi * 660 / 44100) * 8000).bigEndian }
            sent += 1024
            var a = AudioStreamBasicDescription(mSampleRate: 44100, mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagIsBigEndian | kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked,
                                                mBytesPerPacket: 4, mFramesPerPacket: 1, mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
            var f: CMAudioFormatDescription?
            CMAudioFormatDescriptionCreate(allocator: nil, asbd: &a, layoutSize: 0, layout: nil, magicCookieSize: 0, magicCookie: nil, extensions: nil, formatDescriptionOut: &f)
            if let f, let s = Pcm.sample(pcm, f, frames: 1024, at: CMClockGetTime(CMClockGetHostTimeClock())) { job.sender?.sound(s) }
        }
    }

    private func repeating(_ q: DispatchQueue, _ every: Double, _ f: @escaping () -> Void) {
        let t = DispatchSource.makeTimerSource(queue: q)
        t.schedule(deadline: .now(), repeating: every); t.setEventHandler(handler: f); t.resume(); timers.append(t)
    }

    private static func picture(_ n: Int) -> CMSampleBuffer? {
        let w = 1170, h = 2532
        var b: CVPixelBuffer?
        CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
        guard let b else { return nil }
        CVPixelBufferLockBaseAddress(b, [])
        if let c = CGContext(data: CVPixelBufferGetBaseAddress(b), width: w, height: h, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(b),
                             space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
            var g = SystemRandomNumberGenerator()
            for y in stride(from: 0, to: h, by: 12) { for x in stride(from: 0, to: w, by: 12) {
                c.setFillColor(red: .random(in: 0...0.6, using: &g), green: .random(in: 0.2...0.8, using: &g), blue: .random(in: 0.2...1, using: &g), alpha: 1)
                c.fill(CGRect(x: x, y: y, width: 12, height: 12))
            } }
            c.setFillColor(red: 1, green: 0, blue: 0, alpha: 1); c.fill(CGRect(x: 0, y: 0, width: 160, height: h))
            c.setFillColor(red: 1, green: 1, blue: 1, alpha: 1); c.fill(CGRect(x: 400, y: 200 + n * 200, width: 300, height: 300))
        }
        CVPixelBufferUnlockBaseAddress(b, [])
        var f: CMVideoFormatDescription?, s: CMSampleBuffer?
        CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: b, formatDescriptionOut: &f)
        var t = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: .zero, decodeTimeStamp: .invalid)
        guard let f else { return nil }
        CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: b, formatDescription: f, sampleTiming: &t, sampleBufferOut: &s)
        if let s { CMSetAttachment(s, key: RPVideoSampleOrientationKey as CFString, value: CGImagePropertyOrientation.right.rawValue as NSNumber, attachmentMode: kCMAttachmentMode_ShouldPropagate) }
        return s
    }
}
#endif
