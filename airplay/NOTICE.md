# AirPlay receiver — origin and licences

| Component | Where | Licence |
| --- | --- | --- |
| UxPlay (RAOP/AirPlay mirror server, playfair FairPlay code) | `src/main/cpp/third_party/UxPlay` (fetched) | GPL-3.0 |
| android-airplay-server by jqssun: JNI bridge, mDNS shim, audio engine, `io.github.jqssun.airplay.*` Kotlin files | `src/main/cpp/*.c/.cpp/.h`, `src/main/kotlin/io/github/...` | GPL-3.0 |
| libplist | fetched | LGPL-2.1 |
| OpenSSL 3.x (built by openssl-cmake) | fetched | Apache-2.0 (GPL-3.0 compatible) |
| FFmpeg (ALAC/AAC software decoders only) | fetched | LGPL-2.1+ |
| Oboe | Maven | Apache-2.0 |

Changes made for Halo Studio (also GPL-3.0):
- `audio_engine.cpp/.h`, `native_bridge.cpp`, `NativeBridge.kt`: "capture mode" so decoded iPhone audio
  is pulled by the studio mixer (`nativeServerAudioRead`) instead of being played on the speaker.
- `app/halostudio/airplay/AirPlayReceiver.kt`: new; turns the receiver into a compositor video source.

AirPlay is a trademark of Apple Inc. This project is not affiliated with or endorsed by Apple.
The protocol implementation is reverse-engineered; Apple does not license software AirPlay
mirroring receivers, and an iOS update can break compatibility until UxPlay is updated.
