"""Uses Sajilo Share on a virtual phone the way a person does, and checks what arrives."""
import glob, html, os, re, subprocess, sys, time
apk, live, api = sys.argv[1:4]; PKG = "app.sajiloshare"; LIVE = "app.halostudio.beta"
from PIL import Image
def adb(*a, out=False, ok=False):
    r = subprocess.run(["adb", *a], capture_output=True)
    if r.returncode and not ok: print("adb", a, r.stdout[-300:], r.stderr[-300:])
    return r.stdout if out == "raw" else r.stdout.decode(errors="replace")
sh = lambda c: adb("shell", c, ok=True)
def nodes():
    for _ in range(4):
        x = adb("exec-out", "uiautomator", "dump", "/dev/tty", ok=True)
        if "<hierarchy" in x: break
        time.sleep(1)
    return [(html.unescape(t or d), [int(v) for v in b]) for t, d, *b in re.findall(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"', x)]
fails = []; n = 0
def shot(name):
    global n; n += 1; open(f"out/screens/{n:02d}-{name}.png", "wb").write(adb("exec-out", "screencap", "-p", out="raw"))
def find(t, exact=False):
    for s, b in nodes():
        if (t.lower() == s.lower() if exact else t.lower() in s.lower()) and b[3] > b[1]: return b
def tap(t, must=True, exact=False):
    b = find(t, exact)
    if not b:
        if must: print("NOT FOUND:", t); fails.append("no " + t); shot("missing"); say()
        return False
    sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(1.5); return True
def say(): print("  ", " | ".join(t for t, _ in nodes() if t)[:900])
def expect(t, why):
    for _ in range(8):
        if find(t): return True
        time.sleep(1)
    fails.append(why); print("MISSING:", t); shot("missing"); say(); return False
def alive(w):
    if not sh(f"pidof {PKG}").strip(): fails.append("closed itself at " + w); print(adb("logcat", "-d", "-b", "crash")[-3000:])
def open_app(): sh(f"am start -W -n {PKG}/.MainActivity"); time.sleep(2)
def allow():
    """Android's own question before the screen is captured."""
    time.sleep(2); shot("android-asks"); say()
    for w in ("Share screen", "Start now", "Start", "Next"):
        if tap(w, False, True): return
    fails.append("no capture question")

adb("root"); time.sleep(3); adb("wait-for-device")
sh("settings put global hide_error_dialogs 1; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put system accelerometer_rotation 0; settings put system user_rotation 0")
print(adb("install", apk)); print(adb("install", "-g", live)); sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
t0 = sh(f"am start -W -n {PKG}/.MainActivity"); print("START", re.findall(r"TotalTime: \d+", t0)); time.sleep(3)
shot("first-start"); say(); alive("start"); expect("Connect your streaming phone", "first start"); expect("Scan QR code", "first start button")
tap("Quality"); shot("quality"); say(); tap("1080p 60 fps"); expect("Quality: 1080p 60", "quality isn't kept"); tap("Quality"); tap("Auto", exact=True)
tap("Game sound"); expect("Game sound: off", "sound switch"); tap("Game sound")
tap("USB cable"); shot("cable"); say(); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
tap("Scan QR", exact=True); time.sleep(1); shot("camera-question"); tap("While using the app", False) or tap("Allow", False); time.sleep(3); shot("scanner"); say(); expect("Point the camera", "scanner"); alive("scanner")
sh("input keyevent KEYCODE_BACK"); time.sleep(1); expect("Connect your streaming phone", "back from the scanner")
sh("settings put system font_scale 1.3"); time.sleep(3); open_app(); shot("large-letters"); sh("settings put system font_scale 1.0"); time.sleep(2); open_app()

# to a pretend streaming phone, turning the screen like a game does
def to(address):
    tap("Wi-Fi", exact=True); time.sleep(1); say(); b = find("192.168.1.20")
    if not b: fails.append("no address field"); shot("no-field"); return
    sh(f"input tap {b[0] + 60} {(b[1] + b[3]) // 2}"); time.sleep(1); sh(f"input text {address}"); time.sleep(1); shot("address"); tap("Share", exact=True); time.sleep(1)
def pretend(port, sec, name, *slow): return subprocess.Popen(["python3", "../android/check/fake_studio.py", str(port), str(sec), name, *slow], cwd="out", stdout=open(f"out/{name}.log", "w"), stderr=subprocess.STDOUT)
st = pretend(47810, 420, "send"); to("10.0.2.2:47810")
if find("record audio") or find("Record audio"): shot("sound-question"); tap("While using the app", False) or tap("Allow", False)
allow(); time.sleep(5); shot("sharing"); say(); alive("sharing"); expect("Sharing now", "not sharing"); print("STATE", [t for t, _ in nodes()])
sh("am start -a android.settings.SETTINGS"); time.sleep(20 if api == "34" else 12); turned = []
def held():
    """How the virtual phone's screen really is now, in quarter turns."""
    m = re.search(r"mCurrentRotation=(ROTATION_)?(\d+)", sh("dumpsys window displays")); v = int(m.group(2)) if m else -1
    return v // 90 if v >= 90 else v
for turn in (1, 0, 1, 3, 0, 1):
    sh(f"settings put system user_rotation {turn}"); asked = time.time()
    while held() != turn and time.time() - asked < 60: time.sleep(.5)
    ok = held() == turn; print(f"turned to {turn} after {time.time() - asked:.0f} s" if ok else f"the virtual phone itself did not turn to {turn}, it is {held()}")
    turned.append(time.time() if ok else None); time.sleep(20 if api == "34" else 8)
shot("game-sideways"); sh("settings put system user_rotation 0"); time.sleep(2); open_app(); shot("sharing-later"); say()
print("NOTE", "Sharing this screen" in sh("dumpsys notification --noredact"))
tap("Stop sharing"); time.sleep(2); shot("stopped"); say(); expect("Start sharing", "stop"); expect("to 10.0.2.2", "the last phone isn't remembered")
st.wait(timeout=440); print(open("out/send.log").read())
if " bye" not in open("out/send.log").read(): fails.append("the other phone wasn't told it stopped")
rows = []
for f in sorted(glob.glob("out/send-*.h264"), key=lambda f: int(re.findall(r"-(\d+)\.h264", f)[0])):
    if os.path.getsize(f) < 2000: continue
    for o in glob.glob("out/fr-*"): os.remove(o)
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", f, "-vsync", "0", "-vf", "scale=iw/4:ih/4", "out/fr-%05d.png"])
    pics = sorted(glob.glob("out/fr-*.png")); at = [float(x) for x in open(f[:-5] + ".txt")]
    for t, o in zip(at, pics):
        i = Image.open(o).convert("L"); w, h = i.size; box = i.point(lambda v: 255 if v > 24 else 0).getbbox() or (0, 0, 0, 0)
        rows.append((t, (box[2] - box[0]) * (box[3] - box[1]) / (w * h))); i.close()
    if pics: os.rename(pics[-1], "out/screens/received-" + os.path.basename(f)[:-5] + ".png")
for i, t in enumerate(turned):
    if t is None: continue
    r = [x for x in rows if t <= x[0] < t + (19.5 if api == "34" else 7.5)]
    good = next((k for k in range(len(r)) if all(x[1] > .85 for x in r[k:])), None)
    print("TURN", api, i + 1, len(r), "pictures", "WRONG" if good is None else f"fits after {r[good][0] - t:.1f} s")
    if r and good is None: fails.append(f"turn {i + 1} doesn't fit")
if sum(t is not None for t in turned) < 3: fails.append("the virtual phone hardly turned, so nothing is proved")

# the last phone with one tap, and nobody there
tap("Start sharing"); allow(); time.sleep(4); shot("nobody-there"); say(); expect("Trying again", "no word about a phone that isn't there"); tap("Stop sharing"); time.sleep(2)

# with the real Sajilo Live 0.7.5 on this same phone
open("p.xml", "w").write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"gameName\">ANDROID</string></map>")
sh(f"am start -W -n {LIVE}/app.halostudio.MainActivity"); time.sleep(8); sh(f"am force-stop {LIVE}"); adb("push", "p.xml", "/data/local/tmp/p.xml")
sh(f"D=/data/data/{LIVE}; mkdir -p $D/shared_prefs; cp /data/local/tmp/p.xml $D/shared_prefs/studio.xml; chown $(stat -c %u:%g $D) $D/shared_prefs $D/shared_prefs/studio.xml; chmod 771 $D/shared_prefs; chmod 660 $D/shared_prefs/studio.xml; restorecon -R $D/shared_prefs")
sh(f"am start -W -n {LIVE}/app.halostudio.MainActivity"); time.sleep(12); shot("live-waiting"); open_app(); time.sleep(6)
tap("Wi-Fi", exact=True); time.sleep(4); shot("phones-found"); say(); by_name = find("Tap to share"); print("FOUND BY NAME", bool(by_name)); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
if by_name: tap("Wi-Fi", exact=True); tap("Tap to share")
else: to("127.0.0.1:47800")
allow(); time.sleep(6); shot("sharing-to-live"); say(); expect("Sharing now", "not sharing to Sajilo Live")
sh(f"am start -W -n {LIVE}/app.halostudio.MainActivity"); time.sleep(6); shot("live-receives"); say(); expect("Connected", "Sajilo Live doesn't show it as connected")
open_app(); tap("Stop sharing", False); time.sleep(2); shot("end"); alive("the end")
mem = sh(f"dumpsys meminfo {PKG}"); print("MEMORY", re.findall(r"TOTAL PSS:\s+(\d+)|TOTAL\s+(\d+)", mem)[:1])
c = adb("logcat", "-d", "-b", "crash"); print(c[-2500:] if PKG in c else "no crash")
for f in glob.glob("out/*.h264") + glob.glob("out/*.pcm") + glob.glob("out/fr-*"): os.remove(f)
print("PROBLEMS:", fails or "none"); open("out/problems.txt", "w").write("\n".join(fails)); sys.exit(1 if fails else 0)
