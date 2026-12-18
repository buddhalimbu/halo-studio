#!/usr/bin/env bash
# Fetches the native sources the AirPlay receiver is built from, at the exact commits
# tested by jqssun/android-airplay-server (all GPL/LGPL/Apache compatible, see airplay/NOTICE.md).
set -euo pipefail
cd "$(dirname "$0")/../airplay/src/main/cpp/third_party"

fetch() { # name url commit
  if [ ! -d "$1/.git" ]; then
    git init -q "$1"
    git -C "$1" remote add origin "$2"
  fi
  git -C "$1" fetch -q --depth 1 origin "$3"
  git -C "$1" checkout -q FETCH_HEAD
  echo "$1 @ $3"
}

fetch UxPlay        https://github.com/FDH2/UxPlay.git             df67c212a433cf6dda3676dd40c097900d24e645
fetch libplist      https://github.com/libimobiledevice/libplist.git f41b1ea67045e0c09339974d83e389972d84f166
fetch openssl-cmake https://github.com/viaduck/openssl-cmake.git   4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8
fetch ffmpeg        https://github.com/FFmpeg/FFmpeg.git           38b88335f99e76ed89ff3c93f877fdefce736c13
echo "Native sources ready."
