# AirPlay module: licences

This module turns the phone into an AirPlay screen mirroring receiver. It is built from:

| Part | Licence | Source |
|---|---|---|
| android-airplay-server (Kotlin bridge, renderers, JNI glue) | GPL-3.0 | github.com/jqssun/android-airplay-server @ a46cca0a |
| UxPlay (AirPlay protocol) | GPL-3.0 | github.com/FDH2/UxPlay @ df67c212 |
| playfair (FairPlay handshake, inside UxPlay) | GPL-3.0 | bundled with UxPlay |
| libplist | LGPL-2.1 | github.com/libimobiledevice/libplist @ f41b1ea6 |
| OpenSSL 3.4 (built by openssl-cmake, MIT) | Apache-2.0 | github.com/viaduck/openssl-cmake @ 4edd36a8 |
| FFmpeg (audio decoders) | LGPL-2.1+ | github.com/FFmpeg/FFmpeg @ 38b88335 |
| Oboe | Apache-2.0 | Maven: com.google.oboe:oboe:1.9.3 |

Halo Studio changes to those files: the audio capture tap in `audio_engine.cpp`, `audio_engine.h`,
`native_bridge.cpp` and `NativeBridge.kt` (search for "Halo Studio"). These changes are GPL-3.0 too.

## What this means

* GPL-3.0 code linked into the app makes the **whole app** a GPL-3.0 work once you give the APK
  to anyone (Play Store, a website, a friend). You must then offer the complete source of the
  app under GPL-3.0, keep these notices, and let people rebuild it. Selling it is allowed; closing
  the source is not.
* Personal use on your own phones, without giving the APK to anyone, carries no such duty.
* For a closed-source release, remove this module and license a commercial AirPlay receiver SDK.
  The HDMI capture input does not depend on this module.
* AirPlay is Apple's protocol. This receiver is a reverse-engineered implementation, not Apple
  certified, and an iOS update can break it until UxPlay catches up. Apple's MFi programme is for
  hardware makers and does not license screen mirroring receivers in phone apps.
* Apps that look like they impersonate Apple, or use Apple's trademarks in their name or icon,
  can be rejected by app stores. Describe it as "screen mirroring from iPhone".
