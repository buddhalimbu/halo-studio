import AVFoundation
import CoreImage
import UIKit

/// Mixes the newest picture of every source into one frame, many times a second.
/// The same frame goes to the preview, the stream and the recording.
final class Compositor: @unchecked Sendable {
    private let queue = DispatchQueue(label: "compositor", qos: .userInteractive)
    private let context = CIContext(options: [.workingColorSpace: NSNull(), .cacheIntermediates: false])
    private let lock = NSLock()
    private var images: [String: CIImage] = [:]
    private var scene = Presets.all[0]
    private var format = OutputFormat()
    private var timer: DispatchSourceTimer?
    private var pool: CVPixelBufferPool?
    private var masks: [String: CIImage] = [:]
    private var lastTime = CMTime.zero

    /// Called on the compositor's queue with every finished frame.
    var onFrame: ((CMSampleBuffer, CVPixelBuffer, CMTime) -> Void)?

    func set(_ id: String, _ image: CIImage?) { lock.withLock { images[id] = image } }
    func set(_ id: String, _ buffer: CVPixelBuffer) { set(id, CIImage(cvPixelBuffer: buffer, options: [.colorSpace: NSNull()])) }
    func set(scene s: StudioScene) { lock.withLock { scene = s } }

    func start(_ f: OutputFormat) {
        queue.async { [self] in
            timer?.cancel()
            if f.width != format.width || f.height != format.height || pool == nil {
                let a: [CFString: Any] = [
                    kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                    kCVPixelBufferWidthKey: f.width, kCVPixelBufferHeightKey: f.height,
                    kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary, kCVPixelBufferMetalCompatibilityKey: true,
                ]
                pool = nil
                CVPixelBufferPoolCreate(nil, nil, a as CFDictionary, &pool)
                masks = [:]
            }
            format = f
            let t = DispatchSource.makeTimerSource(flags: .strict, queue: queue)
            t.schedule(deadline: .now(), repeating: 1 / Double(f.fps), leeway: .milliseconds(1))
            t.setEventHandler { [weak self] in autoreleasepool { self?.draw() } }
            t.resume()
            timer = t
        }
    }

    func stop() { queue.async { [self] in timer?.cancel(); timer = nil } }

    private func draw() {
        let (scene, images) = lock.withLock { (self.scene, self.images) }
        var out: CVPixelBuffer?
        guard let pool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &out) == kCVReturnSuccess, let out else { return }
        let size = CGSize(width: format.width, height: format.height)
        let bounds = CGRect(origin: .zero, size: size)
        var frame = CIImage(color: CIColor(red: 0, green: 0, blue: 0)).cropped(to: bounds)
        for l in scene.layers where l.visible {
            if let i = images[l.source], let drawn = draw(l, i, size) { frame = drawn.composited(over: frame) }
        }
        context.render(frame.cropped(to: bounds), to: out, bounds: bounds, colorSpace: nil)

        let now = CMClockGetTime(CMClockGetHostTimeClock())
        guard now > lastTime else { return }
        lastTime = now
        var desc: CMVideoFormatDescription?
        CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: out, formatDescriptionOut: &desc)
        guard let desc else { return }
        var timing = CMSampleTimingInfo(duration: CMTime(value: 1, timescale: CMTimeScale(format.fps)), presentationTimeStamp: now, decodeTimeStamp: .invalid)
        var sample: CMSampleBuffer?
        CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: out, formatDescription: desc, sampleTiming: &timing, sampleBufferOut: &sample)
        if let sample { onFrame?(sample, out, now) }
    }

    /// Core Image measures from the bottom, the scene from the top.
    private func draw(_ l: Layer, _ image: CIImage, _ canvas: CGSize) -> CIImage? {
        let e = image.extent
        guard e.width > 1, e.height > 1, !e.isInfinite else { return nil }
        let plan = DrawPlan(l, source: e.size, canvas: canvas)
        let w = plan.window, q = plan.quad
        let part = CGRect(x: e.minX + w.minX * e.width, y: e.minY + (1 - w.maxY) * e.height, width: w.width * e.width, height: w.height * e.height)
        let target = CGRect(x: q.minX, y: canvas.height - q.maxY, width: q.width, height: q.height)
        var t = CGAffineTransform(translationX: -part.minX, y: -part.minY)
        if l.mirror { t = t.concatenating(CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: part.width, ty: 0)) }
        t = t.concatenating(CGAffineTransform(scaleX: target.width / part.width, y: target.height / part.height))
        t = t.concatenating(CGAffineTransform(translationX: target.minX, y: target.minY))
        var o = image.clampedToExtent().transformed(by: t).cropped(to: target)

        if l.shape != .rectangle {
            o = o.applyingFilter("CIBlendWithAlphaMask", parameters: [
                kCIInputBackgroundImageKey: CIImage.empty(), kCIInputMaskImageKey: outline(l, target, canvas, border: false),
            ])
        }
        if l.border > 0 { o = outline(l, target, canvas, border: true).composited(over: o) }
        if l.opacity < 1 {
            let a = l.opacity
            o = o.applyingFilter("CIColorMatrix", parameters: [
                "inputRVector": CIVector(x: a, y: 0, z: 0, w: 0), "inputGVector": CIVector(x: 0, y: a, z: 0, w: 0),
                "inputBVector": CIVector(x: 0, y: 0, z: a, w: 0), "inputAVector": CIVector(x: 0, y: 0, z: 0, w: a),
            ])
        }
        return o
    }

    /// The layer's shape as a filled mask, or its white border.
    private func outline(_ l: Layer, _ r: CGRect, _ canvas: CGSize, border: Bool) -> CIImage {
        let scale = min(canvas.width, canvas.height) / 1080
        let line = l.border * scale
        let size = CGSize(width: max(1, r.width.rounded()), height: max(1, r.height.rounded()))
        let key = "\(size) \(l.shape) \(l.cornerRadius * scale) \(border ? line : 0)"
        let image: CIImage
        if let m = masks[key] { image = m } else {
            let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = false
            let ui = UIGraphicsImageRenderer(size: size, format: f).image { _ in
                let b = CGRect(origin: .zero, size: size).insetBy(dx: border ? line / 2 : 0, dy: border ? line / 2 : 0)
                let path: UIBezierPath
                switch l.shape {
                case .rectangle: path = UIBezierPath(rect: b)
                case .rounded: path = UIBezierPath(roundedRect: b, cornerRadius: min(l.cornerRadius * scale, min(b.width, b.height) / 2))
                case .circle: path = UIBezierPath(ovalIn: b)
                }
                UIColor.white.set()
                if border { path.lineWidth = line; path.stroke() } else { path.fill() }
            }
            image = ui.cgImage.map { CIImage(cgImage: $0, options: [.colorSpace: NSNull()]) } ?? CIImage.empty()
            if masks.count > 60 { masks = [:] }
            masks[key] = image
        }
        return image.transformed(by: CGAffineTransform(translationX: r.minX, y: r.minY))
    }
}

/// Draws banners and text overlays.
enum TextBanner {
    static func render(_ title: String, _ subtitle: String? = nil, transparent: Bool = false) -> CIImage? {
        let size = CGSize(width: 1200, height: transparent ? 220 : 900)
        let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = !transparent
        let ui = UIGraphicsImageRenderer(size: size, format: f).image { c in
            if !transparent, let g = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [
                UIColor(red: 0.10, green: 0.15, blue: 0.31, alpha: 1).cgColor, UIColor(red: 0.36, green: 0.17, blue: 0.79, alpha: 1).cgColor,
            ] as CFArray, locations: nil) {
                c.cgContext.drawLinearGradient(g, start: .zero, end: CGPoint(x: size.width, y: size.height), options: [])
            }
            func write(_ s: String, _ points: CGFloat, _ weight: UIFont.Weight, _ color: UIColor, _ y: CGFloat) {
                var p = points
                var a: [NSAttributedString.Key: Any] = [:]
                var m = CGSize.zero
                repeat {
                    a = [.font: UIFont.systemFont(ofSize: p, weight: weight), .foregroundColor: color]
                    if transparent { let sh = NSShadow(); sh.shadowBlurRadius = 12; sh.shadowOffset = CGSize(width: 0, height: 4); sh.shadowColor = UIColor(white: 0, alpha: 0.67); a[.shadow] = sh }
                    m = (s as NSString).size(withAttributes: a); p -= 6
                } while m.width > size.width * 0.92 && p > 30
                (s as NSString).draw(at: CGPoint(x: (size.width - m.width) / 2, y: y - m.height / 2), withAttributes: a)
            }
            write(title, 150, .bold, .white, subtitle == nil ? size.height / 2 : size.height * 0.43)
            if let subtitle { write(subtitle, 60, .regular, UIColor(white: 1, alpha: 0.8), size.height * 0.6) }
        }
        return ui.cgImage.map { CIImage(cgImage: $0, options: [.colorSpace: NSNull()]) }
    }
}
