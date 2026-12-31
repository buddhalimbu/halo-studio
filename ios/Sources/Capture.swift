import AVFoundation
import CoreMotion
import UIKit

enum LinkState { case off, waiting, connecting, connected, error }

struct SourceStatus: Equatable {
    var state = LinkState.off
    var width = 0
    var height = 0
    var fps = 0
    var audio = "–"
    var message = ""
}

enum GameInput: String, CaseIterable, Identifiable {
    case android, card, backCamera, photo, none
    var id: String { rawValue }
    var label: String {
        switch self {
        case .android: return "Phone (Wi-Fi)"
        case .card: return "HDMI capture card"
        case .backCamera: return "Back camera"
        case .photo: return "Photo"
        case .none: return "None"
        }
    }
    /// iPhones can't read USB capture cards; iPads can from iPadOS 17.
    @MainActor static var available: [GameInput] {
        if #available(iOS 17, *), UIDevice.current.userInterfaceIdiom == .pad { return allCases }
        return allCases.filter { $0 != .card }
    }
    /// Typical lateness of each kind of picture, in milliseconds.
    var usualDelay: Int { self == .android ? 150 : self == .card ? 60 : 0 }
}

/// Cameras and microphone. Two cameras run together where the device allows it.
final class Capture: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureAudioDataOutputSampleBufferDelegate, @unchecked Sendable {
    private let work = DispatchQueue(label: "capture.setup")
    private let frames = DispatchQueue(label: "capture.frames", qos: .userInteractive)
    private let sound = DispatchQueue(label: "capture.sound", qos: .userInteractive)
    private lazy var session: AVCaptureSession = AVCaptureMultiCamSession.isMultiCamSupported ? AVCaptureMultiCamSession() : AVCaptureSession()
    private let gameOut = AVCaptureVideoDataOutput(), faceOut = AVCaptureVideoDataOutput(), soundOut = AVCaptureAudioDataOutput()
    private var angle = AVCaptureVideoOrientation.portrait
    private let motion = CMMotionManager()
    private var position = HeldPosition(), held = false
    private var counts: [String: Int] = [:], sizes: [String: (Int, Int)] = [:]
    private var ticker: Timer?

    var onVideo: ((String, CVPixelBuffer) -> Void)?
    var onAudio: ((CMSampleBuffer) -> Void)?
    /// The facecam gives 4:3 now: how much of its length the usual 16:9 picture shows. nil = it gives 16:9.
    var onNormalPart: ((CGFloat?) -> Void)?
    var onStatus: ((String, SourceStatus) -> Void)?

    override init() {
        super.init()
        for o in [gameOut, faceOut] {
            o.alwaysDiscardsLateVideoFrames = true
            o.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
            o.setSampleBufferDelegate(self, queue: frames)
        }
        soundOut.setSampleBufferDelegate(self, queue: sound)
        NotificationCenter.default.addObserver(forName: .AVCaptureSessionRuntimeError, object: nil, queue: nil) { [weak self] _ in
            self?.work.async { if let s = self?.session, !s.isRunning { s.startRunning() } }
        }
        DispatchQueue.main.async { [weak self] in self?.ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in self?.report() } }
    }

    func configure(input: GameInput, face: Bool, faceBack: Bool, fps: Int) {
        #if targetEnvironment(simulator)
        startTest(face: face)
        #else
        work.async { [self] in
            let audio = AVAudioSession.sharedInstance()
            session.automaticallyConfiguresApplicationAudioSession = false
            try? audio.setCategory(.playAndRecord, mode: .videoRecording, options: [.defaultToSpeaker, .allowBluetoothA2DP, .mixWithOthers])
            try? audio.setActive(true)
            session.beginConfiguration()
            session.inputs.forEach { session.removeInput($0) }
            session.outputs.forEach { session.removeOutput($0) }
            frames.async { self.counts = [:]; self.sizes = [:] }
            let multi = session is AVCaptureMultiCamSession
            if !multi { session.sessionPreset = .hd1280x720 }
            var taken = false
            if face { taken = attach(AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: faceBack ? .back : .front), faceOut, SourceID.facecam, fps, multi, tall: input != .card && input != .backCamera) }
            else { send(SourceID.facecam, SourceStatus(message: "Camera off")) }
            if input == .card || input == .backCamera {
                var d: AVCaptureDevice?
                if input == .backCamera { d = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: face && faceBack ? .front : .back) }
                else if #available(iOS 17, *) { d = AVCaptureDevice.DiscoverySession(deviceTypes: [.external], mediaType: .video, position: .unspecified).devices.first }
                if d == nil { send(SourceID.game, SourceStatus(state: .error, message: input == .card ? "No capture card found. Plug it in, then tap Reconnect." : "Camera not found.")) }
                else if taken, !multi { send(SourceID.game, SourceStatus(state: .error, message: "This device can't run two cameras at once. Turn the facecam off to use this one.")) }
                else { _ = attach(d, gameOut, SourceID.game, fps, multi) }
            }
            if let mic = AVCaptureDevice.default(for: .audio), let i = try? AVCaptureDeviceInput(device: mic), session.canAddInput(i), session.canAddOutput(soundOut) {
                session.addInput(i); session.addOutput(soundOut)
            }
            turn()
            session.commitConfiguration()
            if !session.isRunning { session.startRunning() }
            watchPosition()
        }
        #endif
    }

    private func attach(_ device: AVCaptureDevice?, _ out: AVCaptureVideoDataOutput, _ id: String, _ fps: Int, _ multi: Bool, tall: Bool = false) -> Bool {
        guard let device, let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input), session.canAddOutput(out) else {
            send(id, SourceStatus(state: .error, message: "This camera can't be used right now.")); return false
        }
        session.addInputWithNoConnections(input); session.addOutputWithNoConnections(out)
        guard let port = input.ports.first(where: { $0.mediaType == .video }) else { return false }
        let c = AVCaptureConnection(inputPorts: [port], output: out)
        guard session.canAddConnection(c) else {
            session.removeInput(input); session.removeOutput(out)
            send(id, SourceStatus(state: .error, message: "These two cameras can't run together.")); return false
        }
        session.addConnection(c)
        // 720p is enough for a facecam and keeps the phone cool; a capture card gets the best 16:9 it has.
        func size(_ f: AVCaptureDevice.Format) -> CMVideoDimensions { CMVideoFormatDescriptionGetDimensions(f.formatDescription) }
        func rate(_ f: AVCaptureDevice.Format) -> Double { f.videoSupportedFrameRateRanges.map(\.maxFrameRate).max() ?? 0 }
        let card = device.deviceType != .builtInWideAngleCamera
        var ok = device.formats.filter { (!multi || $0.isMultiCamSupported) && size($0).width >= 1280 && size($0).width <= 1920 && size($0).width * 9 == size($0).height * 16 }
            .sorted { size($0).width < size($1).width }
        if card { ok.reverse() }
        let usual = ok.first(where: { rate($0) >= Double(fps) }) ?? ok.first
        var chosen = usual, part: CGFloat?
        if tall, let u = usual {
            // The same view in 4:3 shows more at the sides of an upright phone. Only one that is as sharp, as fast and at least as wide.
            func reach(_ f: AVCaptureDevice.Format) -> CGFloat { tan(CGFloat(f.videoFieldOfView) * .pi / 360) }
            let more = device.formats.filter { (!multi || $0.isMultiCamSupported) && size($0).width >= size(u).width && size($0).width <= 1920
                && size($0).width * 3 == size($0).height * 4 && rate($0) >= min(Double(fps), rate(u)) && reach(u) > 0 && reach($0) >= reach(u) * 0.98 }
                .min { size($0).width < size($1).width }
            if let m = more { chosen = m; part = min(1, reach(u) / reach(m)) }
        }
        if id == SourceID.facecam { onNormalPart?(part) }
        if let f = chosen, (try? device.lockForConfiguration()) != nil {
            device.activeFormat = f
            if !card {
                let r = CMTime(value: 1, timescale: CMTimeScale(min(Double(fps), rate(f))))
                device.activeVideoMinFrameDuration = r; device.activeVideoMaxFrameDuration = r
            }
            device.unlockForConfiguration()
        }
        send(id, SourceStatus(state: .connecting))
        return true
    }

    /// Keeps camera pictures upright when the screen turns; used until the phone's own position is known.
    func setOrientation(_ o: UIInterfaceOrientation) {
        work.async { [self] in
            guard !held else { return }
            switch o {
            case .landscapeLeft: angle = .landscapeLeft
            case .landscapeRight: angle = .landscapeRight
            case .portraitUpsideDown: angle = .portraitUpsideDown
            default: angle = .portrait
            }
            turn()
        }
    }

    /// Follows how the phone is held, so the facecam is upright even while rotation lock keeps the screen from turning.
    private func watchPosition() {
        guard motion.isAccelerometerAvailable, !motion.isAccelerometerActive else { return }
        motion.accelerometerUpdateInterval = 0.2
        let q = OperationQueue()
        q.underlyingQueue = work
        motion.startAccelerometerUpdates(to: q) { [weak self] d, _ in
            guard let self, let a = d?.acceleration, let now = self.position.see(a.x, a.y, a.z) else { return }
            self.held = true
            self.angle = now
            self.turn()
        }
    }

    private func turn() {
        for o in [gameOut, faceOut] {
            for c in o.connections where c.isVideoOrientationSupported {
                if (c.inputPorts.first?.input as? AVCaptureDeviceInput)?.device.deviceType == .builtInWideAngleCamera { c.videoOrientation = angle }
            }
        }
    }

    func stop() {
        #if !targetEnvironment(simulator)
        work.async { [self] in motion.stopAccelerometerUpdates(); if session.isRunning { session.stopRunning() } }
        #endif
    }
    func resume() {
        #if !targetEnvironment(simulator)
        work.async { [self] in if !session.inputs.isEmpty, !session.isRunning { session.startRunning() }; watchPosition() }
        #endif
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        if output === soundOut { onAudio?(sample); return }
        guard let b = CMSampleBufferGetImageBuffer(sample) else { return }
        count(output === gameOut ? SourceID.game : SourceID.facecam, b)
    }

    private func count(_ id: String, _ b: CVPixelBuffer) {
        counts[id, default: 0] += 1
        sizes[id] = (CVPixelBufferGetWidth(b), CVPixelBufferGetHeight(b))
        onVideo?(id, b)
    }

    private func report() {
        frames.async { [self] in
            for (id, size) in sizes {
                let n = counts[id] ?? 0
                send(id, SourceStatus(state: n > 0 ? .connected : .error, width: size.0, height: size.1, fps: n, message: n > 0 ? "" : "No picture. Tap Reconnect."))
                counts[id] = 0
            }
        }
    }

    private func send(_ id: String, _ s: SourceStatus) { DispatchQueue.main.async { self.onStatus?(id, s) } }

    // MARK: Test facecam and voice, only on the virtual iPhone (it has no camera)

    #if targetEnvironment(simulator)
    private var test: DispatchSourceTimer?
    private var step = 0
    private var testFace = true

    private func startTest(face: Bool) {
        frames.async { [self] in
            testFace = face
            onNormalPart?(1)
            if !face { sizes[SourceID.facecam] = nil }
            guard test == nil else { return }
            let t = DispatchSource.makeTimerSource(queue: frames)
            t.schedule(deadline: .now(), repeating: 1 / 30.0)
            t.setEventHandler { [weak self] in self?.testTick() }
            t.resume(); test = t
        }
    }

    private func testTick() {
        step += 1
        let w = 960, h = 1280   // 4:3 like a real camera; the red edges must never show in the corner
        var b: CVPixelBuffer?
        CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
        if testFace, let b {
            CVPixelBufferLockBaseAddress(b, [])
            if let c = CGContext(data: CVPixelBufferGetBaseAddress(b), width: w, height: h, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(b),
                                 space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
                c.setFillColor(UIColor(red: 0.25, green: 0.3, blue: 0.45, alpha: 1).cgColor); c.fill(CGRect(x: 0, y: 0, width: w, height: h))
                c.setFillColor(UIColor.red.cgColor); c.fill(CGRect(x: 0, y: 0, width: 116, height: h)); c.fill(CGRect(x: 844, y: 0, width: 116, height: h))
                if ProcessInfo.processInfo.environment["SAJILO_CLOTH"] != nil {
                    // a wrinkled green cloth, darker on one side, and a white shirt
                    for x in stride(from: 0, to: w, by: 8) {
                        let v = 0.82 + 0.14 * sin(CGFloat(x) / 27) - 0.3 * CGFloat(x) / CGFloat(w)
                        c.setFillColor(UIColor(red: 0.2 * v, green: 0.68 * v, blue: 0.3 * v, alpha: 1).cgColor); c.fill(CGRect(x: x, y: 0, width: 8, height: h))
                    }
                    c.setFillColor(UIColor(white: 0.93, alpha: 1).cgColor); c.fillEllipse(in: CGRect(x: 150, y: -300, width: 660, height: 780))
                }
                c.translateBy(x: 120, y: 0)
                c.setFillColor(UIColor(red: 0.88, green: 0.66, blue: 0.52, alpha: 1).cgColor); c.fillEllipse(in: CGRect(x: 190, y: 440, width: 340, height: 430))
                c.setFillColor(UIColor.black.cgColor)
                c.fillEllipse(in: CGRect(x: 270, y: 680, width: 44, height: 44)); c.fillEllipse(in: CGRect(x: 406, y: 680, width: 44, height: 44))
                c.fill(CGRect(x: 300, y: 540, width: 120, height: step / 8 % 2 == 0 ? 34 : 12))
            }
            CVPixelBufferUnlockBaseAddress(b, [])
            count(SourceID.facecam, b)
        }
        let n = 1470
        let f = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 44100, channels: 1, interleaved: true)!
        let pcm = (0..<n).map { Int16(sin(Double(step * n + $0) * 2 * .pi * 440 / 44100) * 6000) }
        if let s = Pcm.sample(pcm, f.formatDescription, frames: n, at: CMClockGetTime(CMClockGetHostTimeClock())) { onAudio?(s) }
    }
    #endif
}

enum Pcm {
    static func sample(_ pcm: [Int16], _ d: CMAudioFormatDescription, frames: Int, at t: CMTime) -> CMSampleBuffer? {
        var block: CMBlockBuffer?, s: CMSampleBuffer?
        let bytes = pcm.count * 2
        CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: bytes, blockAllocator: nil, customBlockSource: nil, offsetToData: 0,
                                           dataLength: bytes, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
        guard let block else { return nil }
        pcm.withUnsafeBytes { _ = CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: bytes) }
        CMAudioSampleBufferCreateReadyWithPacketDescriptions(allocator: nil, dataBuffer: block, formatDescription: d, sampleCount: frames, presentationTimeStamp: t, packetDescriptions: nil, sampleBufferOut: &s)
        return s
    }
}
