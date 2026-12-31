import AVFoundation
import SwiftUI

enum Cover: String, CaseIterable, Identifiable {
    case starting = "Stream starting soon", back = "Be right back"
    var id: String { rawValue }
}

/// Everything the studio owns: the scene, the inputs, the mixer and the broadcast.
@MainActor
final class Studio: ObservableObject {
    let compositor = Compositor()
    let capture = Capture()
    let mirror = MirrorReceiver()
    let mixer = Mixer()
    let broadcast = Broadcast()
    let chat = ChatHub()
    let preview = AVSampleBufferDisplayLayer()
    private let saved = UserDefaults.standard

    @Published private(set) var scene = Presets.all[0]
    @Published var selected: String?
    @Published private(set) var format = OutputFormat()
    @Published private(set) var layouts: [StudioScene] = []
    @Published private(set) var input = GameInput.android
    @Published private(set) var gameStatus = SourceStatus()
    @Published private(set) var faceStatus = SourceStatus()
    @Published private(set) var cameraOn = true
    @Published private(set) var faceBack = false
    @Published private(set) var facecamTurn = 0
    @Published private(set) var hasFacePhoto = false
    @Published private(set) var voiceDelay = 0
    @Published private(set) var cover: Cover?
    @Published private(set) var chatOnStream = false
    @Published var destinations: [Destination] = [] { didSet { if ready { saveDestinations() } } }
    @Published var denied = false
    /// This phone is the game phone now, so the studio rests: camera, mic and receiving are off.
    @Published private(set) var sendOpen = false
    @Published private(set) var speakerMode = UserDefaults.standard.bool(forKey: "speakerMode")
    private var look = UserDefaults.standard.data(forKey: "look").flatMap { try? JSONDecoder().decode(FaceLook.self, from: $0) } ?? FaceLook()
    @Published private(set) var hasFaceFrame = false
    private let banner: MovingBanner
    /// The chosen banner is an MP4 or a moving GIF.
    @Published private(set) var bannerMoves = false
    /// The switch: off shows its first picture and saves battery.
    @Published var bannerMoving = UserDefaults.standard.object(forKey: "bannerMoving") as? Bool ?? true { didSet { saved.set(bannerMoving, forKey: "bannerMoving"); playBanner() } }
    @Published var bannerNote: String?
    /// The facecam is big for a while. `scene` stays the user's own layout all the time.
    @Published private(set) var full: FullNow?
    @Published var fullSettings = FullSettings.load(.standard) { didSet { fullSettings.save(saved); compositor.set(fullSettings.look) } }
    /// How the person is cut out of a green cloth. Kept beside the layouts, so none of them changes.
    @Published var cloth = GreenCloth.load(.standard) { didSet { cloth.save(saved); compositor.set(cloth) } }
    @Published private(set) var clothNote: String?
    private var fullWatch: Timer?, gameWasWide = false
    private var ready = false, shapeSeen: CGFloat = 0, chatBox: NRect?, chatDrawn = Date.distantPast
    private var clock: Timer?

    private static let folder: URL = {
        let u = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("pictures")
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    init() {
        let shown = compositor
        banner = MovingBanner { shown.setImage(SourceID.banner, $0) }
        preview.videoGravity = .resizeAspect
        let compositor = compositor, engine = broadcast.engine, preview = preview, mixer = mixer
        capture.onNormalPart = { compositor.setNormalPart($0) }
        capture.onVideo = { compositor.setFrame($0, $1) }
        capture.onAudio = { mixer.pushMic($0) }
        capture.onStatus = { [weak self] id, s in
            MainActor.assumeIsolated {
                guard let self else { return }
                if id == SourceID.facecam { self.faceStatus = self.cameraOn ? s : SourceStatus(message: "Camera off") }
                else if self.input == .backCamera || self.input == .card { self.gameStatus = s }
            }
        }
        mirror.onVideo = { compositor.setFrame(SourceID.game, $0) }
        mirror.onSound = { mixer.pushGame($0) }
        mirror.onGone = { compositor.clear(SourceID.game); mixer.game.clear() }
        mirror.onStatus = { [weak self] s in MainActor.assumeIsolated { if self?.input == .android { self?.gameStatus = s } } }
        mixer.onBlock = { engine.push($0, $1) }
        compositor.onFrame = { sample, pixels, time in
            engine.push(pixels, time)
            if let a = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(a) > 0 {
                let d = unsafeBitCast(CFArrayGetValueAtIndex(a, 0), to: CFMutableDictionary.self)
                CFDictionarySetValue(d, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(), Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
            }
            if preview.status == .failed { preview.flush() }
            preview.enqueue(sample)
        }
        chat.onNew = { [weak self] in self?.drawChat() }

        facecamTurn = saved.integer(forKey: "facecamTurn2")
        input = GameInput(rawValue: saved.string(forKey: "game") ?? "") ?? .android
        if !GameInput.available.contains(input) { input = .android }
        layouts = saved.data(forKey: "layouts").flatMap { try? JSONDecoder().decode([StudioScene].self, from: $0) } ?? []
        destinations = Platform.allCases.map { p in
            Destination(platform: p, server: saved.string(forKey: "server_\(p.rawValue)") ?? p.server, key: Keychain.get("key_\(p.rawValue)"), enabled: saved.bool(forKey: "on_\(p.rawValue)"))
        }
        restorePictures()
        bannerMoves = MovingBanner.file(in: Self.folder) != nil
        if look != FaceLook() { scene.edit(SourceID.facecam) { $0.frame = look.frame } }
        setScene(scene)
        compositor.set(cloth)
        compositor.start(format)
        clock = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.followShape() } }
    }

    func open() async {
        #if targetEnvironment(simulator)
        if ProcessInfo.processInfo.environment["SAJILO_SEND"] != nil {
            let bad = SendTuner.selfTest(), id = BroadcastButton.Host.broadcast ?? "none"
            try? "quality steps: \(bad.isEmpty ? "ok" : bad.joined(separator: ", "))\nbroadcast: \(id)\n".write(to: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("send.txt"), atomically: true, encoding: .utf8)
            ready = true; openSend(); return
        }
        begin()
        await runTest()
        #else
        // The game phone's app was closed by iOS and opened again while its screen is still being sent.
        if await Inside.ask(Inside.state, SendState.self) != nil { ready = true; openSend(); return }
        let cam = await AVCaptureDevice.requestAccess(for: .video), mic = await AVCaptureDevice.requestAccess(for: .audio)
        denied = !cam || !mic
        begin()
        #endif
    }

    private func begin() {
        ready = true
        if speakerMode { mixer.game.muted = true }
        mixer.start()
        apply(input)
        configure()
    }

    #if targetEnvironment(simulator)
    /// The cloud check picks a layout, a tab and test servers through these.
    private func runTest() async {
        let env = ProcessInfo.processInfo.environment
        if let i = env["SAJILO_PRESET"].flatMap(Int.init) { setScene(Presets.all[i]) }
        if env["SAJILO_720"] != nil { setFormat { $0.resolution = .hd } }
        setSpeakerMode(env["SAJILO_SPEAKER"] != nil)
        if let id = env["SAJILO_SELECT"] { selected = id }
        if let n = env["SAJILO_FRAME"].flatMap(FrameStyle.init(rawValue:)) {
            edit(SourceID.facecam) {
                $0.frame = FacecamFrame(style: n, tagOn: env["SAJILO_TAG"] != nil, tag: "Name tag")
                if env["SAJILO_LOUD"] != nil { $0.frame.color = 0xFFFFD600; $0.frame.size = 1.6; $0.frame.speed = .fast }
                if n.round { $0.shape = .circle } else if $0.shape == .rectangle { $0.shape = .rounded }
                $0.box = $0.frame.movedIn($0.box, canvas: CGSize(width: format.canvas == .landscape ? 1920 : 1080, height: format.canvas == .landscape ? 1080 : 1920))
            }
            // What 0.7.1 saved must still open: its frames are gone, the name tag stays.
            let old = try? JSONDecoder().decode(FaceLook.self, from: Data(#"{"frame":{"style":"gold","color":4294967295,"size":1.5,"animated":false,"tagOn":true,"tag":"Me","rainbow":false,"corners":"own","dots":true,"color2":1},"beauty":{"smooth":1}}"#.utf8)).frame
            let new = (try? JSONEncoder().encode(scene)).flatMap { try? JSONDecoder().decode(StudioScene.self, from: $0) }
            try? "frame shader: \(LineFrames.kernel == nil ? "FAILED" : "ok")\nold settings: \(old?.style == FrameStyle.none && old?.color == nil && old?.size == 1 && old?.tag == "Me" && old?.tagOn == true ? "ok" : "FAILED")\nnew settings: \(new == scene ? "ok" : "FAILED")\nheld position: \(HeldPosition.selfTest().isEmpty ? "ok" : "FAILED \(HeldPosition.selfTest())")\n".write(to: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("look.txt"), atomically: true, encoding: .utf8)
        }
        if let n = env["SAJILO_CLOTH"].flatMap(ClothLine.init(rawValue:)) {
            let before = scene
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            cloth = GreenCloth(line: n); setCloth(on: true)
            for _ in 0..<40 where cloth.color == GreenCloth.cloth { try? await Task.sleep(nanoseconds: 250_000_000) }
            let bad = GreenCloth.selfTest()
            let u = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("cloth.txt")
            let line = "\(n.rawValue): self test \(bad.isEmpty ? "ok" : "FAILED \(bad)"), found \(String(cloth.color, radix: 16)), \(clothNote ?? "no problem"), layout \(scene == before ? "same" : "CHANGED")\n"
            try? (((try? String(contentsOf: u, encoding: .utf8)) ?? "") + line).write(to: u, atomically: true, encoding: .utf8)
        } else if cloth.on { setCloth(on: false) }
        if let f = env["SAJILO_BANNER"] {
            bannerMoving = env["SAJILO_BANNER_OFF"] == nil
            addBanner((try? Data(contentsOf: URL(fileURLWithPath: f))) ?? Data())
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            let kept = MovingBanner.file(in: Self.folder)?.lastPathComponent ?? "still"
            let line = "\(URL(fileURLWithPath: f).lastPathComponent) moving \(bannerMoving): kept \(kept), \(banner.shown) pictures, \(banner.rounds) rounds, \(bannerNote ?? "no problem")\n"
            let u = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("banner.txt")
            try? (((try? String(contentsOf: u, encoding: .utf8)) ?? "") + line).write(to: u, atomically: true, encoding: .utf8)
        }
        if env["SAJILO_CHAT"] != nil {
            setChatOnStream(true)
            chat.add([ChatMessage(platform: "YouTube", author: "Sita", text: "Namaste dai! Great game", id: "1"), ChatMessage(platform: "Facebook", author: "Ram", text: "Rank push today?", id: "2")], speak: false)
        }
        if let f = env["SAJILO_FULL"] {
            // Opens and closes it many times: the layout must be the same afterwards.
            fullSettings = FullSettings(style: f == "side" ? .side : f == "framed" ? .framed : .screen, seconds: 5, onLive: false, untilGame: env["SAJILO_GAME"] != nil, bar: env["SAJILO_BAR"].flatMap(BannerMove.init(rawValue:)) ?? .top)
            if let x = env["SAJILO_FORMAT"].flatMap(FaceFormat.init(rawValue:)) { fullSettings.look.format = x }
            if let x = env["SAJILO_FILL"].flatMap(Double.init) { fullSettings.look.fill = x }
            if let x = env["SAJILO_MOVE"].flatMap(Double.init) { fullSettings.look.move = x }
            if env["SAJILO_BAR"] != nil { try? await Task.sleep(nanoseconds: 5_000_000_000) }
            let before = scene; var closed = true
            for _ in 0..<(env["SAJILO_FORMAT"] == nil ? 5 : 1) {
                showFull(); try? await Task.sleep(nanoseconds: 300_000_000); hideFull()
                try? await Task.sleep(nanoseconds: env["SAJILO_BAR"] != nil ? 2_000_000_000 : 1_000_000_000); closed = closed && !compositor.isFull
            }
            for _ in 0..<60 where env["SAJILO_WAIT"] != nil && compositor.aspect(SourceID.game, trimmed: false) == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
            if env["SAJILO_WAIT"] != nil { fullSettings.seconds = 15; try? await Task.sleep(nanoseconds: 4_000_000_000) }
            if env["SAJILO_GAME"] != nil { fullSettings.seconds = 300 }
            if env["SAJILO_FORMAT"] != nil { fullSettings.seconds = 120 }
            showFull(); let began = Compositor.now
            while full != nil, Compositor.now - began < 60 { try? await Task.sleep(nanoseconds: 200_000_000) }
            let took = Compositor.now - began
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            let line = "full \(f)\(env["SAJILO_GAME"] != nil ? " game" : ""): self test \(FullFace.selfTest().isEmpty ? "ok" : "FAILED \(FullFace.selfTest())"), back after \(Int(took.rounded())) s of \(fullSettings.seconds), closed \(closed && !compositor.isFull), layout \(scene == before ? "same" : "CHANGED")\n"
            let u = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("full.txt")
            try? (((try? String(contentsOf: u, encoding: .utf8)) ?? "") + line).write(to: u, atomically: true, encoding: .utf8)
        }
        if let c = env["SAJILO_COVER"].flatMap(Int.init) { setCover(Cover.allCases[c]) }
        if let u = env["SAJILO_SERVERS"] {
            for _ in 0..<120 where compositor.aspect(SourceID.game, trimmed: false) == nil { try? await Task.sleep(nanoseconds: 500_000_000) }
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            let list = zip(Platform.allCases, u.split(separator: ",")).map { Destination(platform: $0, server: String($1), key: "test", enabled: true) }
            _ = broadcast.start(format, bitrate: 4_000_000, to: list, record: true)
            try? await Task.sleep(nanoseconds: 16_000_000_000)
            broadcast.stop()
        }
    }
    #endif

    private func configure() {
        guard ready else { return }
        capture.configure(input: input, face: cameraOn, faceBack: faceBack, fps: format.fps)
        if !cameraOn { compositor.clear(SourceID.facecam) }
    }

    // MARK: Inputs

    func select(_ i: GameInput) {
        guard i != input else { return }
        let old = input
        input = i
        saved.set(i.rawValue, forKey: "game")
        if old == .photo { compositor.setImage(SourceID.game, nil) }
        compositor.clear(SourceID.game)
        shapeSeen = 0
        apply(i)
        if [old, i].contains(where: { $0 == .backCamera || $0 == .card }) { configure() }
    }

    private func apply(_ i: GameInput) {
        gameStatus = SourceStatus()
        if i == .android { mirror.start() } else { mirror.stop(); mixer.game.clear() }
        if i == .photo { compositor.setImage(SourceID.game, Self.load("game")) }
        setDelay(saved.object(forKey: "voiceDelay_\(i.rawValue)") as? Int ?? i.usualDelay, keep: false)
    }

    func reconnectGame() { if input == .android { mirror.reconnect() } else { configure() } }
    func reconnectCamera() { configure() }
    func setCamera(_ on: Bool) { cameraOn = on; configure() }
    func switchCamera() { faceBack.toggle(); configure() }

    func setFacecamTurn(_ d: Int) {
        facecamTurn = d % 360
        saved.set(facecamTurn, forKey: "facecamTurn2")
        setScene(scene)
    }

    /// Holds the mic and the facecam back, so your voice lands on the game moment you're talking about.
    func setDelay(_ ms: Int, keep: Bool = true) {
        voiceDelay = min(500, max(0, ms))
        if keep { saved.set(voiceDelay, forKey: "voiceDelay_\(input.rawValue)") }
        mixer.mic.setDelay(ms: voiceDelay)
        compositor.setDelay(SourceID.facecam, Double(voiceDelay) / 1000)
    }

    // MARK: This phone as the game phone

    func openSend() {
        guard !broadcast.running, !sendOpen else { return }
        sendOpen = true
        hideFull(atOnce: true)
        capture.stop(); mirror.stop(); mixer.stop(); compositor.stop(); playBanner()
        // Gives the speaker, mic and voice chat back to the game.
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.5) { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
    }

    func closeSend() {
        guard sendOpen else { return }
        sendOpen = false
        compositor.start(format); playBanner()
        Task { await open() }
    }

    // MARK: Speaker mode and sound check

    /// The mic picks up the game phone's speaker: game, teammates and you, with every game. The game sound
    /// sent over Wi-Fi is muted meanwhile, so viewers don't hear the game twice.
    func setSpeakerMode(_ on: Bool) {
        speakerMode = on
        saved.set(on, forKey: "speakerMode")
        mixer.game.muted = on
    }

    /// Is the game's sound really arriving, and if not, why. `ok` nil = nothing to check yet.
    func soundCheck() -> (ok: Bool?, text: String)? {
        guard input == .android else { return nil }
        if gameStatus.state != .connected { return (nil, "Connect the game phone first, then its sound is checked here.") }
        if speakerMode { return (true, "Speaker mode is on, so the mic brings the game. Check that the Microphone bar moves with the game.") }
        if Compositor.now - mirror.lastLoud < 6 { return (true, "Game sound is arriving.") }
        switch mirror.soundNote {
        case "off": return (false, "\"Send game sound\" is turned off on the game phone. Turn it on there and send again.")
        case "old": return (false, "The game phone has Android 9 or older, which can't share game sound. Use Speaker mode below.")
        case "permission": return (false, "The game phone didn't allow the Microphone permission, which Android needs to share game sound. Allow it there and send again.")
        case "failed": return (false, "The game phone couldn't share its sound. Stop and send again, or use Speaker mode below.")
        default: return (false, "No game sound yet. Start the game and wait a few seconds. If it stays silent, this game blocks sound sharing: use Speaker mode below.")
        }
    }

    // MARK: Scene

    func setScene(_ s: StudioScene) {
        var s = s
        for i in s.layers.indices where s.layers[i].source == SourceID.facecam { s.layers[i].rotation = facecamTurn }
        keepLook(&s)
        if s.id != scene.id { shapeSeen = 0 }
        scene = s
        compositor.set(s)
        if s.canvas != format.canvas { format.canvas = s.canvas; compositor.start(format) }
        playBanner()
        if s.layer(SourceID.chat)?.box != chatBox { drawChat() }
        if chatOnStream, s.layer(SourceID.chat) == nil { chatOnStream = false }
    }

    /// The facecam's frame stays on when a ready-made layout is picked. A layout the user saved keeps its own.
    private func keepLook(_ s: inout StudioScene) {
        guard let i = s.layers.firstIndex(where: { $0.source == SourceID.facecam }) else { return }
        let now = FaceLook(frame: s.layers[i].frame)
        if s.id != scene.id, !s.id.hasPrefix("saved-"), now == FaceLook() { s.layers[i].frame = look.frame; return }
        if now != look { look = now; saved.set(try? JSONEncoder().encode(look), forKey: "look") }
    }

    /// Layouts keep the break screen on.
    func use(_ s: StudioScene) {
        var s = s
        if let c = scene.layer(SourceID.cover) { s.layers.append(c) }
        setScene(s)
        if s.layer(selected) == nil { selected = nil }
    }

    func edit(_ id: String?, _ f: (inout Layer) -> Void) { var s = scene; s.edit(id, f); setScene(s) }
    func move(_ id: String, by d: Int) { var s = scene; s.move(id, by: d); setScene(s) }
    func setSplit(_ v: CGFloat) { if Presets.hasSplit(scene) { setScene(Presets.withSplit(scene, v)) } }
    func setCanvas(_ c: Canvas) { if !broadcast.running, c != scene.canvas { use(Presets.first(c)) } }

    /// The picture size is fixed while live.
    func setFormat(_ f: (inout OutputFormat) -> Void) {
        guard !broadcast.running else { return }
        let old = format
        f(&format)
        if format != old { compositor.start(format); drawChat() }
        if format.fps != old.fps { configure() }
    }

    private func followShape() {
        guard let g = scene.layers.first(where: { $0.source == SourceID.game && $0.matchShape }), let a = compositor.aspect(SourceID.game, trimmed: g.autoTrim) else { return }
        if shapeSeen > 0, abs(a - shapeSeen) / shapeSeen < 0.03 { return }
        shapeSeen = a
        setScene(Presets.matchShape(scene, g.id, aspect: a, format))
    }
    func matchGameShape(_ l: Layer) { if let a = compositor.aspect(l.source, trimmed: l.autoTrim) { setScene(Presets.matchShape(scene, l.id, aspect: a, format)) } }

    func add(_ l: Layer) { var s = scene; s.layers.append(l); setScene(s); selected = l.id }
    func remove(_ id: String) { var s = scene; s.layers.removeAll { $0.id == id }; setScene(s); if selected == id { selected = nil } }

    func addText(_ t: String) {
        let id = "text-" + UUID().uuidString.prefix(6)
        add(Layer(id: id, name: String("Text: \(t)".prefix(24)), kind: .text, source: id, box: NRect(0.05, 0.05, 0.6, 0.14), text: TextStyle(text: t, background: 0x99000000)))
    }

    // MARK: Pictures

    enum Use { case layer, banner, facePhoto, game, faceFrame }

    /// Plays only while the banner can be seen.
    private func playBanner() {
        let on = bannerMoves && bannerMoving && !sendOpen && scene.layers.contains { $0.source == SourceID.banner && $0.visible && $0.opacity > 0 }
        guard on != banner.playing else { return }
        if on, let f = MovingBanner.file(in: Self.folder) { banner.play(f) } else {
            banner.stop()
            if let i = Self.load(SourceID.banner) { compositor.setImage(SourceID.banner, i) }
        }
    }

    /// A picture, MP4 or GIF for the banner.
    func addBanner(_ data: Data) {
        bannerNote = nil
        guard let name = MovingBanner.name(data) else {
            guard UIImage(data: data) != nil else { bannerNote = "This phone can't open this file. Try a picture, an MP4 or a GIF."; return }
            banner.stop(); MovingBanner.forget(in: Self.folder); bannerMoves = false
            addPicture(data, as: .banner)
            return
        }
        guard data.count <= MovingBanner.maxBytes else { bannerNote = "This banner is too big. Use one below 100 MB."; return }
        let new = Self.folder.appendingPathComponent("new-" + name)
        defer { try? FileManager.default.removeItem(at: new) }
        do { try data.write(to: new) } catch { bannerNote = "There isn't enough free space on this phone."; return }
        guard let first = name.hasSuffix("gif") ? data : MovingBanner.first(new).flatMap({ UIImage(cgImage: $0).pngData() }) else {
            bannerNote = "This phone can't play this banner. Try an MP4 or a GIF."; return
        }
        banner.stop(); MovingBanner.forget(in: Self.folder); bannerMoves = false
        try? FileManager.default.moveItem(at: new, to: Self.folder.appendingPathComponent(name))
        addPicture(first, as: .banner)   // the first picture, and the layer when there is none
        bannerMoves = MovingBanner.file(in: Self.folder) != nil
        playBanner()
    }

    func addPicture(_ data: Data, as use: Use) {
        guard let ui = UIImage(data: data) else { return }
        // Large photos are made smaller, and turned upright.
        let k = min(1, 1920 / max(ui.size.width, ui.size.height)), size = CGSize(width: (ui.size.width * k).rounded(), height: (ui.size.height * k).rounded())
        let f = UIGraphicsImageRendererFormat(); f.scale = 1
        let png = UIGraphicsImageRenderer(size: size, format: f).pngData { _ in ui.draw(in: CGRect(origin: .zero, size: size)) }
        let id: String
        switch use { case .layer: id = "image-" + UUID().uuidString.prefix(6); case .banner: id = SourceID.banner; case .facePhoto: id = SourceID.photo; case .game: id = SourceID.game; case .faceFrame: id = SourceID.faceFrame }
        try? png.write(to: Self.folder.appendingPathComponent(id + ".png"))
        compositor.setImage(id, Self.load(id))
        switch use {
        case .facePhoto: hasFacePhoto = true
        case .game: break
        case .faceFrame: hasFaceFrame = true; if let c = scene.layers.first(where: { $0.source == SourceID.facecam }) { edit(c.id) { $0.frame.style = .custom } }
        case .banner:
            if let b = scene.layers.first(where: { $0.source == SourceID.banner }) { edit(b.id) { $0.visible = true } }
            else { add(Presets.banner(scene.canvas == .landscape ? NRect(40 / 1920, 30 / 1080, 680 / 1920, 190 / 1080) : NRect(60 / 1080, 48 / 1920, 1020 / 1080, 208 / 1920))) }
        case .layer:
            let w = min(0.9, 0.25 * size.width / size.height * CGFloat(format.height) / CGFloat(format.width))
            add(Layer(id: id, name: "Image", kind: .image, source: id, box: NRect(0.05, 0.05, 0.05 + w, 0.3), fit: .fit, blurBars: false))
        }
    }

    func removeFacePhoto() {
        try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent(SourceID.photo + ".png"))
        compositor.setImage(SourceID.photo, nil); hasFacePhoto = false
    }

    private static func load(_ id: String) -> CIImage? {
        guard let c = UIImage(contentsOfFile: folder.appendingPathComponent(id + ".png").path)?.cgImage else { return nil }
        return CIImage(cgImage: c, options: [.colorSpace: NSNull()])
    }

    private func restorePictures() {
        for f in (try? FileManager.default.contentsOfDirectory(atPath: Self.folder.path)) ?? [] where f.hasSuffix(".png") {
            let id = String(f.dropLast(4))
            if id != SourceID.game { compositor.setImage(id, Self.load(id)) }
            if id == SourceID.photo { hasFacePhoto = true }
            if id == SourceID.faceFrame { hasFaceFrame = true }
        }
        if !FileManager.default.fileExists(atPath: Self.folder.appendingPathComponent("banner.png").path) {
            compositor.setImage(SourceID.banner, Paint.text(TextStyle(text: "Your banner goes here", size: 0.4, background: 0xFF1E222A), CGSize(width: 1920, height: 200)))
        }
    }

    // MARK: Saved layouts, break screens, chat

    func saveLayout(_ name: String) {
        var s = scene
        s.id = "saved-" + UUID().uuidString.prefix(8); s.name = name
        s.layers.removeAll { $0.id == SourceID.cover || $0.id == SourceID.chat }
        layouts.append(s); keepLayouts()
    }
    func deleteLayout(_ id: String) { layouts.removeAll { $0.id == id }; keepLayouts() }
    private func keepLayouts() { saved.set(try? JSONEncoder().encode(layouts), forKey: "layouts") }

    /// Covers the whole stream and silences it until it's taken off.
    func setCover(_ c: Cover?) {
        cover = c
        mixer.silent = c != nil
        var s = scene
        s.layers.removeAll { $0.id == SourceID.cover }
        if let c {
            s.layers.append(Layer(id: SourceID.cover, name: c.rawValue, kind: .text, source: SourceID.cover, box: .full, locked: true, text: TextStyle(text: c.rawValue, size: 0.08, background: 0xFF101318)))
        }
        setScene(s)
    }

    func setChatOnStream(_ on: Bool) {
        var s = scene
        s.layers.removeAll { $0.id == SourceID.chat }
        if on {
            let l = Layer(id: SourceID.chat, name: "Chat", kind: .image, source: SourceID.chat, box: scene.canvas == .landscape ? NRect(0.015, 0.52, 0.34, 0.97) : NRect(0.04, 0.58, 0.80, 0.86), fit: .stretch, blurBars: false)
            s.layers.insert(l, at: s.layers.firstIndex { $0.id == SourceID.cover } ?? s.layers.count)
        } else { chatBox = nil }
        setScene(s)
        chatOnStream = on
        drawChat()
    }

    private func drawChat() {
        guard let b = scene.layer(SourceID.chat)?.box else { return }
        chatBox = b
        let size = CGSize(width: max(64, b.width * CGFloat(format.width)), height: max(64, b.height * CGFloat(format.height)))
        compositor.setImage(SourceID.chat, Paint.chat(Array(chat.messages.suffix(30)), size))
    }

    // MARK: Going live

    /// Returns a sentence saying what to fix, or nil when it started.
    func goLive(bitrate: Int, record: Bool, only: Bool = false) -> String? {
        let list = only ? [] : destinations.filter(\.enabled)
        if list.isEmpty, !record, !only { return "Turn on at least one platform, or turn on recording" }
        if let p = list.compactMap(\.problem).first { return p }
        compositor.resetSkipped()
        let problem = broadcast.start(format, bitrate: bitrate, to: list, record: record || only)
        if problem == nil, fullSettings.onLive { showFull() }
        return problem
    }

    // MARK: Full facecam

    /// Makes the facecam big for the chosen time. The layout itself is never changed, so it always comes back as it was.
    func showFull() {
        guard ready, !sendOpen, full == nil, !compositor.isFull, scene.layers.contains(where: { $0.source == SourceID.facecam }) else { return }
        gameWasWide = gameWide
        compositor.set(fullSettings.look)
        compositor.showFull(fullSettings.style, bar: fullSettings.bar)
        full = FullNow(ends: Compositor.now + Double(fullSettings.seconds))
        fullWatch = Timer.scheduledTimer(withTimeInterval: 0.2, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.watchFull() } }
    }

    func hideFull(atOnce: Bool = false) {
        fullWatch?.invalidate(); fullWatch = nil
        compositor.hideFull(atOnce: atOnce)
        if full != nil { full = nil }
    }
    func moreFull(_ s: Double) { if let e = full?.ends { full?.ends = e + s } }
    func keepFull() { full?.ends = nil }

    // MARK: Green cloth

    func setCloth(on: Bool) {
        let first = on && !cloth.on
        cloth.on = on; clothNote = nil
        if first { findCloth() }
    }

    /// Takes the cloth's colour from the camera, so a darker, lighter or blue one works too.
    func findCloth() {
        compositor.findCloth { found in
            Task { @MainActor [weak self] in
                guard let self, self.cloth.on else { return }
                if let found { self.cloth.color = found }
                self.clothNote = found != nil ? nil : "No green or blue cloth seen. Turn the camera on, put the cloth behind you with light on it, and tap the button again."
            }
        }
    }

    private var gameWide: Bool { (compositor.aspect(SourceID.game, trimmed: true) ?? 0) > 1.2 }

    /// Ends it when the time is over, or when the game phone turns sideways: that's when a game opens.
    private func watchFull() {
        guard let f = full else { return }
        let wide = gameWide
        if let e = f.ends, Compositor.now >= e { hideFull() } else if wide, !gameWasWide, fullSettings.untilGame { hideFull() }
        gameWasWide = wide
    }

    private func saveDestinations() {
        for d in destinations {
            saved.set(d.server, forKey: "server_\(d.id)"); saved.set(d.enabled, forKey: "on_\(d.id)")
            if Keychain.get("key_\(d.id)") != d.key { Keychain.set("key_\(d.id)", d.key) }
        }
    }

    func pause() { if sendOpen { return }; compositor.stop(); capture.stop(); banner.stop() }
    func resume() { if ready, !sendOpen { compositor.start(format); capture.resume(); playBanner() } }
}
