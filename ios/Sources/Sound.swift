import AVFoundation

/// One sound input: a ring of 44.1 kHz stereo samples with volume, mute, delay and a level meter.
final class Channel: @unchecked Sendable {
    let id: String, label: String
    private let lock = NSLock()
    private var ring = [Float](repeating: 0, count: 44100 * 2 * 2)
    private var readAt = 0, fill = 0, flowing = false
    private var _gain: Float = 1, _muted = false, _delay = 0, _level: Float = 0
    /// Samples kept ready, so small timing differences between phones can't be heard.
    private let cushion: Int

    init(_ id: String, _ label: String, cushion ms: Int) { self.id = id; self.label = label; cushion = 44100 * ms / 1000 * 2 }

    var gain: Float { get { lock.withLock { _gain } } set { lock.withLock { _gain = newValue } } }
    var muted: Bool { get { lock.withLock { _muted } } set { lock.withLock { _muted = newValue } } }
    var level: Float { lock.withLock { _level } }
    func setDelay(ms: Int) { lock.withLock { _delay = 44100 * ms / 1000 * 2; fill = 0; flowing = false } }
    func clear() { lock.withLock { fill = 0; flowing = false; _level = 0 } }

    /// Interleaved stereo samples.
    func push(_ n: Int, _ sample: (Int) -> Float) {
        lock.lock(); defer { lock.unlock() }
        let start = readAt + fill, size = ring.count
        for i in 0..<n { ring[(start + i) % size] = sample(i) }
        fill += n
        if fill > size { readAt = (readAt + fill - size) % size; fill = size }
    }

    /// Adds this input to the mix.
    func mix(into out: inout [Float]) {
        lock.lock(); defer { lock.unlock() }
        let want = _delay + cushion, size = ring.count
        if !flowing { if fill >= want + out.count { flowing = true } else { _level *= 0.8; return } }
        // Too much waiting means growing lateness: skip ahead.
        if fill > want + out.count + 44100 / 5 * 2 { let d = (fill - want - out.count) & ~1; readAt = (readAt + d) % size; fill -= d }
        let n = min(out.count, max(0, fill - _delay)) & ~1
        let g = _muted ? 0 : _gain
        var peak: Float = 0
        for i in 0..<n { let v = ring[(readAt + i) % size] * g; out[i] += v; peak = max(peak, abs(v)) }
        readAt = (readAt + n) % size; fill -= n
        if n < out.count { flowing = false }
        _level = max(min(1, peak), _level * 0.85)
    }
}

/// Mixes the inputs and hands out blocks of 1024 samples, timed on the phone's main clock.
final class Mixer: @unchecked Sendable {
    let mic = Channel("mic", "Microphone", cushion: 40)
    let game = Channel("game", "Game phone sound", cushion: 60)
    private let queue = DispatchQueue(label: "mixer", qos: .userInteractive)
    private var timer: DispatchSourceTimer?
    private var began = 0.0, made = 0
    private var converter: AVAudioConverter?
    private let lock = NSLock()
    private var _silent = false
    /// Break screens silence everything.
    var silent: Bool { get { lock.withLock { _silent } } set { lock.withLock { _silent = newValue } } }

    /// 16-bit stereo block and its time.
    var onBlock: (([Int16], Double) -> Void)?

    func start() {
        queue.async { [self] in
            guard timer == nil else { return }
            began = Compositor.now; made = 0
            let t = DispatchSource.makeTimerSource(flags: .strict, queue: queue)
            t.schedule(deadline: .now(), repeating: .milliseconds(10), leeway: .milliseconds(1))
            t.setEventHandler { [weak self] in self?.tick() }
            t.resume(); timer = t
        }
    }

    func stop() { queue.async { [self] in timer?.cancel(); timer = nil } }

    private func tick() {
        let due = Int((Compositor.now - began) * 44100)
        if due - made > 44100 { made = due - 1024 }
        while due - made >= 1024 {
            var mix = [Float](repeating: 0, count: 2048)
            mic.mix(into: &mix); game.mix(into: &mix)
            let on: Float = silent ? 0 : 1
            // Gentle limiting instead of harsh clipping when both are loud.
            let out = mix.map { v -> Int16 in
                let x = v * on, a = abs(x)
                if a < 0.8 { return Int16(x * 32767) }
                let soft: Float = 0.8 + 0.2 * tanh((a - 0.8) / 0.2)
                return Int16((x < 0 ? -soft : soft) * 32767)
            }
            onBlock?(out, began + Double(made) / 44100)
            made += 1024
        }
    }

    /// Sound from the other phone: 44.1 kHz stereo, 16-bit little-endian.
    func pushGame(_ d: Data) {
        d.withUnsafeBytes { p in game.push(p.count / 4 * 2) { Float(Int16(littleEndian: p.loadUnaligned(fromByteOffset: $0 * 2, as: Int16.self))) / 32768 } }
    }

    /// Microphone sound in whatever format the phone gives.
    func pushMic(_ s: CMSampleBuffer) {
        guard let d = CMSampleBufferGetFormatDescription(s) else { return }
        let from = AVAudioFormat(cmAudioFormatDescription: d)
        let n = AVAudioFrameCount(CMSampleBufferGetNumSamples(s))
        guard n > 0, let input = AVAudioPCMBuffer(pcmFormat: from, frameCapacity: n) else { return }
        input.frameLength = n
        guard CMSampleBufferCopyPCMDataIntoAudioBufferList(s, at: 0, frameCount: Int32(n), into: input.mutableAudioBufferList) == noErr else { return }
        if converter?.inputFormat != from {
            converter = AVAudioConverter(from: from, to: AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1)!)
            converter?.downmix = true
        }
        guard let converter, let out = AVAudioPCMBuffer(pcmFormat: converter.outputFormat, frameCapacity: AVAudioFrameCount(Double(n) * 44100 / from.sampleRate) + 64) else { return }
        var given = false
        converter.convert(to: out, error: nil) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData; return input
        }
        guard let p = out.floatChannelData?[0] else { return }
        mic.push(Int(out.frameLength) * 2) { p[$0 / 2] }
    }
}
