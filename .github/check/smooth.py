"""Runs the smoothness test on the virtual phone and looks into the recorded file."""
import glob, re, subprocess, sys
def adb(*a): r = subprocess.run(["adb", *a], capture_output=True); return (r.stdout + r.stderr).decode(errors="replace")
def smooth():
    apk = glob.glob("check-copy/*androidTest*.apk")
    if not apk: return ["no smoothness test"]
    print(adb("install", "-g", "-t", apk[0])); adb("logcat", "-c")
    r = adb("shell", "am instrument -w app.halostudio.airplay.test/androidx.test.runner.AndroidJUnitRunner"); print(r[-600:])
    log = adb("logcat", "-d", "-s", "SMOOTH:*", "VideoRenderer:*", "Compositor:*", "Mp4Recorder:*", "Broadcast:*", "VideoEncoder:*", "AudioEncoder:*", "MPEG4Writer:*", "AndroidRuntime:*"); print("\n".join(l for l in log.splitlines() if "\tat " not in l)[-14000:])
    bad = [] if "OK (" in r else ["the smoothness test failed"]
    adb("root"); adb("wait-for-device"); adb("pull", "/data/data/app.halostudio.airplay.test/files/smooth.mp4", "out/smooth.mp4")
    print(subprocess.run("ls -la out; ffprobe -hide_banner out/smooth.mp4", shell=True, capture_output=True, text=True))
    try:
        d = subprocess.check_output("ffmpeg -v error -i out/smooth.mp4 -vf format=gray -f rawvideo -", shell=True); W, H = 1280, 720
        n = [sum(1 << k for k in range(10) if d[f * W * H + 256 * W + (k * 64 + 32) * 2] > 120) for f in range(len(d) // (W * H))]
        n = [x for x in n[90:] if 0 < x < 430]; s = [b - a for a, b in zip(n, n[1:])]
        print("FILE", len(n), "frames, steps", {x: s.count(x) for x in sorted(set(s))})
        if len(n) < 200 or s.count(1) < len(s) * .85: bad.append("the recorded file isn't even")
        subprocess.run("ffmpeg -v error -y -ss 8 -i out/smooth.mp4 -frames:v 1 out/screens/smooth-file.png", shell=True)
    except Exception as e: print(e); bad.append("no recorded file")
    return bad
if __name__ == "__main__":
    import time; time.sleep(75)   # the virtual phone is busy with itself at first
    print(adb("shell", "top -b -n 1 -m 8"))
    f = smooth(); print("PROBLEMS:", f); sys.exit(bool(f))
