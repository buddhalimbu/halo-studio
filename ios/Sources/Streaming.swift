import AVFoundation
import HaishinKit
import Photos
import RTMPHaishinKit
import VideoToolbox

enum LiveState { case idle, connecting, live, reconnecting, failed, recording }

struct LiveStats {
    var state = LiveState.idle
    var startedAt: Date?
    var kbps = 0
    var targetKbps = 0
    var recording = false
    var message = ""
}

struct LiveConfig {
    var server: String?
    var key = ""
    var format = OutputFormat()
    var kbps = 4500
    var record = false
}

private enum Media: @unchecked Sendable {
    case video(CMSampleBuffer)
    case audio(AVAudioPCMBuffer, AVAudioTime)
}

/// The RTMP/RTMPS connection and the optional recording.
@MainActor
final class StreamEngine: ObservableObject {
    @Published private(set) var stats = LiveStats()
    private var config: LiveConfig?
    private var connection: RTMPConnection?
    private var stream: RTMPStream?
    private var tasks: [Task<Void, Never>] = []
    private var retry = 1.0
    private var attempt = 0
    private let feed = Feed()

    /// Hands frames over from the camera and mixer queues, in order.
    private final class Feed: @unchecked Sendable {
        private let lock = NSLock()
        private var out: AsyncStream<Media>.Continuation?
        private var recorder: Recorder?
        func set(_ c: AsyncStream<Media>.Continuation?) { lock.withLock { out?.finish(); out = c } }
        func set(_ r: Recorder?) { lock.withLock { recorder = r } }
        func send(_ m: Media) { lock.withLock { out }?.yield(m) }
        var recording: Recorder? { lock.withLock { recorder } }
    }

    nonisolated func push(video: CMSampleBuffer, pixels: CVPixelBuffer, at t: CMTime) {
        feed.send(.video(video))
        feed.recording?.append(pixels, at: t)
    }

    nonisolated func push(audio: CMSampleBuffer) {
        feed.recording?.append(audio)
        guard let d = CMSampleBufferGetFormatDescription(audio), let f = AVAudioFormat(cmAudioFormatDescription: d) as AVAudioFormat? else { return }
        let n = AVAudioFrameCount(CMSampleBufferGetNumSamples(audio))
        guard n > 0, let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: n) else { return }
        b.frameLength = n
        guard CMSampleBufferCopyPCMDataIntoAudioBufferList(audio, at: 0, frameCount: Int32(n), into: b.mutableAudioBufferList) == noErr else { return }
        let host = AVAudioTime.hostTime(forSeconds: CMSampleBufferGetPresentationTimeStamp(audio).seconds)
        feed.send(.audio(b, AVAudioTime(hostTime: host)))
    }

    func start(_ c: LiveConfig) {
        guard config == nil else { return }
        config = c
        retry = 1
        stats = LiveStats(state: c.server == nil ? .recording : .connecting, startedAt: Date(), targetKbps: c.kbps, recording: c.record)
        if c.record { feed.set(Recorder(c.format, kbps: c.kbps)) }
        if c.server != nil { connect() }
    }

    func reconnect() {
        guard config?.server != nil else { return }
        retry = 1
        stats.state = .connecting; stats.message = ""
        connect()
    }

    private func connect() {
        guard let c = config, let server = c.server else { return }
        disconnect()
        attempt += 1
        let mine = attempt
        let connection = RTMPConnection(fourCcList: nil, videoFourCcInfoMap: nil, audioFourCcInfoMap: nil)
        let stream = RTMPStream(connection: connection)
        self.connection = connection; self.stream = stream
        tasks = [Task { [weak self] in
            do {
                try await stream.setVideoSettings(VideoCodecSettings(
                    videoSize: CGSize(width: c.format.width, height: c.format.height), bitRate: c.kbps * 1000,
                    profileLevel: kVTProfileLevel_H264_High_AutoLevel as String, scalingMode: .trim, bitRateMode: .average,
                    maxKeyFrameIntervalDuration: 2, allowFrameReordering: false, expectedFrameRate: Double(c.format.fps)))
                try await stream.setAudioSettings(AudioCodecSettings(bitRate: 128_000))
                await stream.setBitRateStrategy(StreamVideoAdaptiveBitRateStrategy(mamimumVideoBitrate: c.kbps * 1000))
                let status = await connection.status
                _ = try await connection.connect(server)
                _ = try await stream.publish(c.key)
                guard let self, self.attempt == mine else { return }
                self.live(stream)
                for await s in status {
                    if s.code == RTMPConnection.Code.connectClosed.rawValue || s.code == RTMPConnection.Code.connectFailed.rawValue {
                        self.lost("the connection closed", mine); return
                    }
                }
            } catch {
                guard let self, !Task.isCancelled else { return }
                self.lost(Self.explain(error), mine)
            }
        }]
    }

    private func live(_ stream: RTMPStream) {
        retry = 1
        stats.state = .live; stats.message = ""
        let (media, c) = AsyncStream.makeStream(of: Media.self, bufferingPolicy: .bufferingNewest(90))
        feed.set(c)
        tasks.append(Task.detached(priority: .userInitiated) {
            for await m in media {
                switch m {
                case .video(let s): await stream.append(s)
                case .audio(let b, let t): await stream.append(b, when: t)
                }
            }
        })
        tasks.append(Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                let bytes = await stream.info.currentBytesPerSecond, target = await stream.videoSettings.bitRate
                guard let self, !Task.isCancelled else { return }
                self.stats.kbps = bytes * 8 / 1000; self.stats.targetKbps = target / 1000
            }
        })
    }

    private func lost(_ why: String, _ mine: Int) {
        guard config != nil, attempt == mine else { return }
        disconnect()
        stats.kbps = 0
        if retry > 30 {
            stats.state = .failed
            stats.message = "Can't reach the server: \(why). Check the key and your connection, then tap Reconnect."
            return
        }
        stats.state = .reconnecting
        stats.message = "Trying again in \(Int(retry)) s (\(why))"
        let wait = retry
        retry *= 2
        tasks = [Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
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

    private func disconnect() {
        feed.set(nil as AsyncStream<Media>.Continuation?)
        tasks.forEach { $0.cancel() }
        tasks = []
        if let c = connection, let s = stream { Task { _ = try? await s.close(); try? await c.close() } }
        connection = nil; stream = nil
    }

    func stop() {
        config = nil
        attempt += 1
        disconnect()
        stats = LiveStats()
        if let r = feed.recording {
            feed.set(nil as Recorder?)
            stats.message = "Saving your recording…"
            Task { stats.message = await r.finish() }
        }
    }
}

/// Writes an .mp4 and puts it in Photos.
final class Recorder: @unchecked Sendable {
    private let queue = DispatchQueue(label: "recorder")
    private let file = FileManager.default.temporaryDirectory.appendingPathComponent("SajiloLive-\(Int(Date().timeIntervalSince1970)).mp4")
    private var writer: AVAssetWriter?
    private let video: AVAssetWriterInput
    private let audio: AVAssetWriterInput
    private let adaptor: AVAssetWriterInputPixelBufferAdaptor
    private var begun = false

    init(_ f: OutputFormat, kbps: Int) {
        writer = try? AVAssetWriter(outputURL: file, fileType: .mp4)
        video = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: f.width, AVVideoHeightKey: f.height,
            AVVideoCompressionPropertiesKey: [AVVideoAverageBitRateKey: kbps * 1000],
        ])
        audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 96000,
        ])
        video.expectsMediaDataInRealTime = true; audio.expectsMediaDataInRealTime = true
        adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: nil)
        writer?.add(video); writer?.add(audio)
        writer?.startWriting()
    }

    func append(_ b: CVPixelBuffer, at t: CMTime) {
        queue.async { [self] in
            guard let w = writer, w.status == .writing else { return }
            if !begun { w.startSession(atSourceTime: t); begun = true }
            if video.isReadyForMoreMediaData { adaptor.append(b, withPresentationTime: t) }
        }
    }

    func append(_ s: CMSampleBuffer) {
        queue.async { [self] in
            if begun, writer?.status == .writing, audio.isReadyForMoreMediaData { audio.append(s) }
        }
    }

    func finish() async -> String {
        await withCheckedContinuation { c in
            queue.async { [self] in
                guard let w = writer, begun, w.status == .writing else { w_cancel(); c.resume(); return }
                video.markAsFinished(); audio.markAsFinished()
                w.finishWriting { c.resume() }
            }
        }
        guard writer?.status == .completed else { return "The recording could not be saved." }
        let ok = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        guard ok == .authorized || ok == .limited else { return "Allow Photos in Settings to save recordings." }
        let file = file
        do {
            try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: file) }
            try? FileManager.default.removeItem(at: file)
            return "Recording saved to Photos"
        } catch { return "The recording could not be saved: \(error.localizedDescription)" }
    }

    private func w_cancel() { writer?.cancelWriting() }
}
