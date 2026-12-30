import SwiftUI

@main
struct SajiloShareApp: App {
    @StateObject private var m = ShareModel()
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            Home(m: m).preferredColorScheme(.dark).tint(Look.red).onAppear { m.open() }
                .onChange(of: phase) { if $0 == .active { m.browse() } }
        }
    }
}

struct Home: View {
    @ObservedObject var m: ShareModel
    enum Page: String, Identifiable { case scan, phones, quality; var id: String { rawValue } }
    @State private var page: Page?
    @State private var note = ""

    var body: some View {
        GeometryReader { p in
            ScrollView {
                VStack(spacing: 0) {
                    Text("Sajilo Share").font(.system(size: 26, weight: .heavy)).padding(.top, 16)
                    Spacer(minLength: 16)
                    if let s = m.state, s.phase != .failed { live(s, p.size) } else { idle(p.size) }
                }
                .padding(.horizontal, 20).padding(.bottom, 20).frame(maxWidth: 520).frame(maxWidth: .infinity, minHeight: p.size.height)
            }
        }
        .background(Look.bg.ignoresSafeArea()).foregroundColor(Look.text)
        .sheet(item: $page) { which in
            Group { switch which { case .scan: ScanPage(m: m, note: $note); case .phones: PhonesPage(m: m); case .quality: QualityPage(m: m) } }
                .foregroundColor(Look.text).tint(Look.red).preferredColorScheme(.dark)
        }
        #if targetEnvironment(simulator)
        .onAppear { page = ProcessInfo.processInfo.environment["SAJILO_PAGE"].flatMap(Page.init(rawValue:)) }
        #endif
    }

    // MARK: Before

    @ViewBuilder private func idle(_ s: CGSize) -> some View {
        let side = min(290, s.width * 0.78, s.height * 0.42)
        if m.chosen {
            BigCircle(title: "Start sharing", scan: false).allowsHitTesting(false)
                .overlay { BroadcastTap(title: "Start sharing").clipShape(Circle()) }.frame(width: side, height: side)
            lines("to \(m.name)", m.here ? "Ready on this Wi-Fi" : "Open Sajilo Live there and pick Phone (Wi-Fi)", m.here ? Look.green : Look.muted)
        } else {
            Button { note = ""; page = .scan } label: { BigCircle(title: "Scan QR code", scan: true) }.buttonStyle(.plain).frame(width: side, height: side)
            lines("Connect your streaming phone", "In Sajilo Live, open Sources, Phone (Wi-Fi), Show QR code", Look.muted)
        }
        if m.blocked { warn("Turn on Local Network for Sajilo Share in Settings, so it can find the streaming phone.") }
        if let f = m.state, f.phase == .failed { warn(f.message) } else if !note.isEmpty { warn(note) }
        if m.chosen { Text("iPhone asks once more: tap Start Broadcast, then open your game.").font(.system(size: 14)).foregroundColor(Look.muted).multilineTextAlignment(.center).padding(.top, 10) }
        Spacer(minLength: 20)
        HStack(spacing: 10) {
            pill("Quality: \(m.picked?.label ?? "Auto")") { page = .quality }
            pill("Game sound: \(m.plan.sound ? "on" : "off")") { m.plan.sound.toggle() }
        }
        HStack(spacing: 10) {
            tile("Scan QR", "qrcode.viewfinder") { note = ""; page = .scan }
            tile("Wi-Fi", "wifi") { page = .phones }
        }.padding(.top, 18)
    }

    private func lines(_ a: String, _ b: String, _ c: Color) -> some View {
        VStack(spacing: 5) {
            Text(a).font(.system(size: 19, weight: .bold)); Text(b).font(.system(size: 15)).foregroundColor(c)
        }.multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true).padding(.top, 22)
    }
    private func warn(_ t: String) -> some View { Text(t).font(.system(size: 15)).foregroundColor(Look.amber).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true).padding(.top, 10) }

    private func pill(_ t: String, _ a: @escaping () -> Void) -> some View {
        Button(action: a) { Text(t).font(.system(size: 15)).lineLimit(1).minimumScaleFactor(0.8).padding(.horizontal, 16).frame(height: 46).background(Capsule().fill(Look.panel)).overlay(Capsule().stroke(Look.line)) }.buttonStyle(.plain)
    }
    private func tile(_ t: String, _ i: String, _ a: @escaping () -> Void) -> some View {
        Button(action: a) {
            VStack(spacing: 9) { Image(systemName: i).font(.system(size: 25, weight: .medium)).foregroundColor(Look.soft).frame(height: 28); Text(t).font(.system(size: 15, weight: .semibold)) }
                .frame(maxWidth: .infinity).frame(height: 92).background(RoundedRectangle(cornerRadius: 20).fill(Look.card)).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    // MARK: While sharing

    @ViewBuilder private func live(_ s: SendState, _ size: CGSize) -> some View {
        let good = s.phase == .sending, side = min(208, size.height * 0.3)
        LiveCircle(color: good ? Look.green : Look.amber).frame(width: side, height: side)
        lines(good ? "Sharing now" : s.phase == .retrying && s.width > 0 ? "Connection lost" : "Connecting", "to \(m.name.isEmpty ? "Sajilo Live" : m.name)", Look.muted)
        if !good { warn("Open Sajilo Live on the streaming phone and pick Phone (Wi-Fi). Trying again by itself.") }
        Spacer(minLength: 20)
        VStack(spacing: 0) {
            line("Connection", !good ? "Trying again" : s.lowered.isEmpty ? "Good" : "Weak: \(s.lowered)", good && s.lowered.isEmpty ? Look.green : Look.amber)
            Look.line.opacity(0.6).frame(height: 1)
            line("Picture", s.width > 0 ? "\(min(s.width, s.height))p, up to \(s.level.fps) fps" : "Starting", Look.text)
            Look.line.opacity(0.6).frame(height: 1)
            line("Game sound", s.sound == .on ? "Sending" : s.sound == .off ? "Off" : "Silent so far", s.sound == .on ? Look.green : Look.amber)
        }.background(RoundedRectangle(cornerRadius: 18).fill(Look.panel))
        Text(s.sound == .silent ? "Now open your game. If the sound stays silent, this game blocks it: use Speaker mode in Sajilo Live." : "Now open your game and play. Sharing goes on in the background.")
            .font(.system(size: 15)).foregroundColor(Look.muted).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true).padding(.vertical, 16)
        Text("Stop sharing").font(.system(size: 18, weight: .bold)).foregroundColor(Look.soft).frame(maxWidth: .infinity).frame(height: 60)
            .background(RoundedRectangle(cornerRadius: 20).stroke(Look.red, lineWidth: 2)).overlay { BroadcastTap(title: "Stop sharing") }
    }

    private func line(_ a: String, _ b: String, _ c: Color) -> some View {
        HStack { Text(a); Spacer(minLength: 12); Text(b).fontWeight(.bold).foregroundColor(c).multilineTextAlignment(.trailing) }.font(.system(size: 16)).padding(.horizontal, 16).frame(minHeight: 54)
    }
}

// MARK: Sheets

private struct Sheet<C: View>: View {
    let title: String
    @ViewBuilder let content: C
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(title).font(.system(size: 21, weight: .bold)); Spacer()
                    Button { dismiss() } label: { Image(systemName: "xmark").font(.system(size: 15, weight: .bold)).frame(width: 44, height: 44).background(Circle().fill(Look.card)) }.buttonStyle(.plain).accessibilityLabel("Close")
                }
                content
            }.padding(20)
        }.background(Look.bg.ignoresSafeArea()).presentationDetents([.large])
    }
}

private struct Choice: View {
    let a: String, b: String, on: Bool, tap: () -> Void
    var body: some View {
        Button(action: tap) {
            HStack {
                VStack(alignment: .leading, spacing: 3) { Text(a).font(.system(size: 17, weight: .semibold)); if !b.isEmpty { Text(b).font(.system(size: 14)).foregroundColor(Look.muted) } }.multilineTextAlignment(.leading)
                Spacer()
                if on { Image(systemName: "checkmark").font(.system(size: 17, weight: .bold)).foregroundColor(Look.soft) }
            }
            .padding(.horizontal, 16).padding(.vertical, 11).frame(minHeight: 56)
            .background(RoundedRectangle(cornerRadius: 16).fill(on ? Look.red.opacity(0.14) : Look.card)).overlay(RoundedRectangle(cornerRadius: 16).stroke(on ? Look.red : .clear)).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
}

private func small(_ t: String) -> some View { Text(t).font(.system(size: 14)).foregroundColor(Look.muted).fixedSize(horizontal: false, vertical: true) }

private struct QualityPage: View {
    @ObservedObject var m: ShareModel
    @Environment(\.dismiss) private var dismiss
    private func about(_ l: SendLevel) -> String {
        switch l { case .light: return "Weak phone or slow Wi-Fi"; case .normal: return "Most phones"; case .smooth: return "Fast games, smoother"; case .high: return "Strong phone, sharp"; case .max: return "Very strong phone and fast Wi-Fi" }
    }
    var body: some View {
        Sheet(title: "Quality") {
            Choice(a: "Auto", b: "Best choice. This phone starts at \(SendLevel.automatic.label)", on: m.picked == nil) { m.picked = nil; dismiss() }
            ForEach(SendLevel.allCases) { l in Choice(a: l.label, b: about(l), on: m.picked == l) { m.picked = l; dismiss() } }
            small("It goes down by itself when the phone gets hot or the Wi-Fi is slow, and comes back later.")
        }
    }
}

private struct PhonesPage: View {
    @ObservedObject var m: ShareModel
    @State private var address = ""
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        Sheet(title: "Phones on this Wi-Fi") {
            if m.found.isEmpty { small("None found yet. On the streaming phone open Sajilo Live and pick Phone (Wi-Fi). Both phones must be on the same Wi-Fi. No router? Turn on the hotspot on one phone and join it with the other.") }
            ForEach(m.found, id: \.self) { n in Choice(a: n, b: "Ready", on: m.plan.service == n) { m.pick(n); dismiss() } }
            small("Not in the list? Type the address Sajilo Live shows").padding(.top, 10)
            HStack(spacing: 10) {
                TextField("192.168.1.20:47800", text: $address).keyboardType(.numbersAndPunctuation).autocorrectionDisabled().textInputAutocapitalization(.never).font(.system(size: 17))
                    .padding(.horizontal, 14).frame(height: 52).background(RoundedRectangle(cornerRadius: 14).fill(Look.card)).overlay(RoundedRectangle(cornerRadius: 14).stroke(Look.line))
                Button { if m.use(address: address) { dismiss() } } label: { Text("Use").font(.system(size: 16, weight: .bold)).foregroundColor(Look.bg).frame(width: 84, height: 52).background(RoundedRectangle(cornerRadius: 14).fill(Look.red)) }.buttonStyle(.plain)
            }
        }
    }
}

private struct ScanPage: View {
    @ObservedObject var m: ShareModel
    @Binding var note: String
    @State private var warn = ""
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        Sheet(title: "Scan QR code") {
            QrScanner(found: { t in
                guard let c = PairCode(t) else { warn = "That isn't a Sajilo Live code."; return }
                m.use(c); dismiss()
            }, problem: { note = $0; dismiss() }).frame(height: 380).clipShape(RoundedRectangle(cornerRadius: 24))
            VStack(spacing: 10) {
                Text("Point the camera at the QR code in Sajilo Live on your streaming phone.").font(.system(size: 17))
                small("Sources, Phone (Wi-Fi), Show QR code")
                if !warn.isEmpty { Text(warn).font(.system(size: 15)).foregroundColor(Look.amber) }
            }.multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.top, 10)
        }
    }
}
