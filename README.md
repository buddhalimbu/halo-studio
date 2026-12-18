# Halo Studio

Native Android live-streaming studio: game screen (iPhone over AirPlay, or an HDMI capture card),
facecam, banner and text overlays, mixed with your microphone, composited on the GPU and streamed
over RTMP/RTMPS to YouTube, Facebook, TikTok (stream key) or any custom server, with optional local
recording.

## How the pieces fit

```
iPhone --Wi-Fi AirPlay--> :airplay (UxPlay + MediaCodec) --frames--> \
HDMI card --USB-C------> :capture (Camera2 or libuvc)  --frames-->  :compositor (OpenGL ES) --> preview + H.264 encoder --> :streaming (RTMP/RTMPS + MP4)
Front camera ----------> :capture (CameraX)            --frames--> /
iPhone sound + mic + HDMI sound --> :audio mixer --> AAC encoder --------------------------------^
```

| Module | What it does |
| --- | --- |
| `:core` | Scene/layer model, presets (16:9 game + side column; 9:16 stacked; 9:16 floating cam), source interfaces |
| `:compositor` | GPU compositor: fill / fit / stretch, crop, zoom, pan, rounded/circle masks, borders, opacity, layer order |
| `:airplay` | AirPlay screen-mirroring receiver (GPL-3.0, see `airplay/NOTICE.md`) |
| `:capture` | Facecam (CameraX), HDMI capture (Camera2 external camera, libuvc fallback), HDMI USB audio |
| `:audio` | Mixer: per-input volume, mute, meters, soft limiter |
| `:streaming` | Hardware H.264 + AAC, RTMP/RTMPS (RootEncoder), reconnect with backoff, adaptive bitrate, MP4 recording |
| `:app` | Foreground service + Jetpack Compose studio UI |

## Build

Easiest: push this folder to a GitHub repository. The included workflow (`.github/workflows/build.yml`)
fetches the native sources and builds a debug APK; download it from the run's **Artifacts**.

Locally (Linux or macOS; Windows: use WSL, because OpenSSL and FFmpeg are built with Unix tools):

1. Android Studio with SDK 37 and NDK 27.0.12077973 (SDK Manager > SDK Tools > NDK side by side).
2. `./scripts/setup_native.sh`
3. Open the folder in Android Studio, or run `./gradlew :app:assembleDebug`.

## Using it

1. Open Halo Studio on the streaming phone and allow camera, microphone, notifications and local network.
2. **Sources** tab > Game screen: **iPhone · AirPlay**. On the iPhone (same Wi-Fi): Control Centre >
   Screen Mirroring > **Halo Studio**. Status shows resolution, FPS and audio.
   Or choose **HDMI capture card** and plug the card into USB-C.
3. Drag and resize layers in the preview; switch to **Pan / zoom inside** to frame the game.
   **Layer** tab: Fill (no black bars) / Fit / Stretch, crop, zoom, shape, border.
4. **Go live** tab: pick YouTube / Facebook / TikTok / Custom, paste the stream key, choose 720p/1080p,
   30/60 fps and bitrate, then **GO LIVE**.

## Licence

GPL-3.0 (required because the AirPlay receiver is GPL-3.0). If you publish the APK you must also
publish this source code.
