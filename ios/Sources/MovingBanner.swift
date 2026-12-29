import AVFoundation
import CoreImage
import ImageIO

/// Plays the user's MP4 or GIF banner in a loop, without sound. Its first picture is also kept as banner.png, the same
/// file a still banner uses: that one shows while the movement is off or can't play.
final class MovingBanner: @unchecked Sendable {
    /// Gets every new picture. Never called again once `stop` has returned.
    private let show: (CIImage) -> Void
    private let turn = NSCondition()
    private var round = 0
    private let work = DispatchQueue(label: "moving banner", qos: .userInitiated)
    private(set) var playing = false
    /// For the check: pictures shown and rounds finished since `play`.
    private(set) var shown = 0, rounds = 0

    init(_ show: @escaping (CIImage) -> Void) { self.show = show }

    static let maxBytes = 100 * 1024 * 1024
    private static let names = ["banner-moving.mp4", "banner-moving.mov", "banner-moving.gif"]
    static func file(in folder: URL) -> URL? { names.map { folder.appendingPathComponent($0) }.first { FileManager.default.fileExists(atPath: $0.path) } }
    static func forget(in folder: URL) { names.forEach { try? FileManager.default.removeItem(at: folder.appendingPathComponent($0)) } }

    /// The file name for a banner that moves, or nil for anything else.
    static func name(_ d: Data) -> String? {
        if d.starts(with: Array("GIF8".utf8)) {
            guard let s = CGImageSourceCreateWithData(d as CFData, nil), CGImageSourceGetCount(s) > 1 else { return nil }
            return "banner-moving.gif"
        }
        guard d.count > 12, d.subdata(in: d.startIndex + 4..<d.startIndex + 8) == Data("ftyp".utf8) else { return nil }
        let brand = String(decoding: d.subdata(in: d.startIndex + 8..<d.startIndex + 12), as: UTF8.self)
        // Photos (HEIC, AVIF) come in the same kind of file.
        if ["heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis"].contains(brand) { return nil }
        return brand == "qt  " ? "banner-moving.mov" : "banner-moving.mp4"
    }

    /// The first picture of a video, turned upright.
    static func first(_ url: URL) -> CGImage? {
        let g = AVAssetImageGenerator(asset: AVURLAsset(url: url))
        g.appliesPreferredTrackTransform = true
        g.maximumSize = CGSize(width: 1920, height: 1920)
        return try? g.copyCGImage(at: .zero, actualTime: nil)
    }

    func play(_ url: URL) {
        turn.lock(); round += 1; let mine = round; playing = true; shown = 0; rounds = 0; turn.broadcast(); turn.unlock()
        work.async { [self] in
            while going(mine) {
                let ok = url.pathExtension == "gif" ? gif(url, mine) : video(url, mine)
                // iOS takes the decoder away while another app is in front; try again a little later.
                if !ok { _ = wait(until: Date(timeIntervalSinceNow: 0.7), mine) }
            }
        }
    }

    func stop() { turn.lock(); round += 1; playing = false; turn.broadcast(); turn.unlock() }

    private func going(_ mine: Int) -> Bool { turn.lock(); defer { turn.unlock() }; return mine == round }

    /// Waits, but ends at once when the banner is stopped. Returns false then.
    private func wait(until d: Date, _ mine: Int) -> Bool {
        turn.lock(); defer { turn.unlock() }
        while mine == round, turn.wait(until: d) {}
        return mine == round
    }

    private func give(_ i: CIImage, _ mine: Int) { turn.lock(); defer { turn.unlock() }; if mine == round { show(i); shown += 1 } }

    private func finished(_ mine: Int) { turn.lock(); defer { turn.unlock() }; if mine == round { rounds += 1 } }

    // MARK: GIF

    private func gif(_ url: URL, _ mine: Int) -> Bool {
        guard let s = CGImageSourceCreateWithURL(url as CFURL, nil) else { return false }
        let n = CGImageSourceGetCount(s)
        guard n > 1 else { return false }
        let lengths: [Double] = (0..<n).map { i in
            let all = CGImageSourceCopyPropertiesAtIndex(s, i, nil) as? [CFString: Any], g = all?[kCGImagePropertyGIFDictionary] as? [CFString: Any]
            let d = (g?[kCGImagePropertyGIFUnclampedDelayTime] as? Double) ?? (g?[kCGImagePropertyGIFDelayTime] as? Double) ?? 0.1
            return d < 0.011 ? 0.1 : d
        }
        var due = Date()
        while true {
            for i in 0..<n {
                let ok: Bool = autoreleasepool {
                    guard let c = CGImageSourceCreateImageAtIndex(s, i, [kCGImageSourceShouldCacheImmediately: true] as CFDictionary) else { return false }
                    guard wait(until: due, mine) else { return true }
                    give(CIImage(cgImage: c, options: [.colorSpace: NSNull()]), mine)
                    return true
                }
                guard going(mine) else { return true }
                guard ok else { return false }
                due += lengths[i]
                // The phone was asleep or very busy: go on from here instead of rushing.
                if due.timeIntervalSinceNow < -0.4 { due = Date() }
            }
            finished(mine)
        }
    }

    // MARK: MP4

    private final class Reader: @unchecked Sendable {
        let reader: AVAssetReader, out: AVAssetReaderTrackOutput
        init?(_ asset: AVAsset, _ track: AVAssetTrack) {
            guard let r = try? AVAssetReader(asset: asset) else { return nil }
            out = AVAssetReaderTrackOutput(track: track, outputSettings: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
                kCVPixelBufferMetalCompatibilityKey as String: true,
            ])
            out.alwaysCopiesSampleData = false
            guard r.canAdd(out) else { return nil }
            r.add(out)
            guard r.startReading() else { return nil }
            reader = r
        }
    }
    private final class Box: @unchecked Sendable { var next: Reader?; let ready = DispatchGroup() }

    private func video(_ url: URL, _ mine: Int) -> Bool {
        let asset = AVURLAsset(url: url)
        guard let track = asset.tracks(withMediaType: .video).first, var now = Reader(asset, track) else { return false }
        let t = track.preferredTransform, angle = Int((atan2(t.b, t.a) * 180 / .pi).rounded())
        let up: CGImagePropertyOrientation = angle == 90 ? .right : abs(angle) == 180 ? .down : angle == -90 ? .left : .up
        let usual = 1 / Double(max(1, track.nominalFrameRate))
        var start = Date()
        while true {
            // The next round is opened while this one still plays, so there is no gap between them.
            let box = Box()
            box.ready.enter()
            DispatchQueue.global(qos: .utility).async { box.next = Reader(asset, track); box.ready.leave() }
            var first: Double?, last = 0.0, length = usual, n = 0
            while let s = now.out.copyNextSampleBuffer() {
                guard let b = CMSampleBufferGetImageBuffer(s) else { continue }
                let time = CMSampleBufferGetPresentationTimeStamp(s).seconds, at = time - (first ?? time)
                if first == nil { first = time }
                if n > 0 { length = at - last }
                last = at; n += 1
                let late = -start.addingTimeInterval(at).timeIntervalSinceNow
                if late > 0.4 { start += late }
                guard wait(until: start.addingTimeInterval(at), mine) else { now.reader.cancelReading(); box.ready.wait(); box.next?.reader.cancelReading(); return true }
                if late > 0.04, late <= 0.4 { continue }
                var i = CIImage(cvPixelBuffer: b, options: [.colorSpace: NSNull()])
                if up != .up { i = i.oriented(up) }
                give(i, mine)
            }
            box.ready.wait()
            guard n > 0, now.reader.status == .completed, let next = box.next else { box.next?.reader.cancelReading(); return false }
            start += last + (length > 0 ? length : usual)
            finished(mine)
            now = next
        }
    }
}
