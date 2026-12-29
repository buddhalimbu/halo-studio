"""Sends the screen of a virtual phone and turns it: does the picture fill the video afterwards?"""
import glob, os, re, subprocess, sys, time
s = open(".github/check/android.py").read()
exec(s[:s.index("print(adb(\"install\"")])
api, which = sys.argv[2], sys.argv[3]
print(adb("uninstall", PKG, ok=True), adb("install", "-g", apk))
sh("settings put system accelerometer_rotation 0; settings put system user_rotation 0"); time.sleep(2)
from PIL import Image, ImageChops
SEC = 150; turned = []
def run():
    st = subprocess.Popen(["python3", "../.github/check/fake_studio.py", "47810", str(SEC), which], cwd="out", stdout=open(f"out/{which}.log", "w"), stderr=subprocess.STDOUT)
    sh(f"am start -W -n {PKG}/app.halostudio.SendActivity"); time.sleep(5)
    b = find("192.168.1.20", 3) or find("Not listed", 0)
    if not b: shot(which + "-page"); say(); return st
    sh(f"input tap {b[0] + 60} {(b[1] + b[3]) // 2}"); sh("input keyevent KEYCODE_MOVE_END; input keyevent " + " ".join(["KEYCODE_DEL"] * 24)); sh("input text 10.0.2.2:47810"); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
    e = [b for t, c, b in nodes() if t == "Send"]
    if not e: sh("input swipe 500 1500 500 900 300"); time.sleep(1); e = [b for t, c, b in nodes() if t == "Send"]
    sh(f"input tap {(e[-1][0] + e[-1][2]) // 2} {(e[-1][1] + e[-1][3]) // 2}"); time.sleep(4); shot(which + "-ask"); say()
    for want in ("A single app", "Share one app"):
        if find(want): tap(want); time.sleep(1); shot(which + "-choice"); say(); tap("Entire screen", must=False) or tap("Share entire screen", must=False); time.sleep(1)
    for want in ("Share screen", "Start now", "Start", "Next"):
        b = [b for t, c, b in nodes() if t.lower() == want.lower()]
        if b: sh(f"input tap {(b[-1][0] + b[-1][2]) // 2} {(b[-1][1] + b[-1][3]) // 2}"); break
    time.sleep(4); shot(which + "-sending"); say()
    # a colourful picture in another app, like a game that is opened now
    sh("am start -a android.settings.SETTINGS"); time.sleep(3)
    time.sleep(15)   # the virtual phone is slow just after an app was opened
    for turn in (1, 0, 1, 3, 0, 1):
        sh(f"settings put system user_rotation {turn}")
        for _ in range(40):
            if re.search(r"mCurrentRotation=ROTATION_%d\b" % (turn * 90), sh("dumpsys window displays")): break
            time.sleep(.3)
        else: print("the virtual phone didn't turn to", turn)
        turned.append(time.time()); time.sleep(9)
    shot(which + "-screen"); return st
st = run(); st.wait(timeout=200); print(open(f"out/{which}.log").read())
# every picture that arrived: when, and how much of it the screen covers
rows = []
for f in sorted(glob.glob(f"out/{which}-*.h264"), key=lambda f: int(re.findall(r"-(\d+)\.h264", f)[0])):
    if os.path.getsize(f) < 2000: continue
    for o in glob.glob("out/fr-*"): os.remove(o)
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", f, "-vsync", "0", "-vf", "scale=iw/4:ih/4", "out/fr-%05d.png"])
    pics = sorted(glob.glob("out/fr-*.png")); at = [float(x) for x in open(f[:-5] + ".txt")]
    for t, o in zip(at, pics):
        i = Image.open(o).convert("L"); w, h = i.size
        box = i.point(lambda v: 255 if v > 24 else 0).getbbox() or (0, 0, 0, 0)
        rows.append((t, (box[2] - box[0]) * (box[3] - box[1]) / (w * h), f"{w * 4}x{h * 4}")); i.close()
    if pics: os.rename(pics[-1], f[:-5] + ".png")
for o in glob.glob("out/fr-*"): os.remove(o)
never = 0
for i, t in enumerate(turned):
    end = turned[i + 1] - .7 if i + 1 < len(turned) else t + 9
    r = [x for x in rows if t <= x[0] < end]; good = next((n for n in range(len(r)) if all(x[1] > .85 for x in r[n:])), None)
    never += good is None or not r
    print("TURN", api, which, i + 1, f"{len(r)} pictures,", "none came" if not r else "STAYED WRONG, screen covers %.0f%% of %s" % (r[-1][1] * 100, r[-1][2]) if good is None else "fits after %.1f s (%s)" % (r[good][0] - t, r[good][2]))
print("RESULT", api, which, f"{len(turned)} turns, {never} stayed wrong")
sh("settings put system user_rotation 0"); sh(f"am force-stop {PKG}")
for f in glob.glob("out/*.h264") + glob.glob("out/*.pcm"): os.remove(f)
