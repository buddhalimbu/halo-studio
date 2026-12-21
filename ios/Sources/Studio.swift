import AVFoundation
import SwiftUI

enum Destination: String, CaseIterable, Identifiable {
    case youtube, facebook, tiktok, custom
    var id: String { rawValue }
    var label: String { ["youtube": "YouTube", "facebook": "Facebook", "tiktok": "TikTok", "custom": "Custom"][rawValue]! }
    var server: String {
        switch self {
        case .youtube: return "rtmps://a.rtmps.youtube.com/live2"
        case .facebook: return "rtmps://live-api-s.facebook.com:443/rtmp"
        default: return ""
        }
    }
    var help: String {
        switch self {
        case .youtube: return "YouTube Studio > Create > Go live > Stream: copy the stream key."
        case .facebook: return "Facebook > Live video > Streaming software: copy the stream key."
        case .tiktok: return "TikTok gives a server URL and stream key only to accounts with LIVE streaming-software access. Paste both."
        case .custom: return "Any rtmp:// or rtmps:// server URL and key."
        }
    }
}

/// Stream keys are passwords, so they live in the phone's Keychain.
enum Keychain {
    private static func query(_ k: String) -> [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: "streamkeys", kSecAttrAccount: k] }
    static func get(_ k: String) -> String {
        var q = query(k); q[kSecReturnData] = true
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return "" }
        return String(decoding: d, as: UTF8.self)
    }
    static func set(_ k: String, _ v: String) {
        SecItemDelete(query(k) as CFDictionary)
        if v.isEmpty { return }
        var q = query(k); q[kSecValueData] = Data(v.utf8)
        SecItemAdd(q as CFDictionary, nil)
    }
}

/// Everything that runs while the studio is open.
@MainActor
final class Studio: ObservableObject {
    let compositor = Compositor()
    let capture = Capture()
    let engine = StreamEngine()
    let preview = AVSampleBufferDisplayLayer()
    private let mic = MicLevel()

    @Published var scene = Presets.all[0] { didSet { sceneChanged(oldValue) } }
    @Published var selected: String? = "main"
    @Published var input = MainInput.backCamera { didSet { if input != oldValue { compositor.set(SourceID.main, nil); setup() } } }
    @Published var faceBack = false { didSet { setup() } }
    @Published var format = OutputFormat() { didSet { if format != oldValue { compositor.start(format); if format.fps != oldValue.fps { setup() } } } }
    @Published var status: [String: SourceStatus] = [:]
    @Published var denied = false
    @Published var micGain: Float = 1 { didSet { mic.gain = micMuted ? 0 : micGain } }
    @Published var micMuted = false { didSet { mic.gain = micMuted ? 0 : micGain } }
    @Published var micLevel: Float = 0
    private var texts = 0
    private var ready = false
    private var levels: Timer?

    var current: Layer? { scene.layers.first { $0.id == selected } }

    init() {
        preview.videoGravity = .resizeAspect
        compositor.set(SourceID.banner, TextBanner.render("LIVE NOW", "Sources > Choose banner image"))
        let compositor = compositor, engine = engine, preview = preview, mic = mic
        capture.onVideo = { compositor.set($0, $1) }
        capture.onAudio = { mic.process($0); engine.push(audio: $0) }
        capture.onStatus = { [weak self] id, s in MainActor.assumeIsolated { self?.status[id] = s } }
        compositor.onFrame = { sample, pixels, time in
            if let a = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(a) > 0 {
                let d = unsafeBitCast(CFArrayGetValueAtIndex(a, 0), to: CFMutableDictionary.self)
                CFDictionarySetValue(d, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
            }
            if preview.status == .failed { preview.flush() }
            preview.enqueue(sample)
            engine.push(video: sample, pixels: pixels, at: time)
        }
        compositor.set(scene: scene)
        compositor.start(format)
        levels = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { if let s = self { let v = s.mic.level; if abs(v - s.micLevel) > 0.01 { s.micLevel = v } } }
        }
    }

    func open() async {
        #if targetEnvironment(simulator)
        let env = ProcessInfo.processInfo.environment
        if let i = env["SAJILO_PRESET"].flatMap(Int.init) { apply(Presets.all[i]) }
        ready = true; setup()
        if let u = env["SAJILO_TEST_SERVER"] { engine.start(LiveConfig(server: u, key: "test", format: format, kbps: 2500, record: false)) }
        #else
        let cam = await AVCaptureDevice.requestAccess(for: .video), mic = await AVCaptureDevice.requestAccess(for: .audio)
        denied = !cam || !mic
        ready = true; setup()
        #endif
    }

    func setup() {
        guard ready else { return }
        status = [:]
        let used = Set(scene.layers.map(\.source))
        capture.configure(main: input, faceBack: faceBack, fps: format.fps, needsMain: used.contains(SourceID.main), needsFace: used.contains(SourceID.facecam))
    }

    private func sceneChanged(_ old: StudioScene) {
        compositor.set(scene: scene)
        if format.canvas != scene.canvas { format.canvas = scene.canvas }
        if Set(old.layers.map(\.source).filter { $0 != SourceID.banner && !$0.hasPrefix("text") }) != Set(scene.layers.map(\.source).filter { $0 != SourceID.banner && !$0.hasPrefix("text") }) { setup() }
    }

    // MARK: Editing

    func apply(_ s: StudioScene) { scene = s; selected = s.layers.first?.id }

    func edit(_ id: String?, _ f: (inout Layer) -> Void) {
        guard let i = scene.layers.firstIndex(where: { $0.id == id }) else { return }
        f(&scene.layers[i])
    }

    func binding<T>(_ path: WritableKeyPath<Layer, T>, _ fallback: T) -> Binding<T> {
        Binding(get: { self.current?[keyPath: path] ?? fallback }, set: { v in self.edit(self.selected) { $0[keyPath: path] = v } })
    }

    func setImage(_ data: Data, as id: String) {
        guard let ui = UIImage(data: data) else { return }
        // Large photos are made smaller, and turned upright.
        let k = min(1, 1920 / max(ui.size.width, ui.size.height))
        let size = CGSize(width: ui.size.width * k, height: ui.size.height * k)
        let f = UIGraphicsImageRendererFormat(); f.scale = 1
        let small = UIGraphicsImageRenderer(size: size, format: f).image { _ in ui.draw(in: CGRect(origin: .zero, size: size)) }
        guard let cg = small.cgImage else { return }
        compositor.set(id, CIImage(cgImage: cg, options: [.colorSpace: NSNull()]))
        if id == SourceID.banner { edit("banner") { $0.visible = true } }
        else { status[id] = SourceStatus(state: .connected, device: "Photo", width: cg.width, height: cg.height) }
    }

    func addText(_ t: String) {
        texts += 1
        let id = "text-\(texts)"
        compositor.set(id, TextBanner.render(t, transparent: true))
        scene.layers.append(Layer(id: id, name: "Text: \(t)", source: id, box: NRect(0.05, 0.05, 0.55, 0.15), fit: .fit))
        selected = id
    }

    func remove(_ id: String) {
        scene.layers.removeAll { $0.id == id }
        compositor.set(id, nil)
        if selected == id { selected = nil }
    }

    func pause() { compositor.stop(); capture.stop() }
    func resume() { if ready { compositor.start(format); capture.resume() } }
}

/// Microphone volume and level meter.
final class MicLevel: @unchecked Sendable {
    private let lock = NSLock()
    private var _gain: Float = 1, _level: Float = 0
    var gain: Float { get { lock.withLock { _gain } } set { lock.withLock { _gain = newValue } } }
    var level: Float { lock.withLock { _level } }

    /// Changes the samples in place, so the stream and the recording both get the result.
    func process(_ s: CMSampleBuffer) {
        guard let b = CMSampleBufferGetDataBuffer(s), let d = CMSampleBufferGetFormatDescription(s),
              let f = CMAudioFormatDescriptionGetStreamBasicDescription(d)?.pointee else { return }
        var n = 0, total = 0
        var p: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(b, atOffset: 0, lengthAtOffsetOut: &n, totalLengthOut: &total, dataPointerOut: &p) == noErr, let p, n == total else { return }
        let g = gain
        var peak: Float = 0
        if f.mFormatFlags & kAudioFormatFlagIsFloat != 0, f.mBitsPerChannel == 32 {
            p.withMemoryRebound(to: Float.self, capacity: n / 4) { x in
                for i in 0..<(n / 4) { let v = max(-1, min(1, x[i] * g)); x[i] = v; peak = max(peak, abs(v)) }
            }
        } else if f.mBitsPerChannel == 16 {
            p.withMemoryRebound(to: Int16.self, capacity: n / 2) { x in
                for i in 0..<(n / 2) { let v = max(-32767, min(32767, Float(x[i]) * g)); x[i] = Int16(v); peak = max(peak, abs(v) / 32767) }
            }
        }
        lock.withLock { _level = max(peak, _level * 0.8) }
    }
}
