# Sajilo Live

Native Android live-streaming studio: a game screen, the front-camera facecam, banners, images
and text are composited on the GPU into one 16:9 or 9:16 canvas, mixed with the microphone and
game sound, encoded once (H.264 + AAC) and streamed to YouTube, Facebook, TikTok or any RTMP(S)
server at the same time, with an optional MP4 copy on the phone.

## Game screen inputs

| Input | How it connects | Notes |
|---|---|---|
| **iPhone (AirPlay)** | iPhone > Control Center > Screen Mirroring > "Halo Studio …" | Built-in receiver. Same Wi-Fi for both phones. iPhone sound is captured too. GPL-3.0, see below. |
| **HDMI capture card** | USB-C HDMI capture card (UVC) on this phone; console, PC or iPhone HDMI adapter into the card | Lowest, steadiest latency. Card sound joins the mix when the phone allows a second recording. |
| **Android phone (Wi-Fi)** | Install this same app on the game phone, open it and tap **Send this phone's screen** in Sources; it finds the studio phone on the same Wi-Fi (or type the IP and port shown in the studio) | Screen as H.264 over the local network. Game sound on Android 10+ (games that block capture stay silent). |
| **This phone's screen** | Android screen capture prompt | For games on the same phone. Follows rotation. |

Whichever input is chosen feeds the **Game screen** layer, a real video layer in the scene
editor: drag and resize it on the preview, and use Fill (crop) / Fit / Stretch, zoom, pan,
crop edges, rotate, mirror, shape, border and opacity. "Fill the whole canvas" makes it cover
the full frame. The Sources tab shows a status card for the selected input and the facecam:
connection, received resolution, FPS, audio and a Reconnect button.

Fit keeps the picture's real shape inside the layer's own box (blurred copy in the empty space,
can be turned off), Fill crops evenly, Stretch only when chosen. Black borders that mirrored
screens send are found and removed automatically on the Game screen layer.

## Layouts and banner sizes (1080p canvas; for 720p multiply by 2/3)

Default output is 1920 x 1080 (16:9).

| Layout | Game | Facecam | Banner |
|---|---|---|---|
| 16:9 full game, cam above banner (default) | 1920 x 880 | 480 x 360, bottom-left of the game | 1920 x 200 along the bottom |
| 16:9 game left, banner and cam right | 1420 x 1080 | 500 x 630 | 500 x 450 |
| 16:9 full game, round cam | full canvas | round, corner | 640 x 160 (hidden at first) |
| 9:16 full game on top, cam below | 1080 x 530 at first, then the game's real shape | the rest | 960 x 140 on the divider (hidden at first) |
| 9:16 half game, half cam | 1080 x 960 (sides cut) | 1080 x 960 | 960 x 140 on the divider (hidden at first) |
| 9:16 game over facecam (adjustable) | 1080 x 864 | 1080 x 1056 | 960 x 140 on the divider (hidden at first) |
| 9:16 full game, round cam floating | full canvas | round, corner | 960 x 160 (hidden at first) |

The Fit/Fill slider on a video layer moves between "whole picture, space around it" and "box
filled, edges cut". "Box follows the game's shape" resizes the game box to the picture's real
shape whenever a phone connects or rotates.

The Layer tab shows the exact size for any image box. Other sizes are fitted without stretching.

## Viewer chat

Chat tab: YouTube live chat with your own YouTube Data API v3 key (channel @handle or video link),
Facebook live comments with a Graph API access token. Can be shown on the stream and read aloud.
TikTok has no public API for live comments.

## Android versions

Runs on Android 6.0 (API 23) and newer. Below that is not possible: the Jetpack Compose UI
libraries need API 23. iPhone mirroring (AirPlay) needs Android 8.0+ and is turned off below it.
Game sound from Halo Send needs Android 10+ on the game phone. Gallery recordings need Android 10+;
before that the MP4 goes to Android/data/app.halostudio/files/Movies/Halo Studio.

## Modules

| Module | What it does |
|---|---|
| `core` | Scene model (layers, boxes, fit, crop, zoom), presets, saved layouts, source interfaces |
| `compositor` | OpenGL ES 3 compositor: one GPU texture per source, draws to the encoder and the preview |
| `capture` | Front camera, HDMI capture (Camera2 external camera, falling back to UVCAndroid), screen capture |
| `audio` | Microphone, capture-card audio, mixer with per-channel gain, mute and meters |
| `airplay` | AirPlay mirroring receiver (UxPlay via android-airplay-server) with an audio tap for the mixer |
| `streaming` | H.264/AAC encoders, RTMP/RTMPS outputs (RootEncoder), MP4 recorder, adaptive bitrate |
| `app` | Foreground service, permissions and the Compose screens |

## Building

1. Android Studio (latest stable) with Android SDK 37 and NDK 27.0.12077973 installed.
2. Fetch the AirPlay receiver's native sources once (they are not stored in this zip):
   * macOS/Linux: `scripts/setup_native.sh`
   * Windows: `powershell -ExecutionPolicy Bypass -File scripts/setup_native.ps1`
3. Open the folder in Android Studio and run the `app` configuration on a phone.

The library versions in `gradle/libs.versions.toml` (AGP 9.4.1, Kotlin 2.2.10, Compose BOM
2026.05.00) are what the plan targets; if Android Studio offers newer ones, accept them.

## What has and hasn't been checked

* All Kotlin in `core`, `compositor`, `capture`, `audio`, `airplay`, `streaming` and the app's
  `Studio`/`StudioService` compiles against the Android 17 API (checked outside Gradle, with
  RootEncoder replaced by signature stubs).
* Not yet compiled: the Compose screens (`app/…/ui`, `MainActivity`), the Gradle build itself,
  and the native AirPlay code including the audio-tap patch. These need Android Studio.
* Nothing has run on a phone yet. Things to test first: iPhone discovery and mirroring, the
  iPhone sound reaching the mix, HDMI card detection on your phone, facecam orientation, and a
  test stream to an unlisted YouTube event.

## Licences, read before sharing the app

* `airplay` contains GPL-3.0 code (UxPlay, android-airplay-server). If you give the APK to anyone,
  the whole app must be released under GPL-3.0 with its source. For a closed-source app, drop
  the `airplay` module and license a commercial AirPlay receiver SDK; HDMI capture still works.
* AirPlay support is reverse-engineered, not Apple-certified, and an iOS update can break it.
* RootEncoder and UVCAndroid are Apache-2.0. Details: `airplay/NOTICE.md`.
