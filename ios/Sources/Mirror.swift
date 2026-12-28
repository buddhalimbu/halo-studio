import AVFoundation
import Network
import UIKit
import VideoToolbox

/// Another phone's screen over Wi-Fi: the receiving end of "Send this phone's screen" in
/// Sajilo Live for Android and iPhone. The phone finds this one by itself, connects and sends H.264 video
/// and, on Android 10 and newer, the game's sound.
///
/// Each packet: type (1 byte), flags (1), time in µs (8), length (4), content. All big-endian.
final class MirrorReceiver: @unchecked Sendable {
    private enum Kind: UInt8 { case hello = 0, config, frame, audio, bye, info }
    private static let magic: UInt32 = 0x48414C4D, version: UInt32 = 1, port: UInt16 = 47800

    private let queue = DispatchQueue(label: "mirror", qos: .userInteractive)
    private var listener: NWListener?
    private var client: NWConnection?
    private var decoder: VTDecompressionSession?
    private var format: CMVideoFormatDescription?
    private var waitingForKey = true
    private var sender = "", trouble = ""
    private var width = 0, height = 0, frames = 0, bytes = 0
    private var lastData = 0.0, lastSound = 0.0
    private var ticker: DispatchSourceTimer?
    private let soundLock = NSLock()
    private var _lastLoud = -100.0, _soundNote = ""
    /// When the game sound was last really audible, not just arriving.
    var lastLoud: Double { soundLock.withLock { _lastLoud } }
    /// What the game phone says about its sound: on, silent, off, old, permission, failed; empty = an older build.
    var soundNote: String { soundLock.withLock { _soundNote } }
    let name = String("Sajilo Live \(UIDevice.current.name)".prefix(40))

    var onVideo: ((CVPixelBuffer) -> Void)?
    /// 44.1 kHz stereo, 16-bit.
    var onSound: ((Data) -> Void)?
    var onGone: (() -> Void)?
    var onStatus: ((SourceStatus) -> Void)?

    func start() { queue.async { [self] in if listener == nil { listen(on: Self.port) } } }

    func stop() {
        queue.async { [self] in
            ticker?.cancel(); ticker = nil
            listener?.cancel(); listener = nil
            drop()
            send(SourceStatus())
        }
    }

    /// The other phone connects again by itself.
    func reconnect() { queue.async { [self] in if listener == nil { listen(on: Self.port) } else { drop(); publish() } } }

    private func listen(on port: UInt16) {
        let tcp = NWProtocolTCP.Options(); tcp.noDelay = true; tcp.enableKeepalive = true
        let p = NWParameters(tls: nil, tcp: tcp); p.allowLocalEndpointReuse = true
        guard let l = try? (port == 0 ? NWListener(using: p) : NWListener(using: p, on: NWEndpoint.Port(rawValue: port)!)) else {
            if port != 0 { listen(on: 0) }
            return
        }
        l.service = NWListener.Service(name: name, type: "_halomirror._tcp")
        l.newConnectionHandler = { [weak self] c in self?.accept(c) }
        l.stateUpdateHandler = { [weak self, weak l] s in
            guard let self, let l, self.listener === l else { return }
            switch s {
            case .ready: self.trouble = ""
            case .waiting(let e): self.trouble = Self.explain(e)
            case .failed(let e):
                l.cancel(); self.listener = nil
                if port != 0 { self.listen(on: 0) } else { self.trouble = Self.explain(e) }
            default: break
            }
            self.publish()
        }
        listener = l
        l.start(queue: queue)
        if ticker == nil {
            let t = DispatchSource.makeTimerSource(queue: queue)
            t.schedule(deadline: .now() + 1, repeating: 1)
            t.setEventHandler { [weak self] in self?.second() }
            t.resume(); ticker = t
        }
    }

    private static func explain(_ e: NWError) -> String {
        if case .dns(let c) = e, c == -65570 { return "Turn on Local Network for Sajilo Live in the iPhone's Settings, then tap Reconnect" }
        return "Can't listen for the other phone (\(e.localizedDescription)). Check Wi-Fi, and Local Network for Sajilo Live in Settings"
    }

    // MARK: Connection

    private func accept(_ c: NWConnection) {
        drop()
        client = c
        lastData = Compositor.now
        c.stateUpdateHandler = { [weak self, weak c] s in
            guard let self, let c, self.client === c else { return }
            switch s { case .failed, .cancelled: self.drop(); self.publish(); default: break }
        }
        c.start(queue: queue)
        read(c, 8) { [weak self] d in
            guard let self else { return }
            guard d.u32(0) == Self.magic else { self.drop(); return }
            guard d.u32(4) == Self.version else {
                self.trouble = "Sajilo Live on the other phone is a different version (\(d.u32(4)))"
                self.drop(); self.publish(); return
            }
            self.trouble = ""; self.publish(); self.packet(c)
        }
    }

    private func read(_ c: NWConnection, _ n: Int, _ then: @escaping (Data) -> Void) {
        if n == 0 { return then(Data()) }
        c.receive(minimumIncompleteLength: n, maximumLength: n) { [weak self] d, _, _, e in
            guard let self, self.client === c else { return }
            guard e == nil, let d, d.count == n else { self.drop(); self.publish(); return }
            self.lastData = Compositor.now
            then(Data(d))
        }
    }

    private func packet(_ c: NWConnection) {
        read(c, 14) { [weak self] h in
            guard let self else { return }
            let length = Int(h.u32(10))
            guard length <= 8 * 1024 * 1024 else { self.drop(); self.publish(); return }
            self.read(c, length) { [weak self] d in
                guard let self else { return }
                self.bytes += length
                switch Kind(rawValue: h[0]) {
                case .hello: self.sender = String(String(decoding: d, as: UTF8.self).prefix(40)); self.publish()
                case .config: self.configure(d)
                case .frame: self.decode(d, key: h[1] & 1 == 1)
                case .audio: self.heard(d); self.onSound?(d)
                case .info: let t = String(decoding: d, as: UTF8.self); self.soundLock.withLock { self._soundNote = t.hasPrefix("sound=") ? String(t.dropFirst(6)) : "" }
                case .bye: self.drop(); self.publish(); return
                case nil: break
                }
                self.packet(c)
            }
        }
    }

    private func heard(_ d: Data) {
        lastSound = Compositor.now
        let loud = d.withUnsafeBytes { p in p.bindMemory(to: Int16.self).contains { Int16(littleEndian: $0) > 60 || Int16(littleEndian: $0) < -60 } }
        if loud { soundLock.withLock { _lastLoud = lastSound } }
    }

    private func drop() {
        soundLock.withLock { _soundNote = "" }
        let had = client != nil
        client?.stateUpdateHandler = nil; client?.cancel(); client = nil
        closeDecoder()
        sender = ""; width = 0; height = 0
        if had { onGone?() }
    }

    // MARK: Video

    private static func units(_ d: Data) -> [Range<Int>] {
        var out: [Range<Int>] = [], start = -1
        d.withUnsafeBytes { (p: UnsafeRawBufferPointer) in
            var i = 0
            let n = p.count
            while i + 2 < n {
                if p[i + 2] > 1 { i += 3; continue }
                if p[i] == 0, p[i + 1] == 0, p[i + 2] == 1 {
                    if start >= 0 { out.append(start..<(i > start && p[i - 1] == 0 ? i - 1 : i)) }
                    start = i + 3; i += 3
                } else { i += 1 }
            }
            if start >= 0, start < n { out.append(start..<n) }
        }
        return out.filter { !$0.isEmpty }
    }

    private func configure(_ d: Data) {
        guard d.count > 12 else { return }
        width = Int(d.u32(0)); height = Int(d.u32(4))
        let split = 12 + Int(d.u32(8))
        guard split <= d.count else { return }
        var sets: [UInt8: Data] = [:]
        for part in [Data(d[12..<split]), Data(d[split...])] {
            for r in Self.units(part) { sets[part[r.lowerBound] & 31] = part.subdata(in: r) }
        }
        closeDecoder()
        guard let sps = sets[7], let pps = sets[8] else { return }
        var f: CMVideoFormatDescription?
        sps.withUnsafeBytes { a in
            pps.withUnsafeBytes { b in
                let p = [a.bindMemory(to: UInt8.self).baseAddress!, b.bindMemory(to: UInt8.self).baseAddress!], s = [sps.count, pps.count]
                _ = CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: p, parameterSetSizes: s, nalUnitHeaderLength: 4, formatDescriptionOut: &f)
            }
        }
        format = f
        openDecoder()
        publish()
    }

    private func openDecoder() {
        guard let format else { return }
        let want: [CFString: Any] = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
                                     kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary, kCVPixelBufferMetalCompatibilityKey: true]
        VTDecompressionSessionCreate(allocator: nil, formatDescription: format, decoderSpecification: nil, imageBufferAttributes: want as CFDictionary, outputCallback: nil, decompressionSessionOut: &decoder)
        if let decoder { VTSessionSetProperty(decoder, key: kVTDecompressionPropertyKey_RealTime, value: kCFBooleanTrue) }
        waitingForKey = true
    }

    private func closeDecoder() {
        if let d = decoder { VTDecompressionSessionWaitForAsynchronousFrames(d); VTDecompressionSessionInvalidate(d) }
        decoder = nil
    }

    private func decode(_ d: Data, key: Bool) {
        if decoder == nil, key { openDecoder() }
        guard let decoder, let format else { return }
        if waitingForKey { if key { waitingForKey = false } else { return } }
        // Start codes become lengths, which is what Apple's decoder reads.
        var body = Data(capacity: d.count + 16)
        for r in Self.units(d) where ![7, 8, 9].contains(d[r.lowerBound] & 31) {
            withUnsafeBytes(of: UInt32(r.count).bigEndian) { body.append(contentsOf: $0) }
            body.append(d[r])
        }
        guard !body.isEmpty else { return }
        var block: CMBlockBuffer?
        CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: body.count, blockAllocator: nil, customBlockSource: nil,
                                           offsetToData: 0, dataLength: body.count, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
        guard let block else { return }
        body.withUnsafeBytes { _ = CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: body.count) }
        var sample: CMSampleBuffer?, size = body.count
        CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil,
                                  sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample)
        guard let sample else { return }
        let status = VTDecompressionSessionDecodeFrame(decoder, sampleBuffer: sample, flags: [._EnableAsynchronousDecompression, ._1xRealTimePlayback], infoFlagsOut: nil) { [weak self] s, _, image, _, _ in
            guard let self, s == noErr, let image else { return }
            self.onVideo?(image)
            self.queue.async { self.frames += 1 }
        }
        // The decoder is lost when the app was in the background; the next full picture starts it again.
        if status != noErr { closeDecoder() }
    }

    // MARK: Status

    private func second() {
        if client != nil, Compositor.now - lastData > 15 { drop() }
        publish(); frames = 0; bytes = 0
    }

    private func publish() {
        guard let listener else { return }
        var s = SourceStatus()
        if client != nil, decoder != nil {
            s.state = .connected; s.width = width; s.height = height; s.fps = frames
            s.audio = Compositor.now - lastSound < 1.5 ? "Receiving" : "Waiting"
            s.message = "Mirroring \(sender.isEmpty ? "the game phone" : sender)"
        } else if client != nil {
            s.state = .connecting; s.message = "Game phone connected, waiting for its screen"
        } else if !trouble.isEmpty {
            s.state = .error; s.message = trouble
        } else {
            s.state = .waiting
            s.message = "On the game phone open Sajilo Live, tap Send this phone's screen and pick \"\(name)\". Both phones must be on the same Wi-Fi."
            if let a = Self.address(), let p = listener.port?.rawValue, p > 0 { s.message += " If it isn't listed, type \(a):\(p)" }
        }
        send(s)
    }

    private func send(_ s: SourceStatus) { DispatchQueue.main.async { self.onStatus?(s) } }

    /// What the QR code on this phone says; nil until it is listening on a network.
    func pairCode() -> PairCode? {
        guard let port = queue.sync(execute: { listener?.port?.rawValue }), port > 0 else { return nil }
        let list = LocalNet.mine().prefix(4).map { PairCode.Address(host: $0.host, port: port) }
        return list.isEmpty ? nil : PairCode(addresses: Array(list), name: name)
    }

    static func address() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?, found: [String: String] = [:]
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var p = list
        while let i = p?.pointee {
            if let a = i.ifa_addr, a.pointee.sa_family == UInt8(AF_INET) {
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(a, socklen_t(a.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 { found[String(cString: i.ifa_name)] = String(cString: host) }
            }
            p = i.ifa_next
        }
        return found["en0"] ?? found["bridge100"]
    }
}

private extension Data {
    /// Only for data that starts at index 0.
    func u32(_ i: Int) -> UInt32 { UInt32(self[i]) << 24 | UInt32(self[i + 1]) << 16 | UInt32(self[i + 2]) << 8 | UInt32(self[i + 3]) }
}
