import AVFoundation
import ReplayKit

#if targetEnvironment(simulator)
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
