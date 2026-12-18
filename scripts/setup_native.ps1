# Windows version of setup_native.sh. Needs Git for Windows on PATH.
$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..\airplay\src\main\cpp\third_party")
function Fetch($dir, $url, $commit) {
  if (-not (Test-Path "$dir\.git")) { git init -q $dir; git -C $dir remote add origin $url }
  git -C $dir fetch -q --depth 1 origin $commit
  git -C $dir checkout -q --force FETCH_HEAD
  Write-Host "$dir @ $commit"
}
Fetch "UxPlay"        "https://github.com/FDH2/UxPlay.git"               "df67c212a433cf6dda3676dd40c097900d24e645"
Fetch "libplist"      "https://github.com/libimobiledevice/libplist.git" "f41b1ea67045e0c09339974d83e389972d84f166"
Fetch "openssl-cmake" "https://github.com/viaduck/openssl-cmake.git"     "4edd36a8dab5f85a8f92650b5bdf6e0cab13aab8"
Fetch "ffmpeg"        "https://github.com/FFmpeg/FFmpeg.git"             "38b88335f99e76ed89ff3c93f877fdefce736c13"
Write-Host "Native sources ready."
