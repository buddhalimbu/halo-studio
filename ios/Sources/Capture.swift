import AVFoundation
import CoreImage
import UIKit

enum LinkState { case off, connecting, connected, error }

struct SourceStatus: Equatable {
    var state = LinkState.off
    var device = ""
    var width = 0
    var height = 0
    var fps = 0
    var message = ""
}

enum MainInput: String, CaseIterable, Identifiable {
    case backCamera, captureCard, photo
    var id: String { rawValue }
    var label: String { ["backCamera": "Back camera", "captureCard": "HDMI card", "photo": "Photo"][rawValue]! }
    /// iPhones can't read USB capture cards; iPads can from iPadOS 17.
    @MainActor static var available: [MainInput] {
        if #available(iOS 17, *), UIDevice.current.userInterfaceIdiom == .pad { return allCases }
        return [.backCamera, .photo]
    }
}

/// Cameras and microphone. Two cameras run together where the device allows it.
final class Capture: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, AVCaptureAudioDataOutputSampleBufferDelegate, @unchecked Sendable {
    private let work = DispatchQueue(label: "capture.setup")
    private let frames = DispatchQueue(label: "capture.frames", qos: .userInteractive)
    private let sound = DispatchQueue(label: "capture.sound", qos: .userInteractive)
    private var session: AVCaptureSession = AVCaptureMultiCamSession.isMultiCamSupported ? AVCaptureMultiCamSession() : AVCaptureSession()
    private let mainOut = AVCaptureVideoDataOutput()
    private let faceOut = AVCaptureVideoDataOutput()
    private let soundOut = AVCaptureAudioDataOutput()
    private var angle = AVCaptureVideoOrientation.portrait
    private var counts: [String: Int] = [:]
    private var sizes: [String: (Int, Int)] = [:]
    private var names: [String: String] = [:]
    private var ticker: Timer?

    var onVideo: ((String, CVPixelBuffer) -> Void)?
    var onAudio: ((CMSampleBuffer) -> Void)?
    var onStatus: ((String, SourceStatus) -> Void)?

    static var twoCameras: Bool { AVCaptureMultiCamSession.isMultiCamSupported }

    override init() {
        super.init()
        for o in [mainOut, faceOut] {
            o.alwaysDiscardsLateVideoFrames = true
            o.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
            o.setSampleBufferDelegate(self, queue: frames)
        }
        soundOut.setSampleBufferDelegate(self, queue: sound)
        let n = NotificationCenter.default
        n.addObserver(forName: .AVCaptureSessionRuntimeError, object: nil, queue: nil) { [weak self] _ in
            self?.work.async { if let s = self?.session, !s.isRunning { s.startRunning() } }
        }
        DispatchQueue.main.async { [weak self] in
            self?.ticker = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in self?.report() }
        }
    }

    // MARK: Setup

    func configure(main: MainInput, faceBack: Bool, fps: Int, needsMain: Bool, needsFace: Bool) {
        #if targetEnvironment(simulator)
        startTestPattern()
        #else
        work.async { [self] in
            session.beginConfiguration()
            session.inputs.forEach { session.removeInput($0) }
            session.outputs.forEach { session.removeOutput($0) }
            frames.async { self.counts = [:]; self.sizes = [:]; self.names = [:] }
            let multi = session is AVCaptureMultiCamSession
            if !multi { session.sessionPreset = .hd1280x720 }

            var used: AVCaptureDevice?
            if needsFace {
                let d = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: faceBack ? .back : .front)
                if attach(d, faceOut, SourceID.facecam, fps, multi) { used = d }
            }
            if needsMain, main != .photo {
                let d: AVCaptureDevice?
                if main == .captureCard {
                    if #available(iOS 17, *) {
                        d = AVCaptureDevice.DiscoverySession(deviceTypes: [.external], mediaType: .video, position: .unspecified).devices.first
                    } else { d = nil }
                } else {
                    d = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: faceBack ? .front : .back)
                }
                if d == nil {
                    send(SourceID.main, .init(state: .error, message: main == .captureCard ? "No capture card found. Plug it in, then tap Reconnect." : "Camera not found."))
                } else if used != nil && !multi {
                    send(SourceID.main, .init(state: .error, message: "This device can't run two cameras at once. Pick a layout with only the facecam."))
                } else { _ = attach(d, mainOut, SourceID.main, fps, multi) }
            }
            if let mic = AVCaptureDevice.default(for: .audio), let i = try? AVCaptureDeviceInput(device: mic), session.canAddInput(i), session.canAddOutput(soundOut) {
                session.addInput(i); session.addOutput(soundOut)
            }
            turn()
            session.commitConfiguration()
            if !session.isRunning { session.startRunning() }
        }
        #endif
    }

    private func attach(_ device: AVCaptureDevice?, _ out: AVCaptureVideoDataOutput, _ id: String, _ fps: Int, _ multi: Bool) -> Bool {
        guard let device, let input = try? AVCaptureDeviceInput(device: device), session.canAddInput(input), session.canAddOutput(out) else {
            send(id, .init(state: .error, message: "This camera can't be used right now."))
            return false
        }
        session.addInputWithNoConnections(input)
        session.addOutputWithNoConnections(out)
        guard let port = input.ports(for: .video, sourceDeviceType: device.deviceType, sourceDevicePosition: device.position).first ?? input.ports.first(where: { $0.mediaType == .video }) else { return false }
        let c = AVCaptureConnection(inputPorts: [port], output: out)
        guard session.canAddConnection(c) else {
            session.removeInput(input); session.removeOutput(out)
            send(id, .init(state: .error, message: "These two cameras can't run together."))
            return false
        }
        session.addConnection(c)
        // 1280×720 is plenty for one part of the picture and keeps the phone cool.
        func rate(_ f: AVCaptureDevice.Format) -> Double { f.videoSupportedFrameRateRanges.map(\.maxFrameRate).max() ?? 0 }
        let ok = device.formats.filter {
            let d = CMVideoFormatDescriptionGetDimensions($0.formatDescription)
            return (!multi || $0.isMultiCamSupported) && d.width >= 1280 && d.width <= 1920 && d.width * 9 == d.height * 16
        }.sorted { CMVideoFormatDescriptionGetDimensions($0.formatDescription).width < CMVideoFormatDescriptionGetDimensions($1.formatDescription).width }
        if let f = ok.first(where: { rate($0) >= Double(fps) }) ?? ok.first, (try? device.lockForConfiguration()) != nil {
            device.activeFormat = f
            if device.deviceType == .builtInWideAngleCamera {
                let r = CMTimeScale(min(Double(fps), rate(f)))
                device.activeVideoMinFrameDuration = CMTime(value: 1, timescale: r)
                device.activeVideoMaxFrameDuration = CMTime(value: 1, timescale: r)
            }
            device.unlockForConfiguration()
        }
        frames.async { self.names[id] = device.localizedName }
        send(id, .init(state: .connecting, device: device.localizedName))
        return true
    }

    /// Keeps camera pictures upright when the device is turned.
    func setOrientation(_ o: UIInterfaceOrientation) {
        work.async { [self] in
            switch o {
            case .landscapeLeft: angle = .landscapeLeft
            case .landscapeRight: angle = .landscapeRight
            case .portraitUpsideDown: angle = .portraitUpsideDown
            default: angle = .portrait
            }
            turn()
        }
    }

    private func turn() {
        for o in [mainOut, faceOut] {
            for c in o.connections where c.isVideoOrientationSupported {
                let d = (c.inputPorts.first?.input as? AVCaptureDeviceInput)?.device
                if d?.deviceType == .builtInWideAngleCamera { c.videoOrientation = angle }
            }
        }
    }

    func stop() { work.async { [self] in if session.isRunning { session.stopRunning() } } }
    func resume() { work.async { [self] in if !session.inputs.isEmpty, !session.isRunning { session.startRunning() } } }

    // MARK: Frames

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        if output === soundOut {
            // Everything is timed on the phone's main clock, so picture and sound stay together.
            let host = CMClockGetHostTimeClock(), from = session.synchronizationClock ?? host
            var t = CMSampleTimingInfo()
            guard CMSampleBufferGetSampleTimingInfo(sample, at: 0, timingInfoOut: &t) == noErr else { return }
            t.presentationTimeStamp = CMSyncConvertTime(t.presentationTimeStamp, from: from, to: host)
            t.decodeTimeStamp = .invalid
            var copy: CMSampleBuffer?
            CMSampleBufferCreateCopyWithNewTiming(allocator: nil, sampleBuffer: sample, sampleTimingEntryCount: 1, sampleTimingArray: &t, sampleBufferOut: &copy)
            onAudio?(copy ?? sample)
            return
        }
        guard let b = CMSampleBufferGetImageBuffer(sample) else { return }
        let id = output === mainOut ? SourceID.main : SourceID.facecam
        counts[id, default: 0] += 1
        sizes[id] = (CVPixelBufferGetWidth(b), CVPixelBufferGetHeight(b))
        onVideo?(id, b)
    }

    private func report() {
        frames.async { [self] in
            for (id, size) in sizes {
                let n = counts[id] ?? 0
                send(id, .init(state: n > 0 ? .connected : .error, device: names[id] ?? "", width: size.0, height: size.1, fps: n,
                               message: n > 0 ? "" : "No picture. Tap Reconnect."))
                counts[id] = 0
            }
        }
    }

    private func send(_ id: String, _ s: SourceStatus) { DispatchQueue.main.async { self.onStatus?(id, s) } }

    // MARK: Test pictures and sound, only on the virtual iPhone (it has no camera)

    #if targetEnvironment(simulator)
    private var test: DispatchSourceTimer?
    private var step = 0

    private func startTestPattern() {
        guard test == nil else { return }
        names = [SourceID.main: "Test picture", SourceID.facecam: "Test facecam"]
        let t = DispatchSource.makeTimerSource(queue: frames)
        t.schedule(deadline: .now(), repeating: 1 / 30.0)
        t.setEventHandler { [weak self] in self?.testTick() }
        t.resume(); test = t
    }

    private func testTick() {
        step += 1
        for (id, w, h, hue) in [(SourceID.main, 1280, 720, 0.35), (SourceID.facecam, 720, 1280, 0.08)] {
            var b: CVPixelBuffer?
            CVPixelBufferCreate(nil, w, h, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
            guard let b else { continue }
            CVPixelBufferLockBaseAddress(b, [])
            if let c = CGContext(data: CVPixelBufferGetBaseAddress(b), width: w, height: h, bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(b),
                                 space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
                c.setFillColor(UIColor(hue: hue, saturation: 0.6, brightness: 0.55, alpha: 1).cgColor); c.fill(CGRect(x: 0, y: 0, width: w, height: h))
                c.setFillColor(UIColor(hue: hue, saturation: 0.3, brightness: 0.95, alpha: 1).cgColor)
                c.fillEllipse(in: CGRect(x: w / 2 - 150, y: h / 2 - 150, width: 300, height: 300))
                c.setFillColor(UIColor.white.cgColor); c.fill(CGRect(x: (step * 8) % w, y: 0, width: 24, height: h))
            }
            CVPixelBufferUnlockBaseAddress(b, [])
            counts[id, default: 0] += 1; sizes[id] = (w, h)
            onVideo?(id, b)
        }
        let n = 1470
        var fmt = AudioStreamBasicDescription(mSampleRate: 44100, mFormatID: kAudioFormatLinearPCM, mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked,
                                              mBytesPerPacket: 2, mFramesPerPacket: 1, mBytesPerFrame: 2, mChannelsPerFrame: 1, mBitsPerChannel: 16, mReserved: 0)
        var desc: CMAudioFormatDescription?
        CMAudioFormatDescriptionCreate(allocator: nil, asbd: &fmt, layoutSize: 0, layout: nil, magicCookieSize: 0, magicCookie: nil, extensions: nil, formatDescriptionOut: &desc)
        let pcm = (0..<n).map { Int16(sin(Double(step * n + $0) * 2 * .pi * 440 / 44100) * 8000) }
        var block: CMBlockBuffer?
        CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: n * 2, blockAllocator: nil, customBlockSource: nil, offsetToData: 0,
                                           dataLength: n * 2, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
        guard let block, let desc else { return }
        pcm.withUnsafeBytes { _ = CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: n * 2) }
        var s: CMSampleBuffer?
        CMAudioSampleBufferCreateReadyWithPacketDescriptions(allocator: nil, dataBuffer: block, formatDescription: desc, sampleCount: n,
                                                             presentationTimeStamp: CMClockGetTime(CMClockGetHostTimeClock()), packetDescriptions: nil, sampleBufferOut: &s)
        if let s { onAudio?(s) }
    }
    #endif
}
