import AVFoundation
import SwiftUI

/// The QR code Sajilo Live shows, the same as PairCode.kt in the Android app. It holds the studio's
/// addresses on the local network and nothing else.
struct PairCode: Equatable {
    struct Address: Equatable { var host: String, port: UInt16 }
    var addresses: [Address]
    var name: String
    private static let start = "sajilolive://send?"

    var text: String {
        let n = name.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
        return Self.start + "a=" + addresses.map { "\($0.host):\($0.port)" }.joined(separator: ",") + "&n=" + n
    }

    init(addresses: [Address], name: String) { self.addresses = addresses; self.name = name }

    /// nil when the text isn't a Sajilo Live code. Only private, local addresses are accepted.
    init?(_ text: String) {
        guard text.hasPrefix(Self.start) else { return nil }
        var parts: [String: String] = [:]
        for p in text.dropFirst(Self.start.count).split(separator: "&") {
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { parts[kv[0]] = kv[1] }
        }
        addresses = (parts["a"] ?? "").split(separator: ",").compactMap { a in
            let hp = a.split(separator: ":").map(String.init)
            guard hp.count == 2, let port = UInt16(hp[1]), port > 0, let n = LocalNet.number(hp[0]), LocalNet.isPrivate(n) else { return nil }
            return Address(host: hp[0], port: port)
        }
        name = String((parts["n"] ?? "").replacingOccurrences(of: "+", with: " ").removingPercentEncoding?.prefix(40) ?? "")
        if addresses.isEmpty { return nil }
    }

    /// The address on a network this device is on too, otherwise the first one.
    var best: Address? {
        let mine = LocalNet.mine()
        return addresses.first { a in LocalNet.number(a.host).map { n in mine.contains { n & $0.mask == $0.address & $0.mask } } ?? false } ?? addresses.first
    }
}

enum LocalNet {
    static func number(_ host: String) -> UInt32? {
        let p = host.split(separator: ".", omittingEmptySubsequences: false).compactMap { UInt8($0) }
        return p.count == 4 && host.split(separator: ".", omittingEmptySubsequences: false).count == 4 ? p.reduce(0) { $0 << 8 | UInt32($1) } : nil
    }
    static func isPrivate(_ n: UInt32) -> Bool { n >> 24 == 10 || n >> 20 == 0xAC1 || n >> 16 == 0xC0A8 }

    /// This device's own addresses on Wi-Fi and Personal Hotspot.
    static func mine() -> [(host: String, address: UInt32, mask: UInt32)] {
        var list: UnsafeMutablePointer<ifaddrs>?, out: [(host: String, address: UInt32, mask: UInt32)] = []
        guard getifaddrs(&list) == 0 else { return [] }
        defer { freeifaddrs(list) }
        func v4(_ p: UnsafeMutablePointer<sockaddr>) -> UInt32 { p.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { UInt32(bigEndian: $0.pointee.sin_addr.s_addr) } }
        var p = list
        while let i = p?.pointee {
            p = i.ifa_next
            let name = String(cString: i.ifa_name)
            guard name.hasPrefix("en") || name.hasPrefix("bridge") || name.hasPrefix("ap"), let a = i.ifa_addr, a.pointee.sa_family == UInt8(AF_INET), let m = i.ifa_netmask else { continue }
            let n = v4(a)
            if isPrivate(n) { out.append(("\(n >> 24).\(n >> 16 & 255).\(n >> 8 & 255).\(n & 255)", n, v4(m))) }
        }
        return out
    }
}

/// The back camera, looking for a QR code.
struct QrScanner: UIViewRepresentable {
    let found: (String) -> Void
    let problem: (String) -> Void

    final class Host: UIView, AVCaptureMetadataOutputObjectsDelegate {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        private let session = AVCaptureSession(), work = DispatchQueue(label: "scanner")
        var found: ((String) -> Void)?

        func start(_ problem: @escaping (String) -> Void) {
            AVCaptureDevice.requestAccess(for: .video) { [weak self] ok in
                guard let self else { return }
                guard ok else { return DispatchQueue.main.async { problem("Allow the camera for Sajilo Share in Settings to scan the code.") } }
                self.work.async {
                    let out = AVCaptureMetadataOutput()
                    guard let d = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back), let i = try? AVCaptureDeviceInput(device: d),
                          self.session.canAddInput(i), self.session.canAddOutput(out) else { return DispatchQueue.main.async { problem("The camera can't be used right now.") } }
                    self.session.addInput(i); self.session.addOutput(out)
                    out.setMetadataObjectsDelegate(self, queue: .main)
                    if out.availableMetadataObjectTypes.contains(.qr) { out.metadataObjectTypes = [.qr] }
                    self.session.startRunning()
                }
            }
            if let l = layer as? AVCaptureVideoPreviewLayer { l.session = session; l.videoGravity = .resizeAspectFill }
        }
        func stop() { found = nil; work.async { if self.session.isRunning { self.session.stopRunning() } } }
        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            if let s = objects.compactMap({ ($0 as? AVMetadataMachineReadableCodeObject)?.stringValue }).first { found?(s) }
        }
    }

    func makeUIView(context: Context) -> Host { let h = Host(); h.backgroundColor = .black; h.found = found; h.start(problem); return h }
    func updateUIView(_ v: Host, context: Context) { v.found = found }
    static func dismantleUIView(_ v: Host, coordinator: ()) { v.stop() }
}
