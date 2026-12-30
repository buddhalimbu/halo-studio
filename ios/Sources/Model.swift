import Network
import SwiftUI

/// Which phone to share to, how, and how it's going. Hands the choice to the screen broadcast.
@MainActor
final class ShareModel: ObservableObject {
    @Published private(set) var found: [String] = []
    @Published private(set) var state: SendState?
    @Published private(set) var blocked = false
    @Published var plan: SendPlan { didSet { store.set(try? JSONEncoder().encode(plan), forKey: "sendPlan"); share() } }
    /// The streaming phone's name on the screen.
    @Published private(set) var name: String { didSet { store.set(name, forKey: "name") } }
    /// nil = automatic.
    @Published var picked: SendLevel? { didSet { store.set(picked?.rawValue, forKey: "sendLevel"); plan.level = picked ?? .automatic } }
    private let store = UserDefaults.standard
    private var browser: NWBrowser?, server: NWListener?, watch: Task<Void, Never>?
    private let box = PlanBox()

    /// What the broadcast is given; read from the network queue.
    private final class PlanBox: @unchecked Sendable {
        private let lock = NSLock(); private var d = Data()
        var data: Data { get { lock.withLock { d } } set { lock.withLock { d = newValue } } }
    }

    init() {
        let s = UserDefaults.standard
        plan = s.data(forKey: "sendPlan").flatMap { try? JSONDecoder().decode(SendPlan.self, from: $0) } ?? SendPlan()
        name = s.string(forKey: "name") ?? ""
        picked = SendLevel(rawValue: s.string(forKey: "sendLevel") ?? "")
        plan.level = picked ?? .automatic
        plan.name = UIDevice.current.name
        #if targetEnvironment(simulator)
        if let a = ProcessInfo.processInfo.environment["SAJILO_STUDIO"] { use(address: a) }
        #endif
        share()
    }

    private func share() { box.data = (try? JSONEncoder().encode(plan)) ?? Data() }

    var sharing: Bool { state.map { $0.phase != .failed } ?? false }
    var chosen: Bool { plan.service != nil || plan.host != nil }
    /// Seen on this Wi-Fi right now.
    var here: Bool { found.contains(name) }

    func open() {
        guard watch == nil else { return }
        watch = Task { [weak self] in
            while !Task.isCancelled {
                self?.listen()
                let s = await Inside.ask(Inside.state, SendState.self)
                if self?.state != s { self?.state = s }
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
        browse()
        #if targetEnvironment(simulator)
        if let t = ProcessInfo.processInfo.environment["SAJILO_PRETEND"] {
            let g = PretendGame(); game = g
            Task { try? await Task.sleep(nanoseconds: 3_000_000_000); g.start(quiet: t == "quiet") }
        }
        #endif
    }
    #if targetEnvironment(simulator)
    private var game: PretendGame?
    #endif

    /// iOS closes this while the app is in the background, so it is opened again when needed.
    private func listen() {
        if let s = server { switch s.state { case .failed, .cancelled: server = nil; default: break } }
        if server == nil { let box = box; server = Inside.serve(Inside.plan, on: .global()) { box.data } }
    }

    func browse() {
        browser?.cancel()
        let b = NWBrowser(for: .bonjour(type: "_halomirror._tcp", domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] r, _ in
            let names = r.compactMap { if case .service(let n, _, _, _) = $0.endpoint { return n } else { return nil } }.sorted()
            MainActor.assumeIsolated {
                guard let self else { return }
                self.found = names
                // Nothing chosen yet: the phone that is there is the right one. A scanned one is used by name
                // from now on, because its address can change.
                if !self.chosen, let n = names.first { self.pick(n) } else if self.plan.service == nil, names.contains(self.name) { self.pick(self.name) }
            }
        }
        b.stateUpdateHandler = { [weak self] s in
            MainActor.assumeIsolated { if case .waiting(let e) = s, case .dns(let c) = e, c == -65570 { self?.blocked = true } else if case .ready = s { self?.blocked = false } }
        }
        b.start(queue: .main); browser = b
    }

    func pick(_ n: String) { name = n; plan.service = n; plan.host = nil }

    func use(_ c: PairCode) {
        if found.contains(c.name) { return pick(c.name) }
        guard let a = c.best else { return }
        name = c.name.isEmpty ? a.host : c.name
        plan.host = a.host; plan.port = a.port; plan.service = nil
    }

    /// Typed in, like 192.168.1.20:47800. False when it can't be an address.
    @discardableResult func use(address: String) -> Bool {
        let p = address.trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard let h = p.first, h.contains(".") else { return false }
        name = String(h); plan.host = String(h); plan.port = p.count > 1 ? UInt16(p[1]) ?? 47800 : 47800; plan.service = nil
        return true
    }
}
