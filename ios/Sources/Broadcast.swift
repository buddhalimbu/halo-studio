import AVFoundation
import HaishinKit
import Photos
import RTMPHaishinKit
import VideoToolbox

enum Platform: String, Codable, CaseIterable, Identifiable {
    case youtube, facebook, tiktok, custom
    var id: String { rawValue }
    var label: String { ["youtube": "YouTube", "facebook": "Facebook", "tiktok": "TikTok", "custom": "Custom RTMP"][rawValue]! }
    var server: String {
        switch self {
        case .youtube: return "rtmps://a.rtmps.youtube.com:443/live2"
        case .facebook: return "rtmps://live-api-s.facebook.com:443/rtmp"
        default: return ""
        }
    }
    var help: String {
        switch self {
        case .youtube: return "YouTube Studio > Go live > Stream > Stream key"
        case .facebook: return "Facebook Live Producer > Streaming software > Stream key"
        case .tiktok: return "TikTok LIVE Producer (accounts with LIVE access) shows a Server URL and a Stream key; paste both"
        case .custom: return "Any rtmp:// or rtmps:// server URL and its key"
        }
    }
}

struct Destination: Identifiable, Equatable {
    var platform: Platform
    var server: String
    var key = ""
    var enabled = false
    var id: String { platform.rawValue }

    var problem: String? {
        let s = server.trimmingCharacters(in: .whitespaces)
        if s.isEmpty { return "Add the server URL for \(platform.label)" }
        if !s.hasPrefix("rtmp://"), !s.hasPrefix("rtmps://") { return "The \(platform.label) server must start with rtmp:// or rtmps://" }
        if key.trimmingCharacters(in: .whitespaces).isEmpty, platform != .custom { return "Add the stream key for \(platform.label)" }
        return nil
    }
    /// Server and key as sent; without a key, the last part of the address is the key.
    var target: (String, String) {
        var s = server.trimmingCharacters(in: .whitespacesAndNewlines), k = key.trimmingCharacters(in: .whitespacesAndNewlines)
        while s.hasSuffix("/") { s.removeLast() }
        while k.hasPrefix("/") { k.removeFirst() }
        if k.isEmpty, let i = s.lastIndex(of: "/") { k = String(s[s.index(after: i)...]); s = String(s[..<i]) }
        return (s, k)
    }
}

enum Phase: String { case connecting = "Connecting", live = "Live", retrying = "Reconnecting", failed = "Failed" }
struct OutputState: Equatable { var phase = Phase.connecting; var message = "" }

/// Encodes once and sends the same picture and sound to every platform and the recording.
@MainActor
final class Broadcast: ObservableObject {
    @Published private(set) var outputs: [String: OutputState] = [:]
    @Published private(set) var startedAt: Date?
    @Published private(set) var live = false
    @Published private(set) var recording = false
    @Published private(set) var kbps = 0
    @Published var saved = ""
    private var links: [Link] = []
    private var timer: Timer?
    nonisolated let engine = Encoder()
    var running: Bool { startedAt != nil }

    func start(_ f: OutputFormat, bitrate: Int, to list: [Destination], record: Bool) -> String? {
        guard !running else { return nil }
        guard engine.start(f, bitrate: bitrate, record: record) else { return "This phone's video encoder refused to start. Try 720p or a lower bitrate." }
        startedAt = Date(); live = !list.isEmpty; recording = record; kbps = 0; saved = ""
        outputs = Dictionary(uniqueKeysWithValues: list.map { ($0.id, OutputState()) })
        links = list.map { d in
            Link(d, f, bitrate, engine) { [weak self] s in if self?.running == true { self?.outputs[d.id] = s } }
        }
        links.forEach { $0.connect() }
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in MainActor.assumeIsolated { if let s = self { s.kbps = s.engine.takeKbps() } } }
        return nil
    }

    func stop() {
        guard running else { return }
        startedAt = nil; live = false; recording = false; outputs = [:]
        timer?.invalidate()
        links.forEach { $0.stop() }; links = []
        if let r = engine.stop() {
            saved = "Saving your recording…"
            Task { saved = await r.finish() }
        }
    }

    func reconnect(_ id: String) { links.first { $0.id == id }?.again() }
}

/// The connection to one platform. It reconnects by itself, waiting longer each time.
@MainActor
private final class Link {
    let id: String
    private let to: (String, String), format: OutputFormat, bitrate: Int, engine: Encoder
    private let report: (OutputState) -> Void
    private var connection: RTMPConnection?, stream: RTMPStream?
    private var tasks: [Task<Void, Never>] = []
    private var wait = 1.0, attempt = 0

    init(_ d: Destination, _ f: OutputFormat, _ b: Int, _ e: Encoder, _ r: @escaping (OutputState) -> Void) {
        id = d.id; to = d.target; format = f; bitrate = b; engine = e; report = r
    }

    func again() { wait = 1; report(OutputState()); connect() }

    func connect() {
        close()
        attempt += 1
        let mine = attempt, (server, key) = to, f = format, rate = bitrate, engine = engine, id = id
        let connection = RTMPConnection(fourCcList: nil, videoFourCcInfoMap: nil, audioFourCcInfoMap: nil)
        let stream = RTMPStream(connection: connection)
        self.connection = connection; self.stream = stream
        tasks = [Task { [weak self] in
            do {
                await stream.setBitRateStrategy(Watch(engine, id, rate))
                let status = await connection.status
                _ = try await connection.connect(server)
                _ = try await stream.publish(key) { old in
                    var m = old
                    m["width"] = Double(f.width); m["height"] = Double(f.height); m["framerate"] = Double(f.fps)
                    m["videocodecid"] = 7.0; m["videodatarate"] = Double(rate / 1000)
                    m["audiocodecid"] = 10.0; m["audiodatarate"] = 128.0; m["audiosamplerate"] = 44100.0; m["stereo"] = true
                    return m
                }
                guard let self, self.attempt == mine else { return }
                self.wait = 1
                self.report(OutputState(phase: .live))
                let packets = engine.attach(id)
                self.tasks.append(Task.detached(priority: .userInitiated) {
                    for await p in packets {
                        switch p { case .video(let s, _, _): await stream.append(s); case .audio(let b, let t): await stream.append(b, when: AVAudioTime(hostTime: AVAudioTime.hostTime(forSeconds: t))) }
                    }
                })
                for await s in status where s.code == RTMPConnection.Code.connectClosed.rawValue || s.code == RTMPConnection.Code.connectFailed.rawValue {
                    self.lost("the connection closed", mine); return
                }
            } catch {
                if let self, !Task.isCancelled { self.lost(Self.explain(error), mine) }
            }
        }]
    }

    private func lost(_ why: String, _ mine: Int) {
        guard attempt == mine else { return }
        close()
        if wait > 30 { report(OutputState(phase: .failed, message: "Can't reach the server: \(why). Check the key and your internet, then tap Reconnect.")); return }
        report(OutputState(phase: .retrying, message: "Trying again in \(Int(wait)) s (\(why))"))
        let w = wait; wait *= 2
        tasks = [Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(w * 1e9))
            if !Task.isCancelled { self?.connect() }
        }]
    }

    private static func explain(_ e: Error) -> String {
        switch e {
        case RTMPConnection.Error.unsupportedCommand: return "the server URL is not valid"
        case RTMPConnection.Error.connectionTimedOut, RTMPConnection.Error.requestTimedOut, RTMPStream.Error.requestTimedOut: return "the server didn't answer"
        case RTMPStream.Error.requestFailed, RTMPConnection.Error.requestFailed: return "the server refused the stream key"
        default: return "no connection"
        }
    }

    private func close() {
        engine.detach(id)
        tasks.forEach { $0.cancel() }; tasks = []
        if let c = connection, let s = stream { Task { _ = try? await s.close(); try? await c.close() } }
        connection = nil; stream = nil
    }

    func stop() { attempt += 1; close() }
}

/// Tells the encoder how well one platform's connection keeps up.
private final actor Watch: StreamBitRateStrategy {
    let mamimumVideoBitRate: Int
    let mamimumAudioBitRate = 128_000
    private let engine: Encoder, id: String
    init(_ e: Encoder, _ id: String, _ max: Int) { engine = e; self.id = id; mamimumVideoBitRate = max }
    func adjustBitrate(_ event: NetworkMonitorEvent, stream: some StreamConvertible) async {
        switch event {
        case .status(let r): engine.network(id, queued: r.currentQueueBytesOut, slow: false)
        case .publishInsufficientBWOccured(let r): engine.network(id, queued: r.currentQueueBytesOut, slow: true)
        case .reset: break
        }
    }
}

enum Packet: @unchecked Sendable {
    case video(CMSampleBuffer, Double, key: Bool)
    case audio(AVAudioCompressedBuffer, Double)
}

/// One H.264 and one AAC encoder for everything that goes out.
final class Encoder: @unchecked Sendable {
    private struct Out { var send: AsyncStream<Packet>.Continuation; var started = false }
    private let lock = NSLock()
    private var outs: [String: Out] = [:]
    private var recent: [(AVAudioCompressedBuffer, Double)] = []
    private var video: VTCompressionSession?
    private var recorder: Recorder?
    private var forceKey = false
    private var target = 0, now = 0, good = 0, bytes = 0

    private let sound = DispatchQueue(label: "encoder.sound", qos: .userInitiated)
    private var aac: AVAudioConverter?
    private var aacStart = 0.0, aacCount = 0

    func start(_ f: OutputFormat, bitrate: Int, record: Bool) -> Bool {
        var s: VTCompressionSession?
        guard VTCompressionSessionCreate(allocator: nil, width: Int32(f.width), height: Int32(f.height), codecType: kCMVideoCodecType_H264, encoderSpecification: nil,
                                         imageBufferAttributes: nil, compressedDataAllocator: nil, outputCallback: nil, refcon: nil, compressionSessionOut: &s) == noErr, let s else { return false }
        for (k, v) in [
            (kVTCompressionPropertyKey_RealTime, kCFBooleanTrue as CFTypeRef), (kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_High_AutoLevel),
            (kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse), (kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, 2 as CFNumber),
            (kVTCompressionPropertyKey_MaxKeyFrameInterval, (f.fps * 2) as CFNumber), (kVTCompressionPropertyKey_ExpectedFrameRate, f.fps as CFNumber),
            (kVTCompressionPropertyKey_ColorPrimaries, kCVImageBufferColorPrimaries_ITU_R_709_2), (kVTCompressionPropertyKey_TransferFunction, kCVImageBufferTransferFunction_ITU_R_709_2),
            (kVTCompressionPropertyKey_YCbCrMatrix, kCVImageBufferYCbCrMatrix_ITU_R_709_2),
        ] { VTSessionSetProperty(s, key: k, value: v) }
        VTCompressionSessionPrepareToEncodeFrames(s)
        let input = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 44100, channels: 2, interleaved: true)!
        var d = AudioStreamBasicDescription(mSampleRate: 44100, mFormatID: kAudioFormatMPEG4AAC, mFormatFlags: UInt32(MPEG4ObjectID.AAC_LC.rawValue),
                                            mBytesPerPacket: 0, mFramesPerPacket: 1024, mBytesPerFrame: 0, mChannelsPerFrame: 2, mBitsPerChannel: 0, mReserved: 0)
        let c = AVAudioFormat(streamDescription: &d).flatMap { AVAudioConverter(from: input, to: $0) }
        c?.bitRate = 128_000
        sound.sync { aac = c; aacCount = 0 }
        lock.withLock { video = s; target = bitrate; now = bitrate; good = 0; bytes = 0; recent = []; recorder = record ? Recorder(f) : nil }
        setRate(s, bitrate)
        return true
    }

    func stop() -> Recorder? {
        let (s, r) = lock.withLock { () -> (VTCompressionSession?, Recorder?) in
            defer { video = nil; recorder = nil; outs.values.forEach { $0.send.finish() }; outs = [:] }
            return (video, recorder)
        }
        if let s { VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid); VTCompressionSessionInvalidate(s) }
        return r
    }

    private func setRate(_ s: VTCompressionSession, _ rate: Int) {
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: rate as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: [Double(rate) / 8 * 1.5, 1.0] as CFArray)
    }

    func takeKbps() -> Int { lock.withLock { defer { bytes = 0 }; return bytes * 8 / 1000 } }

    // MARK: Platforms

    func attach(_ id: String) -> AsyncStream<Packet> {
        let (s, c) = AsyncStream.makeStream(of: Packet.self)
        lock.withLock { outs[id]?.send.finish(); outs[id] = Out(send: c); forceKey = true }
        return s
    }
    func detach(_ id: String) { lock.withLock { outs.removeValue(forKey: id)?.send.finish() } }

    /// Lowers quality when a connection can't keep up, and slowly brings it back.
    func network(_ id: String, queued: Int, slow: Bool) {
        lock.lock(); defer { lock.unlock() }
        guard let video, now > 0 else { return }
        if slow {
            good = 0
            now = max(target / 4, now * 8 / 10); setRate(video, now)
            // More than 3 seconds waiting: skip to the next full picture instead of falling further behind.
            if queued > now / 8 * 3 { outs[id]?.started = false; forceKey = true }
        } else if now < target {
            good += 1
            if good >= 5 * max(1, outs.count) { good = 0; now = min(target, now + target / 20); setRate(video, now) }
        }
    }

    // MARK: Input

    func push(_ pixels: CVPixelBuffer, _ t: CMTime) {
        guard let (s, force) = lock.withLock({ () -> (VTCompressionSession, Bool)? in
            guard let video else { return nil }
            defer { forceKey = false }
            return (video, forceKey)
        }) else { return }
        let options = force ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        VTCompressionSessionEncodeFrame(s, imageBuffer: pixels, presentationTimeStamp: t, duration: .invalid, frameProperties: options, infoFlagsOut: nil) { [weak self] status, _, sample in
            if status == noErr, let sample { self?.encoded(sample) }
        }
    }

    private func encoded(_ s: CMSampleBuffer) {
        let a = CMSampleBufferGetSampleAttachmentsArray(s, createIfNecessary: false) as? [[CFString: Any]]
        let key = !((a?.first?[kCMSampleAttachmentKey_NotSync] as? Bool) ?? false)
        let t = CMSampleBufferGetPresentationTimeStamp(s).seconds
        lock.lock(); defer { lock.unlock() }
        bytes += CMSampleBufferGetTotalSampleSize(s)
        recorder?.append(video: s, key: key)
        for (id, o) in outs {
            if !o.started {
                guard key else { continue }
                outs[id]?.started = true
                o.send.yield(.video(s, t, key: true))
                // Sound that was ready before the picture, so both start at the same moment.
                recent.filter { $0.1 >= t }.forEach { o.send.yield(.audio($0.0, $0.1)) }
            } else { o.send.yield(.video(s, t, key: key)) }
        }
    }

    func push(_ block: [Int16], _ t: Double) {
        guard lock.withLock({ video != nil }) else { return }
        sound.async { [self] in
            guard let aac, let b = AVAudioPCMBuffer(pcmFormat: aac.inputFormat, frameCapacity: 1024) else { return }
            lock.withLock { recorder }?.append(audio: block, aac.inputFormat, t)
            b.frameLength = 1024
            block.withUnsafeBytes { memcpy(b.mutableAudioBufferList.pointee.mBuffers.mData, $0.baseAddress, min($0.count, 4096)) }
            if aacCount == 0 { aacStart = t }
            var given = false
            while true {
                let out = AVAudioCompressedBuffer(format: aac.outputFormat, packetCapacity: 1, maximumPacketSize: aac.maximumOutputPacketSize)
                let r = aac.convert(to: out, error: nil) { _, status in
                    if given { status.pointee = .noDataNow; return nil }
                    given = true; status.pointee = .haveData; return b
                }
                guard r == .haveData, out.packetCount > 0 else { return }
                // AAC starts with 2112 samples of run-up.
                let at = aacStart + Double(aacCount * 1024 - 2112) / 44100
                aacCount += 1
                lock.withLock {
                    recent.append((out, at)); if recent.count > 20 { recent.removeFirst() }
                    for o in outs.values where o.started { o.send.yield(.audio(out, at)) }
                }
            }
        }
    }
}

/// Writes an .mp4 from the already encoded picture and puts it in Photos.
final class Recorder: @unchecked Sendable {
    private let queue = DispatchQueue(label: "recorder")
    private let file = FileManager.default.temporaryDirectory.appendingPathComponent("SajiloLive-\(Int(Date().timeIntervalSince1970)).mp4")
    private var writer: AVAssetWriter?, video: AVAssetWriterInput?, audio: AVAssetWriterInput?

    init(_ f: OutputFormat) {}

    func append(video s: CMSampleBuffer, key: Bool) {
        queue.async { [self] in
            if writer == nil {
                guard key, let w = try? AVAssetWriter(outputURL: file, fileType: .mp4) else { return }
                let v = AVAssetWriterInput(mediaType: .video, outputSettings: nil, sourceFormatHint: CMSampleBufferGetFormatDescription(s))
                let a = AVAssetWriterInput(mediaType: .audio, outputSettings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100, AVNumberOfChannelsKey: 2, AVEncoderBitRateKey: 128_000])
                v.expectsMediaDataInRealTime = true; a.expectsMediaDataInRealTime = true
                w.add(v); w.add(a)
                // Kept readable every few seconds, so a crash doesn't lose a long recording.
                w.movieFragmentInterval = CMTime(seconds: 10, preferredTimescale: 1)
                guard w.startWriting() else { return }
                w.startSession(atSourceTime: CMSampleBufferGetPresentationTimeStamp(s))
                writer = w; video = v; audio = a
            }
            if writer?.status == .writing, video?.isReadyForMoreMediaData == true { video?.append(s) }
        }
    }

    func append(audio pcm: [Int16], _ f: AVAudioFormat, _ t: Double) {
        queue.async { [self] in
            guard writer?.status == .writing, audio?.isReadyForMoreMediaData == true,
                  let s = Pcm.sample(pcm, f.formatDescription, frames: pcm.count / 2, at: CMTime(seconds: t, preferredTimescale: 1_000_000_000)) else { return }
            audio?.append(s)
        }
    }

    func finish() async -> String {
        await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
            queue.async { [self] in
                guard let w = writer, w.status == .writing else { c.resume(); return }
                video?.markAsFinished(); audio?.markAsFinished()
                w.finishWriting { c.resume() }
            }
        }
        guard let w = writer, w.status == .completed else { return "The recording could not be saved." }
        #if targetEnvironment(simulator)
        let keep = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("recording.mp4")
        try? FileManager.default.removeItem(at: keep)
        try? FileManager.default.copyItem(at: file, to: keep)
        return "Test recording saved"
        #else
        let ok = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard ok == .authorized || ok == .limited else { return "Allow Photos for Sajilo Live in Settings to save recordings." }
        let file = file
        do {
            try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: file) }
            try? FileManager.default.removeItem(at: file)
            return "Last recording saved to Photos"
        } catch { return "The recording could not be saved: \(error.localizedDescription)" }
        #endif
    }
}
