import AVFoundation
import ImageIO
import Network
import ReplayKit
import VideoToolbox

/// Where and how to send. The app hands this to the screen broadcast, which iOS runs as a separate program.
struct SendPlan: Codable, Equatable {
    /// A studio found on the Wi-Fi, by name...
    var service: String?
    /// ...or typed in. With neither, the first studio found is used.
    var host: String?
    var port: UInt16 = 47800
    var level = SendLevel.normal
    var sound = true
    var name = "iPhone"
}

struct SendState: Codable, Equatable {
    enum Phase: String, Codable { case connecting, sending, retrying, failed }
    /// What the studio phone is told about the game's sound.
    enum Sound: String, Codable { case on, silent, off }
    var phase = Phase.connecting
    var message = "Looking for the studio"
    var width = 0, height = 0
    var sound = Sound.off
    var level = SendLevel.normal
    var lowered = ""
}

/// The app and its broadcast talk over connections that never leave this phone. (The usual way, a shared
/// folder, isn't possible for apps installed with a free Apple ID.)
enum Inside {
    static let plan: UInt16 = 47832, state: UInt16 = 47833   // not the ones Sajilo Live uses, so both apps can be open

    /// Answers every connection with `reply`.
    static func serve(_ port: UInt16, on q: DispatchQueue, _ reply: @escaping () -> Data) -> NWListener? {
        let p = NWParameters.tcp
        p.allowLocalEndpointReuse = true
        p.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!)
        guard let l = try? NWListener(using: p) else { return nil }
        l.newConnectionHandler = { c in
            c.start(queue: q)
            c.send(content: reply(), contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in q.asyncAfter(deadline: .now() + 1) { c.cancel() } })
        }
        l.start(queue: q)
        return l
    }

    static func ask<T: Decodable>(_ port: UInt16, _ type: T.Type) async -> T? {
        let q = DispatchQueue(label: "inside")
        let c = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port)!, using: .tcp)
        let d: Data? = await withCheckedContinuation { done in
            var got = Data(), over = false
            func end(_ d: Data?) { if !over { over = true; c.cancel(); done.resume(returning: d) } }
            func more() {
                c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { d, _, last, e in
                    if let d { got.append(d) }
                    if last || e != nil { end(got.isEmpty ? nil : got) } else { more() }
                }
            }
            c.stateUpdateHandler = { s in
                switch s { case .ready: more(); case .failed, .waiting: end(nil); default: break }
            }
            c.start(queue: q)
            q.asyncAfter(deadline: .now() + 2) { end(nil) }
        }
        return d.flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }
}

/// Sends this phone's screen and the game's sound to Sajilo Live on another phone, in the same way as
/// MirrorSender.kt. Runs inside the broadcast, which iOS ends if it uses more than 50 MB, so pictures
/// are handled one at a time and nothing is stored.
final class ScreenSender: @unchecked Sendable {
    private let q = DispatchQueue(label: "sender", qos: .userInteractive)
    /// Sound is prepared apart from the picture, so a busy moment there can't break it up.
    private let soundQ = DispatchQueue(label: "sender.sound", qos: .userInteractive)
    private let plan: SendPlan
    private var state = SendState()
    private var tuner: SendTuner
    private let stateLock = NSLock()
    private var shown = SendState()
    /// The state, from any thread.
    var now: SendState { stateLock.withLock { shown } }
    /// Called once when it gives up, with the reason.
    var onFailed: ((String) -> Void)?

    private var connection: NWConnection?, browser: NWBrowser?
    private var ready = false, ended = false, everConnected = false
    private var tryingSince = ProcessInfo.processInfo.systemUptime, attempt = 0
    private var ticker: DispatchSourceTimer?
    private var queued = 0, offered = 0, tooLate = 0

    private var encoder: VTCompressionSession?
    private var size = (0, 0), needConfig = true, forceKey = true
    private var scaler: VTPixelTransferSession?, turner: VTPixelRotationSession?
    private var scaledPool: CVPixelBufferPool?, turnedPool: CVPixelBufferPool?
    private var last: CVPixelBuffer?, lastFrame = 0.0, nextFrame = 0.0, lastStamp: Int64 = 0

    private var converter: AVAudioConverter?, lastLoud = 0.0
    private static let stereo = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 44100, channels: 2, interleaved: true)!

    init(_ p: SendPlan) { plan = p; tuner = SendTuner(p.level); state.level = p.level; state.sound = p.sound ? .silent : .off; shown = state }

    func start() {
        q.async { [self] in
            connect()
            let t = DispatchSource.makeTimerSource(queue: q)
            t.schedule(deadline: .now() + 1, repeating: 1)
            t.setEventHandler { [weak self] in self?.second() }
            t.resume(); ticker = t
        }
    }

    func stop() {
        q.sync {
            guard !ended else { return }
            if ready { packet(4, 0, 0, Data()) }
            ended = true
            ticker?.cancel(); ticker = nil
            browser?.cancel(); browser = nil
            let c = connection; connection = nil
            c?.stateUpdateHandler = nil
            q.asyncAfter(deadline: .now() + 0.3) { c?.cancel() }
            closeEncoder(); last = nil
        }
    }

    private func publish() { let s = state; stateLock.withLock { shown = s } }

    // MARK: Connection

    private func connect() {
        guard !ended else { return }
        if let h = plan.host { open(.hostPort(host: NWEndpoint.Host(h), port: NWEndpoint.Port(rawValue: plan.port) ?? 47800)) }
        else if let s = plan.service { open(.service(name: s, type: "_halomirror._tcp", domain: "local.", interface: nil)) }
        else {
            let b = NWBrowser(for: .bonjour(type: "_halomirror._tcp", domain: nil), using: .tcp)
            b.browseResultsChangedHandler = { [weak self] r, _ in
                guard let self, self.connection == nil, let e = r.first?.endpoint else { return }
                self.browser?.cancel(); self.browser = nil
                self.open(e)
            }
            b.start(queue: q); browser = b
        }
    }

    private func open(_ e: NWEndpoint) {
        let tcp = NWProtocolTCP.Options(); tcp.noDelay = true; tcp.enableKeepalive = true; tcp.connectionTimeout = 5
        let p = NWParameters(tls: nil, tcp: tcp)
        // The studio's address on the Wi-Fi is always an IPv4 one.
        (p.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options)?.version = .v4
        let c = NWConnection(to: e, using: p)
        connection = c
        attempt += 1
        let n = attempt
        c.stateUpdateHandler = { [weak self, weak c] s in
            guard let self, let c, self.connection === c else { return }
            switch s {
            case .ready: self.connected(c)
            case .failed, .waiting: self.lost()
            default: break
            }
        }
        c.start(queue: q)
        q.asyncAfter(deadline: .now() + 7) { [weak self] in
            guard let self, self.attempt == n, !self.ready, self.connection != nil else { return }
            self.lost()
        }
    }

    private func connected(_ c: NWConnection) {
        ready = true; everConnected = true; queued = 0; needConfig = true; forceKey = true
        var head = Data(); head.put(UInt32(0x48414C4D)); head.put(UInt32(1))
        write(head)
        packet(0, 0, 0, Data(plan.name.utf8))
        state.phase = .sending; state.message = "Sending to the studio"; publish()
        tellSound()
        if let last { encode(last) }
        // The studio never sends anything; this only notices when it goes away.
        c.receive(minimumIncompleteLength: 1, maximumLength: 16) { [weak self, weak c] _, _, _, _ in
            guard let self, let c, self.connection === c else { return }
            self.lost()
        }
    }

    private func lost() {
        guard !ended else { return }
        connection?.stateUpdateHandler = nil; connection?.cancel(); connection = nil
        if ready { tryingSince = ProcessInfo.processInfo.systemUptime }
        ready = false
        if ProcessInfo.processInfo.systemUptime - tryingSince > (everConnected ? 90 : 25) { return giveUp() }
        state.phase = everConnected ? .retrying : .connecting
        state.message = everConnected ? "Connection lost, trying again" : "Can't reach the studio yet, trying again"
        publish()
        q.asyncAfter(deadline: .now() + 2) { [weak self] in if self?.connection == nil, self?.browser == nil { self?.connect() } }
    }

    private func giveUp() {
        guard state.phase != .failed else { return }
        state.phase = .failed
        state.message = "Couldn't reach Sajilo Live on the streaming phone. Open it there, pick \"Phone (Wi-Fi)\" as the game input and keep both phones on the same Wi-Fi."
        publish()
        onFailed?(state.message)
    }

    private func write(_ d: Data) {
        guard let c = connection else { return }
        queued += d.count
        c.send(content: d, completion: .contentProcessed { [weak self, weak c] e in
            guard let self, let c, self.connection === c else { return }
            self.queued -= d.count
            if e != nil { self.lost() }
        })
    }

    private func packet(_ kind: UInt8, _ flags: UInt8, _ time: Int64, _ d: Data) {
        var p = Data(capacity: 14 + d.count)
        p.append(kind); p.append(flags); p.put(UInt64(bitPattern: time)); p.put(UInt32(d.count)); p.append(d)
        write(p)
    }

    private func tellSound() { if ready { packet(5, 0, 0, Data("sound=\(state.sound.rawValue)".utf8)) } }

    // MARK: Once a second

    private func second() {
        let t = ProcessInfo.processInfo.systemUptime
        if !ready, connection == nil, t - tryingSince > (everConnected ? 90 : 25) { giveUp() }
        let late = offered > 0 ? Double(tooLate) / Double(offered) : 0
        offered = 0; tooLate = 0
        let hot = ProcessInfo.processInfo.thermalState == .serious || ProcessInfo.processInfo.thermalState == .critical
        let before = tuner.level
        if ready, encoder != nil, tuner.second(late: late, hot: hot) {
            if tuner.level != before { closeEncoder() } else { setRate() }
            state.level = tuner.level; state.lowered = tuner.reason; publish()
        }
        if plan.sound {
            let s: SendState.Sound = t - lastLoud < 8 ? .on : .silent
            if s != state.sound { state.sound = s; publish(); tellSound() }
        }
        // A screen that doesn't move brings no new pictures; the studio still needs one now and then.
        if ready, let last, t - lastFrame > 0.9 { encode(last) }
    }

    // MARK: Picture

    /// A picture of the screen. iOS always gives it upright, with a note saying how the game is turned.
    func video(_ s: CMSampleBuffer) {
        guard let b = CMSampleBufferGetImageBuffer(s) else { return }
        let o = (CMGetAttachment(s, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.uint32Value ?? 1
        q.sync {
            guard !ended else { return }
            let t = ProcessInfo.processInfo.systemUptime, step = 1 / Double(tuner.level.fps)
            guard t >= nextFrame - step * 0.25 else { return }
            nextFrame = max(nextFrame, t - step / 2) + step
            if ready {
                offered += 1
                if queued > tuner.bitrate / 8 / 6 { tooLate += 1 }
                // Far behind: leave this picture out instead of making everything later.
                if queued > tuner.bitrate / 8 * 2 / 3 { return }
            }
            guard let p = prepare(b, CGImagePropertyOrientation(rawValue: o) ?? .up) else { return }
            last = p
            if ready { encode(p) }
        }
    }

    private func prepare(_ b: CVPixelBuffer, _ o: CGImagePropertyOrientation) -> CVPixelBuffer? {
        let w = CVPixelBufferGetWidth(b), h = CVPixelBufferGetHeight(b)
        let k = min(1, Double(tuner.level.shortSide) / Double(min(w, h)))
        func even(_ v: Int) -> Int { Int((Double(v) * k / 2).rounded()) * 2 }
        if scaler == nil {
            VTPixelTransferSessionCreate(allocator: nil, pixelTransferSessionOut: &scaler)
            if let scaler { VTSessionSetProperty(scaler, key: kVTPixelTransferPropertyKey_RealTime, value: kCFBooleanTrue) }
        }
        guard let scaler, let small = Self.buffer(&scaledPool, even(w), even(h)), VTPixelTransferSessionTransferImage(scaler, from: b, to: small) == noErr else { return nil }
        let turn: CFString
        switch o {
        // iOS says to which side the game's top points, so it has to be turned back the other way.
        case .right, .rightMirrored: turn = kVTRotation_CCW90
        case .left, .leftMirrored: turn = kVTRotation_CW90
        case .down, .downMirrored: turn = kVTRotation_180
        default: return small
        }
        let side = turn != kVTRotation_180
        if turner == nil { VTPixelRotationSessionCreate(nil, &turner) }
        guard let turner, let out = Self.buffer(&turnedPool, side ? even(h) : even(w), side ? even(w) : even(h)) else { return small }
        VTSessionSetProperty(turner, key: kVTPixelRotationPropertyKey_Rotation, value: turn)
        return VTPixelRotationSessionRotateImage(turner, small, out) == noErr ? out : small
    }

    private static func buffer(_ pool: inout CVPixelBufferPool?, _ w: Int, _ h: Int) -> CVPixelBuffer? {
        if let p = pool, let a = CVPixelBufferPoolGetPixelBufferAttributes(p) as? [String: Any], a[kCVPixelBufferWidthKey as String] as? Int != w || a[kCVPixelBufferHeightKey as String] as? Int != h { pool = nil }
        if pool == nil {
            let a: [CFString: Any] = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange, kCVPixelBufferWidthKey: w, kCVPixelBufferHeightKey: h,
                                      kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary]
            CVPixelBufferPoolCreate(nil, [kCVPixelBufferPoolMinimumBufferCountKey: 2] as CFDictionary, a as CFDictionary, &pool)
        }
        guard let pool else { return nil }
        var b: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &b)
        return b
    }

    private func closeEncoder() {
        if let e = encoder { VTCompressionSessionInvalidate(e) }
        encoder = nil; size = (0, 0)
    }

    private func setRate() {
        guard let e = encoder else { return }
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_AverageBitRate, value: tuner.bitrate as CFNumber)
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_DataRateLimits, value: [tuner.bitrate / 8 * 3 / 2, 1] as CFArray)
    }

    private func openEncoder(_ w: Int, _ h: Int) {
        closeEncoder()
        VTCompressionSessionCreate(allocator: nil, width: Int32(w), height: Int32(h), codecType: kCMVideoCodecType_H264, encoderSpecification: nil,
                                   imageBufferAttributes: nil, compressedDataAllocator: nil, outputCallback: nil, refcon: nil, compressionSessionOut: &encoder)
        guard let e = encoder else { return }
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_Main_AutoLevel)
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 2 as CFNumber)
        VTSessionSetProperty(e, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: tuner.level.fps as CFNumber)
        setRate()
        VTCompressionSessionPrepareToEncodeFrames(e)
        size = (w, h); needConfig = true; forceKey = true
        state.width = w; state.height = h; publish()
    }

    private func encode(_ b: CVPixelBuffer) {
        let w = CVPixelBufferGetWidth(b), h = CVPixelBufferGetHeight(b)
        if encoder == nil || size != (w, h) { openEncoder(w, h) }
        guard let e = encoder else { return }
        lastFrame = ProcessInfo.processInfo.systemUptime
        let stamp = max(lastStamp + 1, Int64(lastFrame * 1_000_000)); lastStamp = stamp
        let options = forceKey ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        forceKey = false
        let status = VTCompressionSessionEncodeFrame(e, imageBuffer: b, presentationTimeStamp: CMTime(value: stamp, timescale: 1_000_000), duration: .invalid,
                                                     frameProperties: options, infoFlagsOut: nil) { [weak self] s, _, sample in
            guard s == noErr, let sample else { return }
            self?.q.async { if self?.encoder === e { self?.send(sample, stamp, w, h) } }
        }
        if status != noErr { closeEncoder() }
    }

    private func send(_ s: CMSampleBuffer, _ stamp: Int64, _ w: Int, _ h: Int) {
        guard ready, !ended, let block = CMSampleBufferGetDataBuffer(s) else { return }
        let code = Data([0, 0, 0, 1])
        let notes = (CMSampleBufferGetSampleAttachmentsArray(s, createIfNecessary: false) as? [[CFString: Any]])?.first
        let key = !(notes?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false)
        if needConfig {
            guard key, let f = CMSampleBufferGetFormatDescription(s) else { forceKey = true; return }
            var sets: [Data] = []
            for i in 0..<2 {
                var p: UnsafePointer<UInt8>?, n = 0
                guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(f, parameterSetIndex: i, parameterSetPointerOut: &p, parameterSetSizeOut: &n, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let p else { return }
                sets.append(code + Data(bytes: p, count: n))
            }
            var d = Data(); d.put(UInt32(w)); d.put(UInt32(h)); d.put(UInt32(sets[0].count))
            packet(1, 0, 0, d + sets[0] + sets[1])
            needConfig = false
        }
        // Apple's lengths become start codes, which is what every other decoder reads.
        let n = CMBlockBufferGetDataLength(block)
        var d = Data(count: n)
        guard d.withUnsafeMutableBytes({ CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: n, destination: $0.baseAddress!) }) == noErr else { return }
        var i = 0
        while i + 4 <= n {
            let len = Int(d[i]) << 24 | Int(d[i + 1]) << 16 | Int(d[i + 2]) << 8 | Int(d[i + 3])
            d.replaceSubrange(i..<i + 4, with: code)
            i += 4 + len
        }
        packet(2, key ? 1 : 0, stamp, d)
    }

    // MARK: Sound

    /// The game's own sound. You keep hearing it on this phone.
    func sound(_ s: CMSampleBuffer) {
        guard plan.sound, let f = CMSampleBufferGetFormatDescription(s) else { return }
        soundQ.sync {
            let from = AVAudioFormat(cmAudioFormatDescription: f), n = AVAudioFrameCount(CMSampleBufferGetNumSamples(s))
            guard n > 0, let input = AVAudioPCMBuffer(pcmFormat: from, frameCapacity: n) else { return }
            input.frameLength = n
            guard CMSampleBufferCopyPCMDataIntoAudioBufferList(s, at: 0, frameCount: Int32(n), into: input.mutableAudioBufferList) == noErr else { return }
            if converter?.inputFormat != from {
                converter = AVAudioConverter(from: from, to: Self.stereo)
                if from.channelCount == 1 { converter?.channelMap = [0, 0] }
            }
            guard let converter, let out = AVAudioPCMBuffer(pcmFormat: Self.stereo, frameCapacity: AVAudioFrameCount(Double(n) * 44100 / from.sampleRate) + 64) else { return }
            var given = false
            converter.convert(to: out, error: nil) { _, status in
                if given { status.pointee = .noDataNow; return nil }
                given = true; status.pointee = .haveData; return input
            }
            guard out.frameLength > 0, let p = out.int16ChannelData?[0] else { return }
            let count = Int(out.frameLength) * 2
            let loud = (0..<count).contains { p[$0] > 60 || p[$0] < -60 }, d = Data(bytes: p, count: count * 2)
            let stamp = Int64(CMSampleBufferGetPresentationTimeStamp(s).seconds * 1_000_000)
            q.async { [self] in
                if loud { lastLoud = ProcessInfo.processInfo.systemUptime }
                // Sound is small, but on a stuck network it must not pile up either.
                if ready, !ended, queued < 2_000_000 { packet(3, 0, stamp, d) }
            }
        }
    }
}

extension Data {
    mutating func put<T: FixedWidthInteger>(_ v: T) where T: UnsignedInteger { Swift.withUnsafeBytes(of: v.bigEndian) { append(contentsOf: $0) } }
}

/// One broadcast: gets the plan from the app, sends, and tells the app how it's going.
final class SendJob: @unchecked Sendable {
    private(set) var sender: ScreenSender?
    private var server: NWListener?, stopped = false
    private let q = DispatchQueue(label: "job")

    /// `failed` gets a sentence for the user.
    func start(_ failed: @escaping (String) -> Void) {
        Task {
            let saved = UserDefaults.standard
            var plan = await Inside.ask(Inside.plan, SendPlan.self)
            // Started from Control Center with the app closed: the same as last time.
            if let plan { saved.set(try? JSONEncoder().encode(plan), forKey: "plan") }
            else { plan = saved.data(forKey: "plan").flatMap { try? JSONDecoder().decode(SendPlan.self, from: $0) } }
            if stopped { return }
            let s = ScreenSender(plan ?? SendPlan(level: .automatic))
            s.onFailed = failed
            server = Inside.serve(Inside.state, on: q) { [weak s] in (try? JSONEncoder().encode(s?.now)) ?? Data() }
            sender = s
            s.start()
        }
    }

    func stop() { stopped = true; server?.cancel(); server = nil; sender?.stop(); sender = nil }
}
