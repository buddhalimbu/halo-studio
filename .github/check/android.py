"""Drives Sajilo Live on a virtual Android phone and takes pictures."""
import re, subprocess, sys, time, html
apk = sys.argv[1]; PKG = "app.halostudio.beta"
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
    return [(html.unescape(t or d), c, [int(v) for v in b]) for t, c, d, *b in
            re.findall(r'text="([^"]*)"[^>]*?class="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)]
def find(text, scroll=0):
    for i in range(scroll + 1):
        for t, c, b in nodes():
            if text.lower() in t.lower() and b[3] - b[1] > 8: return b
        if i < scroll: sh("input swipe 500 1900 500 1100 300"); time.sleep(1)
def tap(text, scroll=0, must=True):
    b = find(text, scroll)
    if not b:
        print("NOT FOUND:", text)
        if must: shot("missing"); fails.append("no " + text)
        return False
    sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(1.5); return True
fails = []; n = 0
def shot(name):
    global n; n += 1
    open(f"out/screens/{n:02d}-{name}.png", "wb").write(adb("exec-out", "screencap", "-p", out="raw"))
def alive(where):
    if not sh(f"pidof {PKG}").strip(): fails.append("app closed at " + where); print("CLOSED at", where)
def logs(name): open(f"out/log-{name}.txt","w").write("\n".join(l for l in adb("logcat", "-d", "-v", "time").splitlines() if re.search(r"Mirror|AndroidRuntime|MediaCodec|CCodec|OMX|ACodec|halostudio|adbd|avc: ", l))[-150000:])
def say(): print(" | ".join(t for t, _, _ in nodes() if t)[:1500])
def prefs(xml):
    open("p.xml", "w").write(f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>{xml}</map>")
    sh(f"am force-stop {PKG}; mkdir -p /data/data/{PKG}/shared_prefs"); adb("push", "p.xml", "/data/local/tmp/p.xml")
    sh(f"cp /data/local/tmp/p.xml /data/data/{PKG}/shared_prefs/studio.xml; chown $(stat -c %u:%g /data/data/{PKG}) /data/data/{PKG}/shared_prefs /data/data/{PKG}/shared_prefs/studio.xml; chmod 771 /data/data/{PKG}/shared_prefs; chmod 660 /data/data/{PKG}/shared_prefs/studio.xml; restorecon -R /data/data/{PKG}/shared_prefs")
def phone(sec, *extra):
    p = subprocess.Popen(["python3", "../.github/check/fake_phone.py", "900", "sending", "slow", *extra], cwd="out"); time.sleep(12); return p

adb("root"); time.sleep(3); adb("wait-for-device"); sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
print(adb("install", "-g", apk))
sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(12); alive("first start"); shot("first-start"); say()

# every frame with a name tag, and the face effect switched on; the old ones without the newer settings, as 0.7.0 saved them
def frame(name, style, beauty=True, tag=True, **more):
    import json
    look = {"frame": {"style": style, "color": -14296577, "size": 1, "animated": True, "tagOn": tag, "tag": "Name tag", **more}}
    if beauty: look["beauty"] = [0.8, 1, 0.2, 0.6, 0.6, 0.15, 0.1, 0.1]
    prefs('<string name="gameName">NONE</string><string name="look">%s</string>' % html.escape(json.dumps(look))); sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(8); shot("frame-" + name); alive("frame " + name)
for f in ("NEON", "GOLD", "NEPALI"): frame(f.lower(), f)
RED, BLUE, PINK, AQUA = -60366, -14791681, -60316, -15407396
frame("lights-cut", "LIGHTS", color=RED, color2=BLUE, corners="CUT")
frame("lights-gaming", "LIGHTS", False, color=PINK, color2=AQUA, corners="GAMING")
frame("lights-rainbow", "LIGHTS", False, False, rainbow=True, dots=False)
frame("energy", "ENERGY", color=PINK, color2=AQUA)
frame("energy-slant", "ENERGY", False, False, color=RED, color2=BLUE, corners="SLANT")
frame("nepal", "NEPAL"); time.sleep(3); shot("frame-nepal-later")
frame("dragon", "DRAGON", False, False); time.sleep(4); shot("frame-dragon-later")
# the new controls, and moving the facecam in from the edge
frame("controls", "LIGHTS", False, False, color=RED, color2=BLUE, corners="CUT")
if tap("Layer", must=False):
    tap("Facecam", must=False); shot("layer-facecam"); say()
    if tap("Neon lights", 6):
        shot("layer-lights"); tap("Energy", must=False); shot("layer-energy"); say()
        if tap("Move in from the edge", 3): time.sleep(1); shot("moved-in")
        sh("input swipe 500 1200 500 2000 300"); time.sleep(1)
        if find("Nepal Pride") and tap("None") and tap("Nepal Pride"): time.sleep(2); shot("picked-nepal")   # must be whole, both flags showing
        alive("frame controls")
trail = adb("logcat", "-d", "-v", "time")
for l in sorted(set(re.findall("(?:glowing frames failed|(?:LIGHTS|ENERGY|NEPAL|DRAGON) failed)[^\\n]{0,300}", trail))): print("FRAME:", l); fails.append("a glowing frame failed")
# a drawn face stands in for the camera, so the face finder and the face effect really run
if not find("Sources"): sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(5)
adb("push", ".github/check/face.png", "/data/local/tmp/face.png")
sh(f"mkdir -p /data/data/{PKG}/files; cp /data/local/tmp/face.png /data/data/{PKG}/files/check-face.png; chown $(stat -c %u:%g /data/data/{PKG}) /data/data/{PKG}/files /data/data/{PKG}/files/check-face.png; restorecon -R /data/data/{PKG}/files")
for d in (0, 200):
    prefs('<string name="gameName">NONE</string><int name="voiceDelay_NONE" value="%d" /><string name="look">%s</string>' % (d, html.escape('{"beauty":[1,1,1,1,1,1,1,1]}')))
    sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(14); shot(f"face-effect-{d}"); alive("face effect")
trail = sh(f"cat /data/data/{PKG}/files/* 2>/dev/null | strings | grep -iE 'face finder|face effects|frames failed'") + adb("logcat", "-d", "-v", "time")
for l in sorted(set(re.findall("(?:Face finder|face effects|frames failed)[^\\n]{0,160}", trail))): print("FACE:", l)
if "Face finder: found a face" not in trail: fails.append("face finder didn't find the drawn face")
if "face effects failed" in trail: fails.append("face effect failed")
sh(f"rm -f /data/data/{PKG}/files/check-face.png")
# the facecam must look the same way up with and without voice delay, a frame and a face effect
for d in (0, 200):
    for name, look in (("plain", None), ("frame", '{"frame":{"style":"MINIMAL","color":-1,"size":1,"animated":true,"tagOn":false,"tag":""}}'), ("beauty", '{"beauty":[0.8,1,0.2,0.6,0.6,0.15,0.1,0.1]}')):
        prefs('<string name="gameName">NONE</string><int name="voiceDelay_NONE" value="%d" />' % d + ('<string name="look">%s</string>' % html.escape(look) if look else ""))
        sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(8); shot(f"way-up-{name}-{d}"); alive(f"way up {name} {d}")
open("out/log-look.txt", "w").write("\n".join(l for l in adb("logcat", "-d", "-v", "time").splitlines() if re.search("Compositor|mlkit|MLKit|FaceFinder|halostudio|EmulatedFake|Camera2Stream", l))[-200000:])
sh("input swipe 900 910 100 910 300"); time.sleep(1); sh("input swipe 900 910 100 910 300"); time.sleep(1)
if tap("About", 0, must=False) or (sh("input swipe 900 910 200 910 200"), time.sleep(1), tap("About"))[-1]:
    shot("about")
    if not find("Buddha Limbu"): fails.append("author isn't shown")
if re.search("face effects failed|frames failed", adb("logcat", "-d")): fails.append("a facecam effect didn't start")
# receiving a game phone, every tab
prefs('<string name="gameName">ANDROID</string>'); sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(6)
adb("forward", "tcp:47800", "tcp:47800")
p = phone(100); shot("receiving"); say(); logs("receiving"); print(sh("netstat -ltn | grep 478")); alive("receiving")
if not find("Connected"): fails.append("phone not connected")
tap("Audio"); time.sleep(3); shot("audio"); say()
if not find("Game sound is arriving"): fails.append("sound check doesn't see the sound")
tap("Speaker mode", 1); sw = [b for t, c, b in nodes() if "Switch" in c or c.endswith("View")]
b = find("Speaker mode")
if b: sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(3)
shot("speaker-mode"); say(); alive("speaker mode")
if not find("Speaker mode is on"): fails.append("speaker mode didn't turn on")
if b: sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(3)
if not find("Game sound is arriving"): fails.append("sound didn't come back after speaker mode")
logs("audio")
for t in ("Layer", "Go live", "Chat", "Layouts"):
    if tap(t): shot("tab-" + t.replace(" ", "-").lower()); alive(t)
p.kill(); p.wait(); time.sleep(3)
p = phone(25, "old"); sh("input swipe 200 910 900 910 200"); time.sleep(2); tap("Audio"); time.sleep(7); shot("audio-old-phone"); say()
if not find("Android 9 or older"): fails.append("reason for no sound isn't shown")
p.kill(); p.wait(); time.sleep(3)

# sending this screen
import threading
def send(port, seconds, name, *slow):
    st = subprocess.Popen(["python3", "../.github/check/fake_studio.py", str(port), str(seconds), name, *slow], cwd="out", stdout=open(f"out/{name}.log", "w"), stderr=subprocess.STDOUT)
    sh(f"am start -W -n {PKG}/app.halostudio.SendActivity"); time.sleep(3)
    if name == "send": shot("send-page"); say()
    b = find("192.168.1.20", 3) or find("Not listed", 0)
    sh(f"input tap {b[0] + 60} {(b[1] + b[3]) // 2}"); sh("input keyevent KEYCODE_MOVE_END; " + "input keyevent " + " ".join(["KEYCODE_DEL"] * 24)); sh(f"input text 10.0.2.2:{port}"); sh("input keyevent KEYCODE_BACK"); time.sleep(1)
    e = [b for t, c, b in nodes() if t == "Send"]
    if not e: sh("input swipe 500 1500 500 900 300"); time.sleep(1); e = [b for t, c, b in nodes() if t == "Send"]
    sh(f"input tap {(e[-1][0] + e[-1][2]) // 2} {(e[-1][1] + e[-1][3]) // 2}"); time.sleep(3); shot(name + "-ask")
    tap("Start now"); time.sleep(5); shot(name + "-sending"); say(); alive("sending")
    if not find("Sending to the studio"): fails.append(name + " isn't sending")
    services = sh(f"dumpsys activity services {PKG}")
    print("studio service running while sending:", "StudioService" in services); 
    if "StudioService" in services: fails.append("studio still runs while sending")
    mic = sh("dumpsys media.camera | grep -iE 'Camera ID.*app|Client package' "); print("camera users:", mic.strip()[:300])
    # something that moves, turned sideways like a game
    sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1"); 
    end = time.time() + seconds + 25
    while st.poll() is None and time.time() < end: sh("input swipe 900 700 900 200 200"); sh("input swipe 900 200 900 700 200")
    sh("settings put system user_rotation 0"); time.sleep(3)
    shot(name + "-after"); say(); tap("Stop sending", 1, must=False); sh("input keyevent KEYCODE_BACK"); time.sleep(1); print(open(f"out/{name}.log").read())
send(47810, 25, "send")
send(47811, 60, "slow", "slow")

# back to the studio: everything has to start again
[(sh("input keyevent KEYCODE_BACK"), time.sleep(2)) for _ in range(3) if not find("Go live")]; time.sleep(8); logs("again"); p = phone(20); shot("studio-again"); say(); alive("studio again")
if "StudioService" not in sh(f"dumpsys activity services {PKG}"): fails.append("studio didn't start again")
if not find("Connected"): fails.append("no picture after sending")
p.kill(); p.wait(); time.sleep(3)
open("out/logcat.txt", "w").write("\n".join(adb("logcat", "-d", "-v", "time").splitlines()[-6000:]))
crash = adb("logcat", "-d", "-b", "crash"); open("out/crash.txt", "w").write(crash)
if "FATAL" in crash and PKG in crash: fails.append("crash in the log")
print("PROBLEMS:", fails or "none"); open("out/problems.txt", "w").write("\n".join(fails) or "none"); sys.exit(bool(fails))
