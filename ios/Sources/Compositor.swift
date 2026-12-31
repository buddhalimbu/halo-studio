import AVFoundation
import CoreImage
import UIKit

func argb(_ v: UInt32) -> UIColor {
    UIColor(red: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: CGFloat(v >> 24) / 255)
}

/// Mixes the newest picture of every source into one frame, many times a second.
/// The same frame goes to the preview, the stream and the recording.
final class Compositor: @unchecked Sendable {
    private struct Live { var buffers: [(at: Double, buffer: CVPixelBuffer)] = []; var trim: NRect?; var seen: NRect? }

    private let queue = DispatchQueue(label: "compositor", qos: .userInteractive)
    private let context = CIContext(options: [.workingColorSpace: NSNull(), .cacheIntermediates: false])
    private let lock = NSLock()
    private var images: [String: CIImage] = [:]
    private var live: [String: Live] = [:]
    private var delays: [String: Double] = [:]
    private var copyPools: [String: (Int, Int, OSType, CVPixelBufferPool)] = [:]
    private var scene = Presets.all[0]
    /// The facecam is big for a while: drawn from `scene`, which itself stays as it is.
    private var full: FullShow?
    private var look = FullLook()
    /// Cuts the person out of the live camera picture; never part of the scene.
    private var cloth = GreenCloth()
    private var tables: (GreenCloth, Data, Data)?
    /// Set when the camera gives 4:3: how much of its length the 16:9 picture shows that layouts use.
    private var normalPart: CGFloat?

    private var format = OutputFormat()
    private var timer: DispatchSourceTimer?
    private var pool: CVPixelBufferPool?
    private var shapes: [String: CIImage] = [:]
    private var texts: [String: (TextStyle, CGSize, CIImage)] = [:]
    private var lastTime = CMTime.zero
    private var ticks = 0, began = 0.0, skippedBase = 0
    private var _skipped = 0
    private var tags: [String: CIImage] = [:]
    /// Called on the compositor's queue with every finished frame.
    var onFrame: ((CMSampleBuffer, CVPixelBuffer, CMTime) -> Void)?

    static var now: Double { CMClockGetTime(CMClockGetHostTimeClock()).seconds }

    // MARK: Sources

    func setImage(_ id: String, _ image: CIImage?) { lock.withLock { images[id] = image } }

    func setFrame(_ id: String, _ buffer: CVPixelBuffer) {
        let delay = lock.withLock { delays[id] ?? 0 }
        // A camera has only a few picture buffers, so a held-back picture is kept as a copy.
        let kept = delay > 0 ? copy(buffer, id) ?? buffer : buffer
        lock.withLock {
            var l = live[id] ?? Live()
            if delay <= 0 { l.buffers = [(0, kept)] } else {
                l.buffers.append((Self.now, kept))
                let due = Self.now - delay
                while l.buffers.count > 1, l.buffers[1].at <= due { l.buffers.removeFirst() }
                if l.buffers.count > 40 { l.buffers.removeFirst() }
            }
            live[id] = l
        }
    }

    func clear(_ id: String) { lock.withLock { live[id] = nil } }
    func setDelay(_ id: String, _ seconds: Double) { lock.withLock { delays[id] = seconds; live[id]?.buffers.removeAll() } }
    func set(_ s: StudioScene) { lock.withLock { scene = s } }

    func set(_ l: FullLook) { lock.withLock { look = l } }
    func set(_ c: GreenCloth) { lock.withLock { cloth = c } }

    /// Looks for the cloth in what the camera shows right now; `done` gets its colour, or nil.
    func findCloth(_ done: @escaping (UInt32?) -> Void) {
        queue.async { [self] in
            guard let b = lock.withLock({ live[SourceID.facecam]?.buffers.last?.buffer }) else { return done(nil) }
            let n = 64, i = CIImage(cvPixelBuffer: b, options: [.colorSpace: NSNull()]), e = i.extent
            var px = [UInt8](repeating: 0, count: n * n * 4)
            px.withUnsafeMutableBytes { context.render(i.transformed(by: CGAffineTransform(scaleX: CGFloat(n) / e.width, y: CGFloat(n) / e.height)), toBitmap: $0.baseAddress!, rowBytes: n * 4,
                                                       bounds: CGRect(x: 0, y: 0, width: n, height: n), format: .RGBA8, colorSpace: nil) }
            done(GreenCloth.find((0..<n * n).map { UInt32(px[$0 * 4]) << 16 | UInt32(px[$0 * 4 + 1]) << 8 | UInt32(px[$0 * 4 + 2]) }))
        }
    }
    func setNormalPart(_ k: CGFloat?) { lock.withLock { normalPart = k } }

    func showFull(_ style: FullStyle, bar: BannerMove) { lock.withLock { full = FullShow(style: style, move: bar, since: Self.now) } }
    func hideFull(atOnce: Bool = false) { lock.withLock { if atOnce { full = nil } else { full?.close(Self.now) } } }
    /// Open, or still on its way back.
    var isFull: Bool { lock.withLock { full.map { !$0.closed(Self.now) } ?? false } }

    /// The user's scene, or the same one with a big facecam.
    private func shown(_ own: StudioScene, _ images: [String: CIImage], _ live: [String: Live]) -> FullFace.View {
        let now = Self.now
        let (open, look, part) = lock.withLock { (full, self.look, normalPart) }
        if open == nil, part == nil { return FullFace.View(scene: own) }
        var size = images[SourceID.photo]?.extent.size ?? .zero
        if let b = live[SourceID.facecam]?.buffers.first?.buffer {
            size = CGSize(width: CVPixelBufferGetWidth(b), height: CVPixelBufferGetHeight(b))
            if let l = own.layers.first(where: { $0.source == SourceID.facecam }), l.rotation % 180 != 0 { size = CGSize(width: size.height, height: size.width) }
        } else if let i = images[SourceID.facecam] { size = i.extent.size }
        let a = size.height > 0 ? size.width / size.height : 0
        // The picture itself must be 4:3: just after a change of camera an older one can still be there.
        var usual = own, wide = false
        if let part, live[SourceID.facecam]?.buffers.isEmpty == false, abs(max(a, 1 / max(a, 0.01)) - 4 / 3) < 0.02 { usual = FullFace.normal(own, camAspect: a, k: part); wide = true }
        guard let f = open else { return FullFace.View(scene: usual) }
        if f.closed(now) { lock.withLock { if full?.closed(now) == true { full = nil } }; return FullFace.View(scene: usual) }
        var v = FullFace.view(usual, f.style, f.amount(now), banner: f.move == .top, camAspect: a, canvas: format.size.width / format.size.height, look: look, wide: wide, fades: false)
        let b = f.bar(now)
        v.scene = FullFace.bar(v.scene, b); v.bar = b
        return v
    }

    /// Width / height of a source's picture, without the black borders when `trimmed`.
    func aspect(_ id: String, trimmed: Bool) -> CGFloat? {
        lock.withLock {
            guard let l = live[id], let b = l.buffers.last?.buffer else { return nil }
            var w = CGFloat(CVPixelBufferGetWidth(b)), h = CGFloat(CVPixelBufferGetHeight(b))
            if trimmed, let t = l.trim { w *= t.width; h *= t.height }
            return w / h
        }
    }

    private func copy(_ b: CVPixelBuffer, _ id: String) -> CVPixelBuffer? {
        let w = CVPixelBufferGetWidth(b), h = CVPixelBufferGetHeight(b), f = CVPixelBufferGetPixelFormatType(b)
        if copyPools[id].map({ $0.0 != w || $0.1 != h || $0.2 != f }) ?? true {
            var p: CVPixelBufferPool?
            CVPixelBufferPoolCreate(nil, nil, [kCVPixelBufferPixelFormatTypeKey: f, kCVPixelBufferWidthKey: w, kCVPixelBufferHeightKey: h,
                                               kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary, kCVPixelBufferMetalCompatibilityKey: true] as CFDictionary, &p)
            guard let p else { return nil }
            copyPools[id] = (w, h, f, p)
        }
        var o: CVPixelBuffer?
        guard let p = copyPools[id]?.3, CVPixelBufferPoolCreatePixelBuffer(nil, p, &o) == kCVReturnSuccess, let o else { return nil }
        CVBufferPropagateAttachments(b, o)
        CVPixelBufferLockBaseAddress(b, .readOnly); CVPixelBufferLockBaseAddress(o, [])
        defer { CVPixelBufferUnlockBaseAddress(o, []); CVPixelBufferUnlockBaseAddress(b, .readOnly) }
        func rows(_ s: UnsafeMutableRawPointer?, _ sr: Int, _ d: UnsafeMutableRawPointer?, _ dr: Int, _ n: Int) {
            guard let s, let d else { return }
            if sr == dr { memcpy(d, s, sr * n) } else { for y in 0..<n { memcpy(d + y * dr, s + y * sr, min(sr, dr)) } }
        }
        let planes = CVPixelBufferGetPlaneCount(b)
        if planes == 0 { rows(CVPixelBufferGetBaseAddress(b), CVPixelBufferGetBytesPerRow(b), CVPixelBufferGetBaseAddress(o), CVPixelBufferGetBytesPerRow(o), h) }
        for i in 0..<planes {
            rows(CVPixelBufferGetBaseAddressOfPlane(b, i), CVPixelBufferGetBytesPerRowOfPlane(b, i),
                 CVPixelBufferGetBaseAddressOfPlane(o, i), CVPixelBufferGetBytesPerRowOfPlane(o, i), CVPixelBufferGetHeightOfPlane(b, i))
        }
        return o
    }

    // MARK: Clock

    func start(_ f: OutputFormat) {
        queue.async { [self] in
            timer?.cancel()
            if f.width != format.width || f.height != format.height || pool == nil {
                pool = nil
                CVPixelBufferPoolCreate(nil, nil, [
                    kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA, kCVPixelBufferWidthKey: f.width, kCVPixelBufferHeightKey: f.height,
                    kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary, kCVPixelBufferMetalCompatibilityKey: true,
                ] as CFDictionary, &pool)
                shapes = [:]; texts = [:]
            }
            format = f
            ticks = 0; began = Self.now
            let t = DispatchSource.makeTimerSource(flags: .strict, queue: queue)
            t.schedule(deadline: .now(), repeating: 1 / Double(f.fps), leeway: .milliseconds(1))
            t.setEventHandler { [weak self] in autoreleasepool { self?.tick() } }
            t.resume()
            timer = t
        }
    }

    func stop() { queue.async { [self] in timer?.cancel(); timer = nil } }

    /// Frames that were due but not drawn, since `resetSkipped`.
    var skipped: Int { lock.withLock { _skipped } }
    func resetSkipped() { queue.async { [self] in ticks = 0; began = Self.now; lock.withLock { _skipped = 0 } } }

    private func tick() {
        ticks += 1
        let due = Int((Self.now - began) * Double(format.fps))
        lock.withLock { _skipped = max(0, due - ticks) }
        if ticks % format.fps == 0 { probe() }
        draw()
    }

    // MARK: Drawing

    private func draw() {
        let (own, images, live, cloth) = lock.withLock { (self.scene, self.images, self.live, self.cloth) }
        let view = shown(own, images, live), scene = view.scene
        var out: CVPixelBuffer?
        guard let pool, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &out) == kCVReturnSuccess, let out else { return }
        let size = format.size, bounds = CGRect(origin: .zero, size: size)
        var frame = CIImage(color: CIColor(red: 0, green: 0, blue: 0)).cropped(to: bounds)
        for l in scene.layers where l.opacity > 0 {
            var top: CIImage?
            switch l.kind {
            case .video:
                if l.visible, let s = live[l.source], let b = s.buffers.first?.buffer {
                    var l = l
                    if l.autoTrim, l.rotation == 0, let t = s.trim { l.crop = l.crop.within(t) }
                    let image = CIImage(cvPixelBuffer: b, options: [.colorSpace: NSNull()])
                    if l.source == SourceID.facecam {
                        let cut = cloth.on ? cloth : nil
                        if cut != nil { l.frame.style = .none }   // a person without a box has no frame; the name tag stays
                        top = looked(l, picture(l, image, size, cut: cut), image.extent.size, images, size)
                    } else { top = picture(l, image, size) }
                    if view.soft > 0, view.softIds.contains(l.id), let i = top { top = softened(i, view.soft) }
                } else if l.visible, let p = images[l.source] {
                    top = picture(l, p, size)
                    if view.soft > 0, view.softIds.contains(l.id), let i = top { top = softened(i, view.soft) }
                } else if l.source == SourceID.facecam, let p = images[SourceID.photo] {
                    // Camera off or hidden: the chosen photo takes its place.
                    var l = l
                    l.crop = .full; l.zoom = 1; l.panX = 0; l.panY = 0; l.rotation = 0; l.mirror = false; l.filter = VideoFilter()
                    top = looked(l, picture(l, p, size), p.extent.size, images, size)
                }
            case .image: if l.visible, let i = images[l.source] {
                top = picture(l, i, size)
                if let b = view.bar, b.v < 1, l.source == SourceID.banner, let i = top {
                    if b.move == .wipe { top = wiped(i, FullFace.ease(b.v)) } else if b.move == .flip { top = folded(i, 1 - FullFace.ease(b.v), hingeTop: (l.box.top + l.box.bottom) / 2 <= 0.5, size) }
                }
            }
            case .text:
                if l.visible, let t = l.text {
                    var l = l
                    l.fit = .stretch; l.crop = .full; l.zoom = 1; l.rotation = 0; l.mirror = false
                    top = picture(l, text(l, t, size), size)
                }
            }
            if let top { frame = top.composited(over: frame) }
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

    /// Adds the frame and name tag, exactly as large as the facecam.
    private func looked(_ l: Layer, _ top: CIImage?, _ source: CGSize, _ images: [String: CIImage], _ canvas: CGSize) -> CIImage? {
        let f = l.frame
        guard var o = top, !f.isNone else { return top }
        var whole = l
        if l.fit == .fit, l.blurBars { whole.fit = .fill }
        let shown = l.rotation % 180 == 0 ? source : CGSize(width: source.height, height: source.width)
        let box = flip(DrawPlan(whole, picture: shown, canvas: canvas).quad, canvas), scale = min(canvas.width, canvas.height) / 1080, side = min(box.width, box.height)
        var extra: CIImage?
        if f.style == .custom { extra = images[SourceID.faceFrame].map { place($0, CGRect(x: 0, y: 0, width: 1, height: 1), box, false) } }
        else if f.style != .none {
            let round = l.shape == .rectangle ? 0 : l.shape == .circle ? side / 2 : l.cornerRadius * scale
            extra = LineFrames.draw(f, box, radius: round, seconds: Self.now)
        }
        if f.showsTag {
            let h = (min(92 * scale, max(18 * scale + 4, side * 0.15)) / 2).rounded(.down) * 2, room = max(h, (box.width * 0.92 / 8).rounded(.down) * 8)
            let key = "\(f.style) \(f.color ?? 0) \(h) \(room) \(f.tag)"
            if tags[key] == nil { if tags.count > 40 { tags = [:] }; tags[key] = Paint.tag(f, height: h, room: room) }
            if let t = tags[key] {
                // Sits on the bottom edge, and never leaves the canvas.
                let y = max(box.minY - t.extent.height * 0.4, 2 * scale)
                let placed = t.transformed(by: CGAffineTransform(translationX: (box.midX - t.extent.width / 2).rounded(), y: y.rounded()))
                extra = extra.map { placed.composited(over: $0) } ?? placed
            }
        }
        guard var e = extra else { return o }
        if l.opacity < 1 { e = e.applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: l.opacity)]) }
        o = e.composited(over: o)
        return o
    }

    /// Everything left of a slanted line of light that runs over the banner.
    private func wiped(_ i: CIImage, _ q: CGFloat) -> CIImage {
        let e = i.extent, u = e.height / 222, slant = 0.54 * e.height
        guard e.width > 1, e.height > 1, !e.isInfinite else { return i }
        // The line goes through (x at the top, maxY) and leans to the left going down.
        let x = e.minX + (e.width + slant + 60 * u) * q, top = CGPoint(x: x, y: e.maxY)
        let len = (e.height * e.height + slant * slant).squareRoot(), n = CGPoint(x: e.height / len, y: -slant / len)   // across the line, to the right
        func ramp(_ a: CGFloat, _ ca: CIColor, _ b: CGFloat, _ cb: CIColor) -> CIImage {
            CIFilter(name: "CILinearGradient", parameters: ["inputPoint0": CIVector(x: top.x + n.x * a, y: top.y + n.y * a), "inputPoint1": CIVector(x: top.x + n.x * b, y: top.y + n.y * b),
                                                            "inputColor0": ca, "inputColor1": cb])?.outputImage?.cropped(to: e) ?? CIImage.empty()
        }
        let clear = CIColor(red: 0, green: 0, blue: 0, alpha: 0), full = CIColor(red: 1, green: 1, blue: 1, alpha: 1)
        func within(_ c: CIImage, _ mask: CIImage) -> CIImage { c.applyingFilter("CISourceInCompositing", parameters: [kCIInputBackgroundImageKey: mask]) }
        let left = ramp(-0.5, full, 0.5, clear), right = ramp(-0.5, clear, 0.5, full)
        let blue = CIColor(red: 0.62, green: 0.86, blue: 1, alpha: 0.6), off = CIColor(red: 0.62, green: 0.86, blue: 1, alpha: 0)
        let glow = within(ramp(-34 * u, off, 0, blue), left).composited(over: within(ramp(0, blue, 34 * u, off), right))
        let off2 = CIColor(red: 1, green: 1, blue: 1, alpha: 0)
        let core = within(ramp(-7 * u, off2, 0, full), left).composited(over: within(ramp(0, full, 7 * u, off2), right))
        return core.composited(over: glow.composited(over: within(i, left))).cropped(to: e)
    }

    /// The banner turned back around its lower (or upper) edge; `f` 1 = flat.
    private func folded(_ i: CIImage, _ f: CGFloat, hingeTop: Bool, _ size: CGSize) -> CIImage? {
        let e = i.extent
        guard f > 0, e.width > 1, e.height > 1, !e.isInfinite else { return i }
        let a = f * .pi / 2, w = 1 + e.height * sin(a) / (min(size.width, size.height) * 1.11), h = e.height * cos(a) / w, half = e.width / 2 / w
        guard h > 1 else { return nil }
        func p(_ x: CGFloat, _ y: CGFloat) -> CIVector { CIVector(x: x, y: y) }
        let far = hingeTop ? e.maxY - h : e.minY + h
        let v = 1 - 0.55 * f
        return i.transformed(by: CGAffineTransform(translationX: -e.minX, y: -e.minY)).applyingFilter("CIPerspectiveTransform", parameters: [
            "inputTopLeft": hingeTop ? p(e.minX, e.maxY) : p(e.midX - half, far), "inputTopRight": hingeTop ? p(e.maxX, e.maxY) : p(e.midX + half, far),
            "inputBottomLeft": hingeTop ? p(e.midX - half, far) : p(e.minX, e.minY), "inputBottomRight": hingeTop ? p(e.midX + half, far) : p(e.maxX, e.minY)])
            .applyingFilter("CIColorMatrix", parameters: ["inputRVector": CIVector(x: v, y: 0, z: 0, w: 0), "inputGVector": CIVector(x: 0, y: v, z: 0, w: 0), "inputBVector": CIVector(x: 0, y: 0, z: v, w: 0)])
    }

    /// Behind a big facecam: the same picture, blurred and darker.
    private func softened(_ i: CIImage, _ amount: CGFloat) -> CIImage {
        let e = i.extent, k = 200 / max(e.width, e.height), small = CGRect(x: 0, y: 0, width: e.width * k, height: e.height * k)
        guard e.width > 1, e.height > 1, !e.isInfinite else { return i }
        let v = 0.55 as CGFloat
        let soft = i.transformed(by: CGAffineTransform(translationX: -e.minX, y: -e.minY).concatenating(CGAffineTransform(scaleX: k, y: k)))
            .clampedToExtent().applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 4]).cropped(to: small)
            .transformed(by: CGAffineTransform(scaleX: 1 / k, y: 1 / k).concatenating(CGAffineTransform(translationX: e.minX, y: e.minY))).cropped(to: e)
            .applyingFilter("CIColorMatrix", parameters: ["inputRVector": CIVector(x: v * amount, y: 0, z: 0, w: 0), "inputGVector": CIVector(x: 0, y: v * amount, z: 0, w: 0),
                                                          "inputBVector": CIVector(x: 0, y: 0, z: v * amount, w: 0), "inputAVector": CIVector(x: 0, y: 0, z: 0, w: amount)])
        return amount < 1 ? soft.composited(over: i) : soft
    }

    /// One layer: its picture in its box, with blurred bars, filter, shape, border and opacity.
    private func picture(_ l: Layer, _ source: CIImage, _ canvas: CGSize, cut: GreenCloth? = nil) -> CIImage? {
        var image = source
        switch l.rotation { case 90: image = image.oriented(.right); case 180: image = image.oriented(.down); case 270: image = image.oriented(.left); default: break }
        let e = image.extent
        guard e.width > 1, e.height > 1, !e.isInfinite else { return nil }
        let plan = DrawPlan(l, picture: e.size, canvas: canvas)
        var area = flip(plan.quad, canvas)
        var o = place(image, plan.window, area, l.mirror)
        // Nothing of the box is left to see: no corners, no border and no blurred bars.
        if let cut { return cutOut(o, l, cut, area, min(canvas.width, canvas.height) / 1080) }
        if l.filter != VideoFilter() { o = filtered(o, l.filter, area) }

        if l.fit == .fit, l.blurBars, l.kind == .video {
            var filling = l; filling.fit = .fill
            let whole = DrawPlan(filling, picture: e.size, canvas: canvas), box = flip(whole.quad, canvas)
            if area.width < box.width - 1 || area.height < box.height - 1 {
                // Blurred at a small size, which looks the same and costs almost nothing.
                let k = 160 / max(box.width, box.height), small = CGRect(x: 0, y: 0, width: box.width * k, height: box.height * k)
                var bars = place(image, whole.window, small, l.mirror).clampedToExtent()
                    .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 5]).cropped(to: small)
                    .transformed(by: CGAffineTransform(scaleX: 1 / k, y: 1 / k).concatenating(CGAffineTransform(translationX: box.minX, y: box.minY)))
                    .cropped(to: box)
                bars = bars.applyingFilter("CIColorMatrix", parameters: ["inputRVector": CIVector(x: 0.6, y: 0, z: 0, w: 0),
                                                                         "inputGVector": CIVector(x: 0, y: 0.6, z: 0, w: 0), "inputBVector": CIVector(x: 0, y: 0, z: 0.6, w: 0)])
                o = o.composited(over: bars)
                area = box
            }
        }
        let scale = min(canvas.width, canvas.height) / 1080
        if l.shape != .rectangle {
            o = o.applyingFilter("CIBlendWithAlphaMask", parameters: [kCIInputBackgroundImageKey: CIImage.empty(), kCIInputMaskImageKey: shape(l, area, scale, border: false)])
        }
        if l.border > 0 { o = shape(l, area, scale, border: true).composited(over: o) }
        if l.opacity < 1 {
            let a = l.opacity
            o = o.applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: a)])
        }
        return o
    }

    /// The person alone, with the line around them.
    private func cutOut(_ i: CIImage, _ l: Layer, _ c: GreenCloth, _ area: CGRect, _ scale: CGFloat) -> CIImage {
        if tables?.0 != c { let t = c.tables(); tables = (c, t.clean, t.keep) }
        guard let t = tables else { return i }
        func cube(_ d: Data) -> CIImage { i.applyingFilter("CIColorCube", parameters: ["inputCubeDimension": GreenCloth.size, "inputCubeData": d]) }
        let nothing = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0)).cropped(to: area), keep = cube(t.2)
        func only(_ p: CIImage, _ mask: CIImage) -> CIImage { p.cropped(to: area).applyingFilter("CIBlendWithMask", parameters: [kCIInputBackgroundImageKey: nothing, kCIInputMaskImageKey: mask]) }
        var clean = cube(t.1)
        if l.filter != VideoFilter() { clean = filtered(clean, l.filter, area) }
        var o = only(clean, keep)
        if c.line != .none {
            let w = min(14 * scale, max(4 * scale, min(area.width, area.height) * 0.014))
            // Blurring first and taking what is left of it: a single wrong spot in the cloth gets no line.
            func around(_ r: CGFloat, _ k: CGFloat, _ from: CGFloat) -> CIImage {
                let row = CIVector(x: k, y: 0, z: 0, w: 0), b = -from * k
                return keep.clampedToExtent().applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: r]).cropped(to: area)
                    .applyingFilter("CIColorMatrix", parameters: ["inputRVector": row, "inputGVector": row, "inputBVector": row, "inputBiasVector": CIVector(x: b, y: b, z: b, w: 0)])
                    .applyingFilter("CIColorClamp")
            }
            o = o.composited(over: only(CIImage(color: CIColor(red: 1, green: 1, blue: 1)), around(w, 9, 0.11)))
            if c.line == .glow { o = o.composited(over: only(CIImage(color: CIColor(red: 0.145, green: 0.85, blue: 1)), around(w * 2.6, 1.7, 0.02))) }
        }
        if l.opacity < 1 { o = o.applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: l.opacity)]) }
        return o.cropped(to: area)
    }

    /// Core Image measures from the bottom, the scene from the top.
    private func flip(_ r: CGRect, _ canvas: CGSize) -> CGRect { CGRect(x: r.minX, y: canvas.height - r.maxY, width: r.width, height: r.height) }

    private func place(_ image: CIImage, _ w: CGRect, _ target: CGRect, _ mirror: Bool) -> CIImage {
        let e = image.extent
        let part = CGRect(x: e.minX + w.minX * e.width, y: e.minY + (1 - w.maxY) * e.height, width: w.width * e.width, height: w.height * e.height)
        var t = CGAffineTransform(translationX: -part.minX, y: -part.minY)
        if mirror { t = t.concatenating(CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: part.width, ty: 0)) }
        t = t.concatenating(CGAffineTransform(scaleX: target.width / part.width, y: target.height / part.height))
        t = t.concatenating(CGAffineTransform(translationX: target.minX, y: target.minY))
        return image.clampedToExtent().transformed(by: t).cropped(to: target)
    }

    private func filtered(_ i: CIImage, _ f: VideoFilter, _ area: CGRect) -> CIImage {
        var o = i
        if f.smooth > 0 {
            // Soft where the picture is nearly even (skin), untouched at edges (eyes, hair, mouth).
            let soft = o.clampedToExtent().applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: max(1.5, min(area.width, area.height) / 160)]).cropped(to: area)
            let row = CIVector(x: -4.4, y: -4.4, z: -4.4, w: 0)
            let k = f.smooth, gain = CIVector(x: k, y: 0, z: 0, w: 0)
            let mask = soft.applyingFilter("CIDifferenceBlendMode", parameters: [kCIInputBackgroundImageKey: o])
                .applyingFilter("CIColorMatrix", parameters: ["inputRVector": row, "inputGVector": row, "inputBVector": row, "inputBiasVector": CIVector(x: 1.25, y: 1.25, z: 1.25, w: 0)])
                .applyingFilter("CIColorClamp")
                .applyingFilter("CIColorMatrix", parameters: ["inputRVector": gain, "inputGVector": gain, "inputBVector": gain])
            o = soft.applyingFilter("CIBlendWithMask", parameters: [kCIInputBackgroundImageKey: o, kCIInputMaskImageKey: mask])
        }
        if f.brightness != 0 || f.contrast != 0 || f.saturation != 0 || f.warmth != 0 {
            let c = 1 + f.contrast, s = 1 + f.saturation, b = f.brightness * 0.3 * c + 0.5 * (1 - c)
            let r = 0.299 * c * (1 - s), g = 0.587 * c * (1 - s), bl = 0.114 * c * (1 - s), d = c * s
            o = o.applyingFilter("CIColorMatrix", parameters: [
                "inputRVector": CIVector(x: r + d, y: g, z: bl, w: 0), "inputGVector": CIVector(x: r, y: g + d, z: bl, w: 0), "inputBVector": CIVector(x: r, y: g, z: bl + d, w: 0),
                "inputBiasVector": CIVector(x: b + 0.08 * f.warmth, y: b + 0.02 * f.warmth, z: b - 0.08 * f.warmth, w: 0),
            ]).applyingFilter("CIColorClamp")
        }
        return o.cropped(to: area)
    }

    /// The layer's shape as a filled mask, or its border.
    private func shape(_ l: Layer, _ r: CGRect, _ scale: CGFloat, border: Bool) -> CIImage {
        let line = l.border * scale, size = CGSize(width: max(1, r.width.rounded()), height: max(1, r.height.rounded()))
        let key = "\(size) \(l.shape) \(l.cornerRadius * scale) \(border ? line : 0) \(border ? l.borderColor : 0)"
        let image: CIImage
        if let m = shapes[key] { image = m } else {
            image = Paint.image(size) { _ in
                let b = CGRect(origin: .zero, size: size).insetBy(dx: border ? line / 2 : 0, dy: border ? line / 2 : 0)
                let path: UIBezierPath
                switch l.shape {
                case .rectangle: path = UIBezierPath(rect: b)
                case .rounded: path = UIBezierPath(roundedRect: b, cornerRadius: min(l.cornerRadius * scale, min(b.width, b.height) / 2))
                case .circle: path = UIBezierPath(roundedRect: b, cornerRadius: min(b.width, b.height) / 2)
                }
                if border { argb(l.borderColor).setStroke(); path.lineWidth = line; path.stroke() } else { UIColor.white.setFill(); path.fill() }
            }
            if shapes.count > 60 { shapes = [:] }
            shapes[key] = image
        }
        return image.transformed(by: CGAffineTransform(translationX: r.minX, y: r.minY))
    }

    private func text(_ l: Layer, _ t: TextStyle, _ canvas: CGSize) -> CIImage {
        let size = CGSize(width: max(2, (l.box.width * canvas.width).rounded()), height: max(2, (l.box.height * canvas.height).rounded()))
        if let c = texts[l.id], c.0 == t, c.1 == size { return c.2 }
        let i = Paint.text(t, size)
        texts[l.id] = (t, size, i)
        return i
    }

    // MARK: Black borders

    /// Once a second: finds black borders that a sending phone adds around its picture.
    private func probe() {
        let (scene, live) = lock.withLock { (self.scene, self.live) }
        for id in Set(scene.layers.filter { $0.kind == .video && $0.visible && $0.autoTrim }.map(\.source)) {
            guard let b = live[id]?.buffers.last?.buffer, let r = Self.content(b) else { continue }
            lock.withLock {
                guard var l = self.live[id] else { return }
                // Two looks in a row must agree, so one dark moment in a game changes nothing.
                if let s = l.seen, abs(s.left - r.left) + abs(s.top - r.top) + abs(s.right - r.right) + abs(s.bottom - r.bottom) < 0.02 {
                    l.trim = r.width > 0.985 && r.height > 0.985 ? nil : r
                }
                l.seen = r
                self.live[id] = l
            }
        }
    }

    private static func content(_ b: CVPixelBuffer) -> NRect? {
        let f = CVPixelBufferGetPixelFormatType(b)
        let video = f == kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange, full = f == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange
        guard video || full else { return nil }
        CVPixelBufferLockBaseAddress(b, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(b, .readOnly) }
        guard let p = CVPixelBufferGetBaseAddressOfPlane(b, 0)?.assumingMemoryBound(to: UInt8.self) else { return nil }
        let w = CVPixelBufferGetWidth(b), h = CVPixelBufferGetHeight(b), row = CVPixelBufferGetBytesPerRowOfPlane(b, 0)
        let least: UInt8 = video ? 35 : 22, nx = 240, ny = 240
        var x0 = nx, x1 = -1, y0 = ny, y1 = -1
        for y in 0..<ny {
            let line = p + min(h - 1, (2 * y + 1) * h / (2 * ny)) * row
            for x in 0..<nx where line[min(w - 1, (2 * x + 1) * w / (2 * nx))] > least {
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
            }
        }
        guard x1 - x0 > nx / 5, y1 - y0 > ny / 5 else { return nil }
        return NRect(CGFloat(x0) / CGFloat(nx), CGFloat(y0) / CGFloat(ny), CGFloat(x1 + 1) / CGFloat(nx), CGFloat(y1 + 1) / CGFloat(ny))
    }
}

/// Pictures drawn by the app: text, chat and the starting banner.
enum Paint {
    static func image(_ size: CGSize, _ draw: (CGContext) -> Void) -> CIImage {
        let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = false; f.preferredRange = .standard
        let i = UIGraphicsImageRenderer(size: size, format: f).image { draw($0.cgContext) }
        return i.cgImage.map { CIImage(cgImage: $0, options: [.colorSpace: NSNull()]) } ?? CIImage.empty()
    }

    static func text(_ t: TextStyle, _ size: CGSize) -> CIImage {
        image(size) { c in
            if t.background != 0 { argb(t.background).setFill(); c.fill(CGRect(origin: .zero, size: size)) }
            let pad = size.height * 0.15, room = max(10, size.width - 2 * pad)
            var points = size.height * min(1, max(0.1, t.size))
            func style() -> [NSAttributedString.Key: Any] {
                let sh = NSShadow(); sh.shadowBlurRadius = points * 0.08; sh.shadowOffset = CGSize(width: 0, height: points * 0.04); sh.shadowColor = UIColor(white: 0, alpha: 0.63)
                let p = NSMutableParagraphStyle(); p.alignment = .center; p.lineBreakMode = .byTruncatingTail
                return [.font: UIFont.systemFont(ofSize: points, weight: .bold), .foregroundColor: argb(t.color), .shadow: sh, .paragraphStyle: p]
            }
            let s = t.text as NSString
            let w = s.size(withAttributes: style()).width
            if w > room { points = max(8, points * room / w * 0.99) }
            let h = s.size(withAttributes: style()).height
            s.draw(in: CGRect(x: pad, y: (size.height - h) / 2, width: room, height: h), withAttributes: style())
        }
    }

    static func chat(_ messages: [ChatMessage], _ size: CGSize) -> CIImage {
        image(size) { _ in
            UIColor(white: 0, alpha: 0.6).setFill()
            UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: size.height * 0.04).fill()
            let points = max(12, min(size.height / 9, size.width / 16)), pad = points * 0.6
            let body: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: points), .foregroundColor: UIColor.white]
            var y = size.height - pad
            for m in messages.reversed() {
                let s = NSMutableAttributedString(string: m.author, attributes: [.font: UIFont.boldSystemFont(ofSize: points), .foregroundColor: argb(0xFFFFD166)])
                s.append(NSAttributedString(string: "  " + m.text, attributes: body))
                let h = ceil(s.boundingRect(with: CGSize(width: size.width - 2 * pad, height: 9999), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height)
                if y - h < pad { break }
                y -= h
                s.draw(with: CGRect(x: pad, y: y, width: size.width - 2 * pad, height: h), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
                y -= points * 0.35
            }
            if messages.isEmpty {
                ("Viewer chat shows here" as NSString).draw(at: CGPoint(x: pad, y: size.height - pad - points * 1.2),
                    withAttributes: [.font: UIFont.systemFont(ofSize: points), .foregroundColor: UIColor(white: 1, alpha: 0.67)])
            }
        }
    }
}
