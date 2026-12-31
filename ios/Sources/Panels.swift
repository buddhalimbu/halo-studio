import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Shared pieces

struct Head: View { let s: String; init(_ s: String) { self.s = s }; var body: some View { Text(s).font(.system(size: 15, weight: .semibold)) } }
struct Note: View { let s: String; init(_ s: String) { self.s = s }; var body: some View { Text(s).font(.system(size: 13)).foregroundColor(Look.muted).fixedSize(horizontal: false, vertical: true) } }

struct Chip: View {
    let title: String, on: Bool, action: () -> Void
    init(_ t: String, _ on: Bool, _ a: @escaping () -> Void) { title = t; self.on = on; action = a }
    var body: some View {
        Button(action: action) {
            Text(title).font(.system(size: 14, weight: .medium)).lineLimit(1).padding(.horizontal, 13).frame(height: 36)
                .background(RoundedRectangle(cornerRadius: 10).fill(on ? Look.red.opacity(0.22) : Look.card))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(on ? Look.red : Look.line))
                .foregroundColor(on ? Look.text : Look.muted)
        }
        .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A row of choices that scrolls sideways when it's too long.
struct Row<C: View>: View {
    @ViewBuilder let content: C
    var body: some View { ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { content }.padding(1) } }
}

struct Box<C: View>: View {
    @ViewBuilder let content: C
    var body: some View {
        VStack(alignment: .leading, spacing: 10) { content }.frame(maxWidth: .infinity, alignment: .leading).padding(14)
            .background(RoundedRectangle(cornerRadius: 14).fill(Look.card))
    }
}

struct SliderRow: View {
    let label: String
    let value: CGFloat, range: ClosedRange<CGFloat>
    var shown: String?
    let change: (CGFloat) -> Void
    init(_ l: String, _ v: CGFloat, _ r: ClosedRange<CGFloat>, shown: String? = nil, _ c: @escaping (CGFloat) -> Void) { label = l; value = v; range = r; self.shown = shown; change = c }
    var body: some View {
        VStack(spacing: 0) {
            HStack { Text(label); Spacer(); Text(shown ?? String(format: "%.0f%%", Double(value * 100))).monospacedDigit().foregroundColor(Look.muted) }.font(.system(size: 14))
            Slider(value: Binding(get: { min(range.upperBound, max(range.lowerBound, value)) }, set: change), in: range).accessibilityLabel(label)
        }
    }
}

private extension View {
    func plainField() -> some View { textInputAutocapitalization(.never).autocorrectionDisabled().textFieldStyle(.roundedBorder) }
}

struct PictureButton: View {
    let title: String, videos: Bool, done: (Data) -> Void
    @State private var item: PhotosPickerItem?
    init(_ t: String, videos v: Bool = false, _ d: @escaping (Data) -> Void) { title = t; videos = v; done = d }
    var body: some View {
        PhotosPicker(title, selection: $item, matching: videos ? .any(of: [.images, .videos]) : .images).buttonStyle(.bordered)
            .onChange(of: item) { i in
                guard let i else { return }
                Task { if let d = try? await i.loadTransferable(type: Data.self) { done(d) }; item = nil }
            }
    }
}

// MARK: - Sources

struct StatusCard: View {
    let title: String, s: SourceStatus, again: () -> Void
    var body: some View {
        let (color, word): (Color, String) = {
            switch s.state {
            case .connected: return (Look.green, "Connected")
            case .connecting: return (Look.amber, "Connecting")
            case .waiting: return (Look.amber, "Waiting")
            case .error: return (Look.red, "Problem")
            case .off: return (.gray, "Off")
            }
        }()
        Box {
            HStack { Circle().fill(color).frame(width: 10, height: 10); Text(title).fontWeight(.semibold); Spacer(); Text(word).font(.system(size: 13)).foregroundColor(color) }
            HStack {
                stat("Resolution", s.width > 0 ? "\(s.width)×\(s.height)".replacingOccurrences(of: ",", with: "") : "–"); Spacer()
                stat("FPS", s.state == .connected ? "\(s.fps)" : "–"); Spacer()
                stat("Audio", s.audio)
            }
            if !s.message.isEmpty { Note(s.message) }
            Button { again() } label: { Label("Reconnect", systemImage: "arrow.clockwise") }.buttonStyle(.bordered)
        }
    }
    private func stat(_ l: String, _ v: String) -> some View {
        VStack(alignment: .leading, spacing: 2) { Text(l).font(.system(size: 12)).foregroundColor(Look.muted); Text(v).font(.system(size: 15, weight: .medium)).monospacedDigit() }
    }
}

struct SourcesPanel: View {
    @ObservedObject var studio: Studio
    @ObservedObject var broadcast: Broadcast
    var body: some View {
        Head("Game screen input")
        Row { ForEach(GameInput.available) { g in Chip(g.label, studio.input == g) { studio.select(g) } } }
        switch studio.input {
        case .android:
            StatusCard(title: "Game phone over Wi-Fi", s: studio.gameStatus) { studio.reconnectGame() }
            Note("On the game phone (Android or iPhone), open Sajilo Live: Sources > \"Send this phone's screen\". Game sound needs Android 10 or newer, or any iPhone with this app. The game phone can also join this iPhone's Personal Hotspot.")
            PairButton { studio.mirror.pairCode() }
        case .card:
            StatusCard(title: "HDMI capture card", s: studio.gameStatus) { studio.reconnectGame() }
            Note("Shows the card's picture. Sound comes from the iPad's current audio input.")
        case .backCamera: StatusCard(title: "Back camera", s: studio.gameStatus) { studio.reconnectGame() }
        case .photo: PictureButton("Choose photo") { studio.addPicture($0, as: .game) }
        case .none: Note("No game input. Pick one above.")
        }
        StatusCard(title: studio.faceBack ? "Facecam (back camera)" : "Facecam (front camera)", s: studio.faceStatus) { studio.reconnectCamera() }
        Toggle("Camera on", isOn: Binding(get: { studio.cameraOn }, set: { studio.setCamera($0) }))
        HStack {
            Button("Switch camera") { studio.switchCamera() }.buttonStyle(.bordered)
            PictureButton(studio.hasFacePhoto ? "Change photo" : "Photo when camera is off") { studio.addPicture($0, as: .facePhoto) }
            if studio.hasFacePhoto { Button("Remove") { studio.removeFacePhoto() } }
        }
        Head("Rotate facecam")
        Row { ForEach([0, 90, 180, 270], id: \.self) { d in Chip("\(d)°", studio.facecamTurn == d) { studio.setFacecamTurn(d) } } }
        Note("Your facecam turns with the phone by itself. Change this only if your face is still sideways.")
        SliderRow("Voice delay", CGFloat(studio.voiceDelay), 0...500, shown: String(format: "%.2f s", Double(studio.voiceDelay) / 1000)) { studio.setDelay(Int($0 / 10) * 10) }
        Note("Holds your mic and facecam back so your voice lands on the game moment you're talking about. If you talk before the game moves, raise it; if after, lower it.")
        Button("Back to the starting value") { studio.setDelay(studio.input.usualDelay) }
        Head("Is this the game phone?")
        Button { studio.openSend() } label: { Text("Send this phone's screen").frame(maxWidth: .infinity, minHeight: 32) }.buttonStyle(.bordered).disabled(broadcast.running)
        Note(broadcast.running ? "End the stream first." : "Play here and stream from another phone. You keep hearing the game on this phone.")
    }
}

// MARK: - Layer

struct LayerPanel: View {
    @ObservedObject var studio: Studio
    @State private var asking = false
    @State private var text = ""

    private static let colors: [(String, UInt32)] = [("White", 0xFFFFFFFF), ("Red", 0xFFFF4D5A), ("Yellow", 0xFFFFC83D), ("Green", 0xFF3DD68C), ("Blue", 0xFF3D8BFF), ("Purple", 0xFFA35CFF), ("Pink", 0xFFFF5CC8), ("Black", 0xFF000000)]

    var body: some View {
        Row { ForEach(studio.scene.layers.reversed()) { l in Chip(l.name + (l.visible ? "" : " (hidden)"), studio.selected == l.id) { studio.selected = l.id } } }
        HStack {
            Button("Add text") { text = ""; asking = true }.buttonStyle(.bordered)
            PictureButton("Add image") { studio.addPicture($0, as: .layer) }
            PictureButton("Banner", videos: true) { studio.addBanner($0) }
        }
        .alert("Text overlay", isPresented: $asking) {
            TextField("e.g. Rank push tonight!", text: $text)
            Button("Cancel", role: .cancel) {}
            Button("Add") { let t = text.trimmingCharacters(in: .whitespaces); if !t.isEmpty { studio.addText(t) } }
        }
        if let n = studio.bannerNote { Note(n) }
        if let l = studio.scene.layer(studio.selected) { controls(l) } else { Note("Tap a layer on the preview, or pick one above.") }
    }

    private func toggle(_ t: String, _ l: Layer, _ p: WritableKeyPath<Layer, Bool>) -> some View {
        Toggle(t, isOn: Binding(get: { l[keyPath: p] }, set: { v in studio.edit(l.id) { $0[keyPath: p] = v } })).font(.system(size: 15))
    }
    private func slider(_ t: String, _ l: Layer, _ p: WritableKeyPath<Layer, CGFloat>, _ r: ClosedRange<CGFloat>, _ shown: ((CGFloat) -> String)? = nil) -> some View {
        SliderRow(t, l[keyPath: p], r, shown: shown?(l[keyPath: p])) { v in studio.edit(l.id) { $0[keyPath: p] = v } }
    }

    @ViewBuilder private func controls(_ l: Layer) -> some View {
        Head(l.name)
        toggle("Show", l, \.visible)
        toggle("Lock", l, \.locked)
        if l.source == SourceID.facecam { FullFaceControls(studio: studio); GreenClothControls(studio: studio) }
        if l.source == SourceID.banner { BannerControls(studio: studio) }
        if l.kind != .text {
            Head("Fit")
            Row { ForEach(FitMode.allCases) { m in Chip(m.label, l.fit == m) { studio.edit(l.id) { $0.fit = m } } } }
            if l.kind == .video, l.fit == .fit {
                SliderRow("Fit / Fill", l.fillAmount, 0...1, shown: "Fit \(Int(((1 - l.fillAmount) * 100).rounded()))% / Fill \(Int((l.fillAmount * 100).rounded()))%") { v in studio.edit(l.id) { $0.fillAmount = v } }
                toggle("Blurred picture in the empty space", l, \.blurBars)
            }
            if l.source == SourceID.game {
                toggle("Remove black borders automatically", l, \.autoTrim)
                toggle("Box follows the game's shape", l, \.matchShape)
                Button("Match game shape now") { studio.matchGameShape(l) }.buttonStyle(.bordered)
            }
            if l.kind == .image {
                let w = Int((l.box.width * (studio.scene.canvas == .landscape ? 1920 : 1080)).rounded()), h = Int((l.box.height * (studio.scene.canvas == .landscape ? 1080 : 1920)).rounded())
                Note("Best image size for this box: \(String(w)) × \(String(h)) px. Other sizes are fitted inside the box without stretching.")
            }
            Button("Fill the whole canvas") { studio.edit(l.id) { $0.box = .full; $0.fit = .fill } }.buttonStyle(.bordered)
        }
        if l.source == SourceID.facecam { FrameControls(studio: studio, l: l); filters(l) }
        if l.kind != .text {
            slider("Zoom", l, \.zoom, 1...8) { String(format: "%.1f×", Double($0)) }
            slider("Move picture left/right", l, \.panX, -1...1)
            slider("Move picture up/down", l, \.panY, -1...1)
            Head("Crop edges")
            slider("Left", l, \.crop.left, 0...0.45)
            SliderRow("Right", 1 - l.crop.right, 0...0.45) { v in studio.edit(l.id) { $0.crop.right = 1 - v } }
            slider("Top", l, \.crop.top, 0...0.45)
            SliderRow("Bottom", 1 - l.crop.bottom, 0...0.45) { v in studio.edit(l.id) { $0.crop.bottom = 1 - v } }
            HStack {
                Button("Rotate \(l.rotation)°") {
                    if l.source == SourceID.facecam { studio.setFacecamTurn(l.rotation + 90) } else { studio.edit(l.id) { $0.rotation = ($0.rotation + 90) % 360 } }
                }.buttonStyle(.bordered)
                Chip("Mirror", l.mirror) { studio.edit(l.id) { $0.mirror.toggle() } }
            }
            Head("Shape")
            Row { ForEach(LayerShape.allCases) { s in Chip(s.rawValue.capitalized, l.shape == s) { studio.edit(l.id) { $0.shape = s } } } }
            if l.shape == .rounded { slider("Corner radius", l, \.cornerRadius, 0...200) { "\(Int($0)) px" } }
            slider("Border", l, \.border, 0...24) { "\(Int($0)) px" }
            if l.border > 0 { Row { ForEach(Self.colors, id: \.1) { c in Chip(c.0, l.borderColor == c.1) { studio.edit(l.id) { $0.borderColor = c.1 } } } } }
        }
        slider("Opacity", l, \.opacity, 0...1)
        HStack {
            Button("Bring forward") { studio.move(l.id, by: 1) }.buttonStyle(.bordered)
            Button("Send back") { studio.move(l.id, by: -1) }.buttonStyle(.bordered)
            if l.kind != .video { Button("Remove", role: .destructive) { if l.id == SourceID.cover { studio.setCover(nil) } else { studio.remove(l.id) } } }
        }
    }

    @ViewBuilder private func filters(_ l: Layer) -> some View {
        Head("Facecam filters")
        Row { ForEach(VideoFilter.presets, id: \.0) { p in Chip(p.0, l.filter == p.1) { studio.edit(l.id) { $0.filter = p.1 } } } }
        slider("Smooth skin", l, \.filter.smooth, 0...1)
        slider("Brightness", l, \.filter.brightness, -1...1)
        slider("Contrast", l, \.filter.contrast, -1...1)
        slider("Colour", l, \.filter.saturation, -1...1)
        slider("Warmth", l, \.filter.warmth, -1...1)
    }
}

/// The moving banner's switch, and picking one from the Files app.
private struct BannerControls: View {
    @ObservedObject var studio: Studio
    @State private var picking = false
    var body: some View {
        if studio.bannerMoves {
            Toggle("Moving banner", isOn: Binding(get: { studio.bannerMoving }, set: { studio.bannerMoving = $0 })).font(.system(size: 15))
            Note("Turn this off to show the banner's first picture and save battery.")
        } else {
            Note("Tap Banner above to pick a picture, or a video (MP4) or GIF that moves by itself.")
        }
        Button("Choose a banner from Files") { picking = true }.buttonStyle(.bordered)
            .fileImporter(isPresented: $picking, allowedContentTypes: [.image, .gif, .movie]) { r in
                guard let u = try? r.get() else { return }
                let open = u.startAccessingSecurityScopedResource()
                defer { if open { u.stopAccessingSecurityScopedResource() } }
                if let d = try? Data(contentsOf: u, options: .mappedIfSafe) { studio.addBanner(d) } else { studio.bannerNote = "This file can't be opened." }
            }
    }
}

/// The facecam's frame and name tag.
private struct FrameControls: View {
    @ObservedObject var studio: Studio
    let l: Layer
    @State private var list: FrameGroup?
    private static let colors: [(String, UInt32)] = [("Cyan", 0xFF25D9FF), ("White", 0xFFFFFFFF), ("Red", 0xFFFF4D5A), ("Yellow", 0xFFFFC83D), ("Green", 0xFF3DD68C), ("Blue", 0xFF3D8BFF), ("Purple", 0xFFA35CFF), ("Pink", 0xFFFF5CC8), ("Black", 0xFF000000)]

    var body: some View {
        let f = l.frame, shown = list ?? f.style.group ?? .lines
        Head("Facecam frame")
        Row {
            Chip("None", f.style == .none) { set { $0.style = .none } }
            ForEach(FrameGroup.allCases) { g in
                Chip(g.label, f.style.drawn && shown == g) { list = g; if f.style.group != g, let first = FrameStyle.allCases.first(where: { $0.group == g }) { choose(first) } }
            }
            if studio.hasFaceFrame { Chip("My PNG", f.style == .custom) { set { $0.style = .custom } } }
        }
        PictureButton(studio.hasFaceFrame ? "Choose another PNG frame" : "Use my own PNG frame") { studio.addPicture($0, as: .faceFrame) }
        if f.style == .custom { Note("Use a PNG with a see-through middle, in about the same shape as your facecam.") }
        if f.style.drawn {
            Row { ForEach(FrameStyle.allCases.filter { $0.group == shown }) { s in Chip(s.label, f.style == s) { choose(s) } } }
            Toggle("Moving frame", isOn: Binding(get: { l.frame.animated }, set: { v in set { $0.animated = v } }))
            if f.animated { Row { ForEach(FrameSpeed.allCases) { s in Chip(s.label, f.speed == s) { set { $0.speed = s } } } } }
            SliderRow("Frame size", f.size, FacecamFrame.sizes) { v in set { $0.size = v } }
            if f.style.tinted {
                Row {
                    Chip("Own colour", f.color == nil) { set { $0.color = nil } }
                    ForEach(Self.colors, id: \.1) { c in Chip(c.0, f.color == c.1) { set { $0.color = c.1 } } }
                }
                ColorPicker("Any colour", selection: Binding(get: { Color(uiColor: argb(l.frame.color ?? 0xFFFFFFFF)) }, set: { c in
                    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
                    UIColor(c).getRed(&r, green: &g, blue: &b, alpha: &a)
                    func byte(_ v: CGFloat) -> UInt32 { UInt32((min(1, max(0, v)) * 255).rounded()) }
                    let v: UInt32 = 0xFF000000 | byte(r) << 16 | byte(g) << 8 | byte(b)
                    set { $0.color = v }
                }), supportsOpacity: false).font(.system(size: 15))
            }
            Button("Move in from the edge") { moveIn() }.buttonStyle(.bordered)
            Note("Use this when part of the frame is cut off at the side of the screen.")
        }
        Toggle("Name tag", isOn: Binding(get: { l.frame.tagOn }, set: { v in set { $0.tagOn = v } }))
        if f.tagOn {
            TextField("Name on the tag", text: Binding(get: { l.frame.tag }, set: { t in set { $0.tag = String(t.prefix(30)) } })).textFieldStyle(.roundedBorder)
        }
    }

    private func set(_ f: (inout FacecamFrame) -> Void) { studio.edit(l.id) { f(&$0.frame) } }

    private func choose(_ s: FrameStyle) {
        studio.edit(l.id) {
            // The frames follow the facecam's corners: a square one gets round corners, a round frame makes it a circle.
            if s.round { $0.shape = .circle } else if $0.shape == .rectangle || ($0.shape == .circle && $0.frame.style.round) { $0.shape = .rounded }
            $0.frame.style = s
        }
        // A little room, so nothing of the frame is cut off at the side of the screen.
        if !l.locked { moveIn() }
    }

    private func moveIn() {
        let wide = studio.format.canvas == .landscape
        studio.edit(l.id) { $0.box = $0.frame.movedIn($0.box, canvas: CGSize(width: wide ? 1920 : 1080, height: wide ? 1080 : 1920)) }
    }
}

// MARK: - Audio

struct AudioPanel: View {
    @ObservedObject var studio: Studio
    var body: some View {
        // The meters move by themselves, so this part redraws ten times a second.
        TimelineView(.periodic(from: .now, by: 0.1)) { t in
            VStack(spacing: 14) {
                if let c = studio.soundCheck() {
                    Text((c.ok == true ? "✓ " : c.ok == false ? "! " : "") + c.text).font(.system(size: 14)).fixedSize(horizontal: false, vertical: true)
                        .foregroundColor(c.ok == true ? Look.green : c.ok == false ? Look.amber : Look.muted).frame(maxWidth: .infinity, alignment: .leading)
                }
                ChannelRow(c: studio.mixer.mic, tick: t.date)
                if studio.input == .android { ChannelRow(c: studio.mixer.game, tick: t.date) }
            }
        }
        Toggle("Speaker mode", isOn: Binding(get: { studio.speakerMode }, set: { studio.setSpeakerMode($0) }))
        Note("Works with every game and brings your teammates' voices too. Play the game out loud, put this phone close to it, and the mic picks up the game, your team and you. The game sound sent over Wi-Fi is muted meanwhile. Turn this off when you use earphones on the game phone.")
        Note("Use earphones if you listen to the game near this phone, so its sound doesn't come in twice through the mic.")
    }
}

struct ChannelRow: View {
    let c: Channel
    let tick: Date
    var body: some View {
        Box {
            Toggle(isOn: Binding(get: { !c.muted }, set: { c.muted = !$0 })) {
                HStack { Text(c.label).fontWeight(.semibold); Spacer(); Text(c.muted ? "Muted" : "\(Int((c.gain * 100).rounded()))%").font(.system(size: 14)).foregroundColor(Look.muted) }
            }
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(Look.bg)
                    Capsule().fill(c.level > 0.9 ? Look.red : c.level > 0.6 ? Look.amber : Look.green).frame(width: g.size.width * CGFloat(min(1, c.level)))
                }
            }
            .frame(height: 8)
            Slider(value: Binding(get: { c.gain }, set: { c.gain = $0 }), in: 0...2).accessibilityLabel("\(c.label) volume")
        }
    }
}

// MARK: - Go live

struct GoLivePanel: View {
    @ObservedObject var studio: Studio
    @ObservedObject var broadcast: Broadcast
    @AppStorage("mbps") private var mbps = 6.0
    @AppStorage("record") private var record = false
    @State private var problem = ""

    var body: some View {
        let busy = broadcast.running
        ForEach($studio.destinations) { $d in
            Box {
                Toggle(isOn: $d.enabled) {
                    HStack {
                        Text(d.platform.label).fontWeight(.semibold); Spacer()
                        if let s = broadcast.outputs[d.id] { Text(s.phase.rawValue).font(.system(size: 14)).foregroundColor(s.phase == .live ? Look.green : s.phase == .failed ? Look.red : Look.amber) }
                    }
                }.disabled(busy)
                if d.enabled {
                    TextField("Server URL", text: $d.server).keyboardType(.URL).plainField().disabled(busy)
                    SecureField("Stream key", text: $d.key).textContentType(.oneTimeCode).plainField().disabled(busy)
                    Note(d.platform.help)
                    if let s = broadcast.outputs[d.id], !s.message.isEmpty { Text(s.message).font(.system(size: 14)).foregroundColor(Look.amber) }
                    if let s = broadcast.outputs[d.id], s.phase != .live { Button("Reconnect") { broadcast.reconnect(d.id) }.buttonStyle(.bordered) }
                }
            }
        }
        SliderRow("Video bitrate", CGFloat(mbps), 1.5...9, shown: String(format: "%.1f Mbps", mbps)) { mbps = (Double($0) * 10).rounded() / 10 }.disabled(busy)
        Toggle("Also record an MP4 to Photos", isOn: $record).disabled(busy)
        if !problem.isEmpty { Text(problem).font(.system(size: 14)).foregroundColor(Look.red) }
        if busy {
            big(broadcast.live ? "End stream" : "Stop recording") { broadcast.stop() }
            TimelineView(.periodic(from: .now, by: 1)) { _ in
                let n = studio.compositor.skipped
                Text("\(String(broadcast.kbps)) kbps · " + (n < 10 ? "Smooth" : "\(n) frames skipped because the phone was busy. Try 720p or 30 fps if this keeps growing."))
                    .font(.system(size: 14)).foregroundColor(n < 10 ? Look.green : Look.amber)
            }
        } else {
            big("Go live") { problem = studio.goLive(bitrate: Int(mbps * 1_000_000), record: record) ?? "" }
            Button { problem = studio.goLive(bitrate: Int(mbps * 1_000_000), record: true, only: true) ?? "" } label: { Text("Record only (no live)").frame(maxWidth: .infinity, minHeight: 32) }.buttonStyle(.bordered)
            if !broadcast.saved.isEmpty { Note(broadcast.saved) }
        }
        Note("Keep Sajilo Live open while you stream. iPhone stops the camera and the picture when you leave the app.")
        Head("Break screens")
        Row { ForEach(Cover.allCases) { c in Chip(c.rawValue, studio.cover == c) { studio.setCover(studio.cover == c ? nil : c) } } }
        Note(studio.cover.map { "Viewers see \"\($0.rawValue)\" and hear nothing. Tap it again to come back." } ?? "Covers the whole stream and mutes the mic and game sound, for breaks or when you type a password.")
    }

    private func big(_ t: String, _ a: @escaping () -> Void) -> some View {
        Button(action: a) { Text(t).font(.system(size: 17, weight: .bold)).foregroundColor(Look.bg).frame(maxWidth: .infinity, minHeight: 50).background(RoundedRectangle(cornerRadius: 14).fill(Look.red)) }.buttonStyle(.plain)
    }
}

// MARK: - Chat

struct ChatPanel: View {
    @ObservedObject var studio: Studio
    @ObservedObject var chat: ChatHub
    var body: some View {
        Toggle("Show chat on the stream", isOn: Binding(get: { studio.chatOnStream }, set: { studio.setChatOnStream($0) }))
        Toggle("Read new messages aloud", isOn: $chat.readAloud)
        Box {
            Text("YouTube").fontWeight(.semibold)
            SecureField("YouTube API key", text: $chat.youtubeKey).textContentType(.oneTimeCode).plainField()
            TextField("Live video link, or your channel @handle", text: $chat.youtubeTarget).plainField()
            Note("Create a free API key in Google Cloud: turn on \"YouTube Data API v3\" and make an API key. With your channel @handle, the app finds your current live stream by itself.")
            reader("YouTube")
        }
        Box {
            Text("Facebook").fontWeight(.semibold)
            SecureField("Facebook access token", text: $chat.facebookToken).textContentType(.oneTimeCode).plainField()
            TextField("Live video ID (optional)", text: $chat.facebookVideo).plainField()
            Note("Make a Page access token in Meta's Graph API Explorer with permission to read your page's live videos and comments. Leave the video ID empty and the app finds the live video by itself.")
            reader("Facebook")
        }
        Note("TikTok doesn't offer a public way for apps to read live comments, so TikTok chat can't be shown here.")
        HStack { Head("Messages"); Spacer(); if !chat.messages.isEmpty { Button("Clear") { chat.clear() } } }
        if chat.messages.isEmpty { Note("New messages show here once chat reading is on.") }
        ForEach(chat.messages.suffix(60).reversed()) { m in
            (Text(m.author + ": ").fontWeight(.semibold).foregroundColor(m.platform == "YouTube" ? Look.red : Color(uiColor: argb(0xFF7AA7FF))) + Text(m.text)).font(.system(size: 15))
        }
    }

    private func reader(_ n: String) -> some View {
        HStack {
            Button(chat.running.contains(n) ? "Stop reading" : "Read chat") { chat.toggle(n) }.buttonStyle(.bordered)
            Note(chat.status[n] ?? "Off")
        }
    }
}

// MARK: - Layouts

struct LayoutsPanel: View {
    @ObservedObject var studio: Studio
    let busy: Bool
    @State private var name = ""
    var body: some View {
        Head("Canvas")
        Group {
            Row {
                ForEach(Canvas.allCases) { c in Chip(c.label, studio.format.canvas == c) { studio.setCanvas(c) } }
                ForEach(Resolution.allCases) { r in Chip(r.label, studio.format.resolution == r) { studio.setFormat { $0.resolution = r } } }
                ForEach([30, 60], id: \.self) { f in Chip("\(f) fps", studio.format.fps == f) { studio.setFormat { $0.fps = f } } }
            }
        }.disabled(busy).opacity(busy ? 0.5 : 1)
        if Presets.hasSplit(studio.scene), let v = studio.scene.layer("game")?.box.bottom {
            SliderRow("Game and facecam split", v, 0.2...0.8, shown: "Game \(Int((v * 100).rounded()))% / Cam \(Int(((1 - v) * 100).rounded()))%") { studio.setSplit($0) }
        }
        Head("Ready-made layouts")
        ForEach((Presets.all + studio.layouts).filter { $0.canvas == studio.format.canvas }) { s in
            HStack {
                Button { studio.use(s) } label: {
                    HStack(spacing: 12) {
                        Thumb(scene: s)
                        Text(s.name).multilineTextAlignment(.leading)
                        Spacer()
                        if studio.scene.id == s.id { Image(systemName: "checkmark").foregroundColor(Look.red) }
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain)
                if s.id.hasPrefix("saved-") { Button("Delete", role: .destructive) { studio.deleteLayout(s.id) } }
            }
            .padding(10).background(RoundedRectangle(cornerRadius: 12).fill(Look.card))
        }
        HStack {
            TextField("Save this layout as", text: $name).textFieldStyle(.roundedBorder)
            Button("Save") { studio.saveLayout(name.isEmpty ? "My layout" : name); name = "" }.buttonStyle(.bordered)
        }
    }
}

// MARK: - About

struct AboutPanel: View {
    static let author = "Buddha Limbu", site = URL(string: "https://buddhalimbu.github.io")!
    var body: some View {
        Text("Sajilo Live Beta").font(.system(size: 22, weight: .bold))
        Note("Version " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""))
        Head("Developer")
        Text(Self.author).font(.system(size: 18, weight: .medium))
        Note("Stream your game, your face and your voice from a phone.")
        Link(destination: Self.site) { Label("Visit buddhalimbu.github.io", systemImage: "globe").frame(maxWidth: .infinity, minHeight: 32) }.buttonStyle(.bordered)
    }
}

/// A small drawing of a layout.
struct Thumb: View {
    let scene: StudioScene
    var body: some View {
        let size = scene.canvas == .landscape ? CGSize(width: 64, height: 36) : CGSize(width: 27, height: 48)
        ZStack(alignment: .topLeading) {
            Rectangle().fill(.black)
            ForEach(scene.layers.filter(\.visible)) { l in
                RoundedRectangle(cornerRadius: l.shape == .circle ? 20 : 0)
                    .fill(l.source == SourceID.game ? Color(uiColor: argb(0xFF3D8BFF)) : l.source == SourceID.facecam ? Look.amber : Look.green)
                    .frame(width: l.box.width * size.width, height: l.box.height * size.height)
                    .offset(x: l.box.left * size.width, y: l.box.top * size.height)
            }
        }
        .frame(width: size.width, height: size.height).clipShape(RoundedRectangle(cornerRadius: 4)).accessibilityHidden(true)
    }
}
