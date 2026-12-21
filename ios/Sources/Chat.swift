import AVFoundation
import Foundation

struct ChatMessage: Identifiable, Equatable { let platform: String, author: String, text: String, id: String }

private struct ChatError: LocalizedError { let errorDescription: String?; init(_ s: String) { errorDescription = s } }

/// Reads viewer chat while you're live. YouTube: your own API key. Facebook: your own access token.
/// Both stay in this phone's Keychain and are only sent to Google or Facebook.
@MainActor
final class ChatHub: ObservableObject {
    @Published var youtubeKey = Keychain.get("ytKey") { didSet { Keychain.set("ytKey", youtubeKey) } }
    @Published var youtubeTarget = UserDefaults.standard.string(forKey: "ytTarget") ?? "" { didSet { UserDefaults.standard.set(youtubeTarget, forKey: "ytTarget") } }
    @Published var facebookToken = Keychain.get("fbToken") { didSet { Keychain.set("fbToken", facebookToken) } }
    @Published var facebookVideo = UserDefaults.standard.string(forKey: "fbVideo") ?? "" { didSet { UserDefaults.standard.set(facebookVideo, forKey: "fbVideo") } }
    @Published var readAloud = UserDefaults.standard.bool(forKey: "readAloud") { didSet { UserDefaults.standard.set(readAloud, forKey: "readAloud") } }
    @Published private(set) var messages: [ChatMessage] = []
    @Published private(set) var status: [String: String] = [:]
    @Published private(set) var running: Set<String> = []
    var onNew: (() -> Void)?
    private var tasks: [String: Task<Void, Never>] = [:]
    private let voice = AVSpeechSynthesizer()

    func clear() { messages = []; onNew?() }

    func toggle(_ name: String) {
        if running.contains(name) { stop(name); return }
        running.insert(name); status[name] = "Starting"
        tasks[name] = Task {
            do { if name == "YouTube" { try await youtube() } else { try await facebook() } }
            catch { if !Task.isCancelled { status[name] = Self.explain(error) } }
            if !Task.isCancelled { running.remove(name) }
        }
    }

    func stop(_ name: String) { tasks[name]?.cancel(); tasks[name] = nil; running.remove(name); status[name] = nil }

    // MARK: YouTube

    private func youtube() async throws {
        let key = youtubeKey.trimmingCharacters(in: .whitespaces), target = youtubeTarget.trimmingCharacters(in: .whitespaces)
        if key.isEmpty { throw ChatError("Add your YouTube API key first") }
        if target.isEmpty { throw ChatError("Add your live video link or your channel @handle") }
        status["YouTube"] = "Finding your live stream"
        let api = "https://www.googleapis.com/youtube/v3/"
        var chat: String?
        while chat == nil {
            if let v = try await videoID(target, api, key) {
                let j = try await get(api + "videos", ["part": "liveStreamingDetails", "id": v, "key": key])
                chat = (Self.first(j)?["liveStreamingDetails"] as? [String: Any])?["activeLiveChatId"] as? String
            }
            if chat == nil {
                status["YouTube"] = "Not live yet, or this stream has chat turned off. Checking again in 30 seconds"
                try await Task.sleep(nanoseconds: 30_000_000_000)
            }
        }
        status["YouTube"] = "Reading chat"
        var page: String?, first = true
        while true {
            var q = ["liveChatId": chat!, "part": "snippet,authorDetails", "maxResults": "200", "key": key]
            if let page { q["pageToken"] = page }
            let j = try await get(api + "liveChat/messages", q)
            if j["offlineAt"] != nil { status["YouTube"] = "The stream has ended"; return }
            add((j["items"] as? [[String: Any]] ?? []).compactMap { i in
                guard let t = (i["snippet"] as? [String: Any])?["displayMessage"] as? String, !t.isEmpty else { return nil }
                return ChatMessage(platform: "YouTube", author: (i["authorDetails"] as? [String: Any])?["displayName"] as? String ?? "Viewer", text: t, id: i["id"] as? String ?? UUID().uuidString)
            }, speak: !first)
            first = false
            page = j["nextPageToken"] as? String
            // YouTube says how long to wait; never faster than 3 s, to save the daily limit.
            try await Task.sleep(nanoseconds: UInt64(max(3000, j["pollingIntervalMillis"] as? Int ?? 5000)) * 1_000_000)
        }
    }

    /// A video link or id, a channel @handle or UC… id.
    private func videoID(_ t: String, _ api: String, _ key: String) async throws -> String? {
        if let r = t.range(of: #"(v=|youtu\.be/|/live/|/shorts/)[A-Za-z0-9_-]{11}"#, options: .regularExpression) { return String(t[r].suffix(11)) }
        var channel = t
        if !(t.hasPrefix("UC") && t.count == 24) {
            var h = t
            if let r = t.range(of: "youtube.com/@") { h = String(t[r.upperBound...].prefix { $0 != "/" && $0 != "?" }) }
            else if !t.hasPrefix("@"), t.range(of: #"^[A-Za-z0-9_-]{11}$"#, options: .regularExpression) != nil { return t }
            if !h.hasPrefix("@") { h = "@" + h }
            guard let id = Self.first(try await get(api + "channels", ["part": "id", "forHandle": h, "key": key]))?["id"] as? String else { throw ChatError("YouTube can't find the channel \(h)") }
            channel = id
        }
        let j = try await get(api + "search", ["part": "id", "channelId": channel, "eventType": "live", "type": "video", "key": key])
        return (Self.first(j)?["id"] as? [String: Any])?["videoId"] as? String
    }

    // MARK: Facebook

    private func facebook() async throws {
        let token = facebookToken.trimmingCharacters(in: .whitespaces), graph = "https://graph.facebook.com/v21.0/"
        if token.isEmpty { throw ChatError("Add your Facebook access token first") }
        var video = facebookVideo.trimmingCharacters(in: .whitespaces)
        if let r = video.range(of: "/videos/") { video = String(video[r.upperBound...].prefix { $0 != "/" && $0 != "?" }) }
        while video.isEmpty {
            status["Facebook"] = "Finding your live video"
            let j = try await get(graph + "me/live_videos", ["broadcast_status": #"["LIVE"]"#, "fields": "id", "access_token": token])
            video = (j["data"] as? [[String: Any]])?.first?["id"] as? String ?? ""
            if video.isEmpty { status["Facebook"] = "Not live yet. Checking again in 20 seconds"; try await Task.sleep(nanoseconds: 20_000_000_000) }
        }
        status["Facebook"] = "Reading comments"
        var first = true
        while true {
            let j = try await get(graph + video + "/comments", ["order": "reverse_chronological", "live_filter": "no_filter", "limit": "50", "fields": "id,message,from{name}", "access_token": token])
            add((j["data"] as? [[String: Any]] ?? []).reversed().compactMap { c in
                guard let t = c["message"] as? String, !t.isEmpty, let id = c["id"] as? String else { return nil }
                return ChatMessage(platform: "Facebook", author: (c["from"] as? [String: Any])?["name"] as? String ?? "Viewer", text: t, id: id)
            }, speak: !first)
            first = false
            try await Task.sleep(nanoseconds: 3_000_000_000)
        }
    }

    // MARK: Shared

    func add(_ fresh: [ChatMessage], speak: Bool) {
        let known = Set(messages.map(\.id)), new = fresh.filter { !known.contains($0.id) }
        if new.isEmpty { return }
        messages = Array((messages + new).suffix(200))
        onNew?()
        if speak, readAloud { new.suffix(3).forEach { voice.speak(AVSpeechUtterance(string: "\($0.author) says \($0.text)")) } }
    }

    private static func first(_ j: [String: Any]) -> [String: Any]? { (j["items"] as? [[String: Any]])?.first }

    private func get(_ url: String, _ query: [String: String]) async throws -> [String: Any] {
        var c = URLComponents(string: url)!
        c.queryItems = query.map { URLQueryItem(name: $0.key, value: $0.value) }
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let u = c.url else { throw ChatError("That address isn't valid") }
        let (d, r) = try await URLSession.shared.data(for: URLRequest(url: u, timeoutInterval: 15))
        let j = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] ?? [:]
        let code = (r as? HTTPURLResponse)?.statusCode ?? 0
        if !(200..<300).contains(code) { throw ChatError("HTTP \(code): \((j["error"] as? [String: Any])?["message"] as? String ?? "")") }
        return j
    }

    private static func explain(_ e: Error) -> String {
        if let u = e as? URLError { return u.code == .notConnectedToInternet ? "No internet connection" : u.localizedDescription }
        let m = e.localizedDescription, low = m.lowercased()
        if low.contains("quota") { return "YouTube's daily limit for this API key is used up; it resets at midnight Pacific time" }
        if low.contains("api key"), m.hasPrefix("HTTP 400") { return "YouTube says the API key isn't valid" }
        if low.contains("access token"), m.hasPrefix("HTTP") { return "Facebook says the access token isn't valid or has expired" }
        if m.hasPrefix("HTTP 403") { return "Access refused: \(m)" }
        return m
    }
}

/// Stream keys and tokens are passwords, so they live in the phone's Keychain.
enum Keychain {
    private static func query(_ k: String) -> [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: "sajilolive", kSecAttrAccount: k] }
    static func get(_ k: String) -> String {
        var q = query(k), out: CFTypeRef?
        q[kSecReturnData] = true
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return "" }
        return String(decoding: d, as: UTF8.self)
    }
    static func set(_ k: String, _ v: String) {
        SecItemDelete(query(k) as CFDictionary)
        if v.isEmpty { return }
        var q = query(k); q[kSecValueData] = Data(v.utf8)
        SecItemAdd(q as CFDictionary, nil)
    }
}
