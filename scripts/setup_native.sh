#!/usr/bin/env bash
# Fetches the native sources the AirPlay receiver is built from, pinned to the exact commits
# that jqssun/android-airplay-server (a46cca0a, Oct 2026) builds and tests against.
set -euo pipefail
cd "$(dirname "$0")/../airplay/src/main/cpp/third_party"

fetch() { # dir url commit
  if [ ! -d "$1/.git" ]; then
    git init -q "$1"
    git -C "$1" remote add origin "$2"
  fi
  git -C "$1" fetch -q --depth 1 origin "$3"
  git -C "$1" checkout -q --force FETCH_HEAD
  echo "$1 @ $3"
}

fetch UxPlay        https://github.com/FDH2/UxPlay.git               df67c212a433cf6dda3676dd40c097900d24e645  # GPL-3.0
fetch libplist      https://github.com/libimobiledevice/libplist.git f41b1ea67045e0c09339974d83e389972d84f166  # LGPL-2.1
fetch openssl-cmake https://github.com/viaduck/openssl-cmake.git     4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8  # MIT (builds OpenSSL 3.4, Apache-2.0)
fetch ffmpeg        https://github.com/FFmpeg/FFmpeg.git             38b88335f99e76ed89ff3c93f877fdefce736c13  # LGPL-2.1+ (ALAC/AAC only)
echo "Native sources ready. Open the project in Android Studio and build."
