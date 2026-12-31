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

adb("root"); time.sleep(3); adb("wait-for-device"); sh("settings put global hide_error_dialogs 1; settings put global window_animation_scale 0; settings put global transition_animation_scale 0")
for _ in range(6):   # the virtual phone's own home screen often hangs while it starts
    if not find("isn't responding"): break
    tap("Wait", must=False); time.sleep(5)
print(adb("install", "-g", apk))
sh(f"am start -W -n {PKG}/app.halostudio.MainActivity"); time.sleep(12); find("isn't responding") and tap("Wait", must=False); alive("first start"); shot("first-start"); say()

# the new frames, some with a name tag, speed or colour of their own; an old look must simply start without a frame
import json
FILES = f"/data/data/{PKG}/files"
def start(): sh(f"am start -W -n {PKG}/app.halostudio.MainActivity")
def look(style, tag=False, **more): return html.escape(json.dumps({"frame": {"style": style, "size": 1, "speed": "NORMAL", "animated": True, "tagOn": tag, "tag": "Name tag", "v": 2, **more}}))
def frame(style, tag=False, **more):
    prefs('<string name="gameName">NONE</string><string name="look">%s</string>' % look(style, tag, **more)); start(); time.sleep(7); shot("frame-" + style); alive("frame " + style)
for f in ("F2", "H1"): frame(f, f in ("F2", "F7", "G2"))
frame("F2", True, color=-10496, size=1.6, speed="FAST"); frame("DRAGON", True, color=-14296577)
# the panel: filters there, beauty gone, lists and round frames work
frame("F3")
if tap("Layer", must=False):
    tap("Facecam", must=False); shot("layer-facecam"); say()
    tap("Soft white glow", 6); time.sleep(1); shot("soft-list"); say()
    if not find("White Breathing"): fails.append("the soft white list is missing")
    tap("Moving lines"); sh("input swipe 900 1500 100 1500 300"); time.sleep(1); shot("lines-list")
    if tap("White", must=False): time.sleep(1); shot("white-list")
    for _ in range(18):
        if find("Face beauty"): fails.append("beauty is still there")
        if find("Facecam filters") and find("Soft skin"): break
        sh("input swipe 30 1900 30 1550 600"); time.sleep(1)
    if not find("Facecam filters"): fails.append("filters are missing")
    shot("filters"); say(); tap("Soft skin"); shot("filter-picked"); alive("frame controls")
if "frames failed" in adb("logcat", "-d"): fails.append("the frames didn't start"); print([l for l in adb("logcat", "-d").splitlines() if "frames failed" in l][:3])
# the facecam must look the same way up with and without voice delay and a frame
for d in (0, 200):
    for name, style in (("plain", "NONE"), ("frame", "H2")):
        prefs('<string name="gameName">NONE</string><int name="voiceDelay_NONE" value="%d" /><string name="look">%s</string>' % (d, look(style)))
        start(); time.sleep(7); shot(f"way-up-{name}-{d}"); alive(f"way up {name} {d}")
# turning the phone turns the facecam, also when 0.7.1 had saved another turn, and a hand-picked turn stays
def held(x, y): adb("emu", "sensor", "set", "acceleration", f"{x}:{y}:0"); time.sleep(3)
trail = lambda: sh(f"cat {FILES}/trail.txt")
held(0, 9.81); prefs('<string name="gameName">NONE</string><int name="facecamTurn" value="270" />'); start(); time.sleep(7); shot("turn-standing")
if "Facecam turn" in trail(): fails.append("facecam opened turned"); print(trail())
for want, x, y in ((90, -9.81, 0), (270, 9.81, 0), (180, 0, -9.81), (0, 0, 9.81)):
    held(x, y); shot(f"turn-{want}"); last = re.findall(r"Facecam turn: (\d+)", trail())
    print("TURN", want, last)
    if not last or int(last[-1]) != want: fails.append(f"facecam didn't turn to {want}")
held(-9.81, 0); sh(f"am force-stop {PKG}"); start(); time.sleep(7); shot("turn-opened-sideways"); print("OPENED SIDEWAYS", re.findall(r"Facecam turn: (\d+)", trail()))
sh(f"am force-stop {PKG}"); held(0, 9.81); start(); time.sleep(7)
if tap("180", 5):
    held(-9.81, 0); held(0, 9.81); shot("turn-by-hand"); last = re.findall(r"Facecam turn: (\d+)", trail()); print("BY HAND", last)
    if last != ["180"]: fails.append("the hand-picked turn didn't stay")
# closing the app and Android clearing it is not a crash; being ended while it runs still is reported
prefs('<string name="gameName">NONE</string>'); start(); time.sleep(7); tap("Exit"); time.sleep(4); print("after exit:", trail()[-300:])
pid = sh(f"pidof {PKG}").strip(); print("pid after exit", pid); sh(f"kill -9 {pid}") if pid else None; time.sleep(3); start(); time.sleep(6); shot("reopened-after-exit")
if find("closed unexpectedly"): fails.append("false crash report after closing the app")
sh(f"kill -9 $(pidof {PKG})"); time.sleep(3); start(); time.sleep(6); shot("reopened-after-kill")
if not find("closed unexpectedly"): fails.append("a real sudden end isn't reported")
else: say(); tap("Open the studio"); time.sleep(6)
if not find("Sources"): fails.append("studio didn't open after the report")
open("out/log-look.txt", "w").write("\n".join(l for l in adb("logcat", "-d", "-v", "time").splitlines() if re.search("Compositor|halostudio|EmulatedFake|Camera2Stream", l))[-200000:])
sh("input swipe 900 910 100 910 300"); time.sleep(1); sh("input swipe 900 910 100 910 300"); time.sleep(1)
if tap("About", 0, must=False) or (sh("input swipe 900 910 200 910 200"), time.sleep(1), tap("About"))[-1]:
    shot("about")
    if not find("Buddha Limbu"): fails.append("author isn't shown")
# moving banner: MP4 and GIF play on past their end, the switch stops them, a still banner stays still, picking works
import hashlib, io
from PIL import Image
def put(*files):
    sh(f"am force-stop {PKG}; rm -f {FILES}/banner.*")
    for f in files:
        adb("push", ".github/check/" + f, "/data/local/tmp/b"); sh(f"cp /data/local/tmp/b {FILES}/{f}; chown $(stat -c %u:%g /data/data/{PKG}) {FILES}/{f}; chmod 600 {FILES}/{f}; restorecon {FILES}/{f}")
def strip():
    """The banner's place on the preview, below the facecam."""
    i = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", out="raw"))).convert("RGB"); w, h = i.size
    return i.crop((int(w * .3), 722, int(w * .97), 808))
def moves(where, want):
    a = []
    for _ in range(8): a.append(hashlib.md5(strip().tobytes()).hexdigest()); time.sleep(.7)
    n = len(set(a)); print("BANNER", where, n, "different pictures of 8"); shot("banner-" + where.replace(" ", "-")); alive("banner " + where)
    if (n > 5) != want: fails.append(f"banner {where}: {n} different pictures")
STILL = '<string name="gameName">NONE</string>'
for name, files, extra, want in (("mp4", ("banner.png", "banner.mp4"), "", True), ("gif", ("banner.png", "banner.gif"), "", True),
        ("mp4 switched off", ("banner.png", "banner.mp4"), '<boolean name="bannerMoving" value="false" />', False), ("still", ("banner.png",), "", False)):
    put(*files); prefs(STILL + extra); start(); time.sleep(9); moves(name, want)
put("banner.png", "banner.mp4"); prefs(STILL); start(); time.sleep(6)
if tap("Layer"):
    tap("Banner"); shot("banner-panel"); say()   # the layer's own chip comes first
    b = find("Moving banner", 2)
    if not b: fails.append("no moving banner switch")
    else:
        sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(2); moves("after switching off", False)
        sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(2); moves("after switching on", True)
        sh("input swipe 500 1100 500 1900 300"); sh("input swipe 500 1100 500 1900 300"); time.sleep(1)
        b = find("Show"); sh(f"input tap 660 {(b[1] + b[3]) // 2}") if b else None; time.sleep(3); shot("banner-hidden")
        print("decoder while hidden:", len(re.findall(r"MovingBanner", sh("ps -T -A | grep -i movingb"))))
# through the phone's own file picker
put("banner.png"); sh("rm -f /sdcard/Download/*"); [adb("push", ".github/check/banner." + e, f"/sdcard/Download/pickme.{e}") for e in ("mp4", "gif")]
print(sh("content call --uri content://media --method scan_volume --arg external_primary")[:200]); time.sleep(3); print(sh("content query --uri content://media/external/file --projection _display_name:mime_type")[-300:])
prefs(STILL)
for e in ("mp4", "gif"):
    if e == "gif": sh("rm -f /sdcard/Download/pickme.mp4; content call --uri content://media --method scan_volume --arg external_primary"); time.sleep(3)
    [sh("am force-stop " + x) for x in ("com.google.android.documentsui", "com.android.documentsui", PKG)]; start(); time.sleep(6); tap("Layer"); c = [b for t, _, b in nodes() if t == "Banner"]
    if c: sh(f"input tap {(c[-1][0] + c[-1][2]) // 2} {(c[-1][1] + c[-1][3]) // 2}"); time.sleep(5); shot("picker-" + e); say()
    if not find("pickme." + e):
        tap("Show roots", must=False); shot("picker-roots"); say(); tap("Downloads", must=False); time.sleep(2); shot("picker-downloads"); say()
    c = [b for t, _, b in nodes() if t == "pickme." + e]   # the name itself, not the small preview button
    if not c: fails.append("no pickme." + e)
    else:
        x, y = (c[0][0] + c[0][2]) // 2, (c[0][1] + c[0][3]) // 2
        for how in (f"input touchscreen swipe {x} {y - 250} {x} {y - 250} 70", f"input tap {x - 60} {y - 200}", f"input touchscreen swipe {x} {y - 250} {x} {y - 250} 1200",
                    "input keyevent KEYCODE_ENTER", "input keyevent KEYCODE_TAB KEYCODE_TAB KEYCODE_TAB KEYCODE_DPAD_DOWN KEYCODE_DPAD_DOWN KEYCODE_ENTER", "input keyevent KEYCODE_DPAD_RIGHT KEYCODE_ENTER"):
            sh(how); time.sleep(2.5); here = [t for t, _, _ in nodes()]
            print("PICK", e, how, "->", " | ".join(t for t in here if t)[:260])
            o = [b for t, _, b in nodes() if t in ("Select", "SELECT", "Open", "OPEN")]
            if o: sh(f"input tap {(o[0][0] + o[0][2]) // 2} {(o[0][1] + o[0][3]) // 2}"); time.sleep(2.5); here = [t for t, _, _ in nodes()]
            if "Layer" in here: break
        time.sleep(7); print("PICKED", e, sh(f"ls -la {FILES} | grep banner")); f"banner.{e}" in sh(f"ls {FILES}") or fails.append("picked " + e + " wasn't kept"); moves("picked " + e, True)
[sh("am force-stop " + x) for x in ("com.google.android.documentsui", "com.android.documentsui", PKG)]
print("banner trail:", [l for l in trail().splitlines() if "anner" in l])
bl = [l for l in adb("logcat", "-d", "-v", "time").splitlines() if re.search("MovingBanner|Moving banner", l)]; print("\n".join(bl[-20:]))
sh(f"am force-stop {PKG}; rm -f {FILES}/banner.*")
# full facecam: every style opens, counts down, and goes back to the same corner
def full(extra): prefs('<string name="gameName">NONE</string><string name="look">%s</string>%s' % (look("F2"), extra)); start(); time.sleep(7)
for st in ("SCREEN", "FRAMED", "SIDE"):
    full('<string name="fullStyle">%s</string><int name="fullSeconds" value="20" />' % st)
    if not tap("Layer"): continue
    tap("Facecam"); time.sleep(1); shot(f"full-{st}-before"); say()
    if tap("Show full facecam now", 5):
        time.sleep(3); shot(f"full-{st}-on"); say()
        if not find("Back to corner"): fails.append(f"no way back from {st}")
        time.sleep(22); shot(f"full-{st}-after"); alive("full " + st)
        if find("Back to corner"): fails.append(f"{st} didn't go back")
print("CAMERA", [x for x in trail().splitlines() if "facecam " in x and " of " in x])
# the banner goes and comes back, filmed because it is quick
sh(f"am force-stop {PKG}"); adb("push", ".github/check/banner.png", "/data/local/tmp/b"); sh(f"cp /data/local/tmp/b {FILES}/banner.png; chown $(stat -c %u:%g /data/data/{PKG}) {FILES}/banner.png; chmod 600 {FILES}/banner.png; restorecon {FILES}/banner.png")
for bar in ("WIPE", "SLIDE", "FLIP", "SIDE", "FADE", "TOP"):
    full('<string name="fullBar">%s</string><int name="fullSeconds" value="120" />' % bar); tap("Layer"); tap("Facecam"); time.sleep(1); shot(f"bar-{bar}-before")
    if bar == "WIPE": find("Show full facecam now", 5); shot("bar-panel"); say()
    b = find("Show full facecam now", 5)
    if not b: fails.append("no full button for " + bar); continue
    v = subprocess.Popen(["adb", "shell", "screenrecord --time-limit 24 --bit-rate 12000000 /sdcard/v.mp4"]); time.sleep(2)
    sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}"); time.sleep(3); shot(f"bar-{bar}-full"); b = find("Back to corner"); sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}") if b else fails.append("no way back " + bar)
    v.wait(); time.sleep(2); shot(f"bar-{bar}-after"); adb("pull", "/sdcard/v.mp4", f"out/bar-{bar}.mp4"); alive("bar " + bar)
sh(f"am force-stop {PKG}; rm -f {FILES}/banner.*")
# the green cloth: the virtual camera shows green too, so parts of its picture go
def layers(): return re.findall(r'"(?:box|frame|shape)"[^}]*', html.unescape(sh(f"cat /data/data/{PKG}/shared_prefs/studio.xml")))
full('<int name="fullSeconds" value="120" />'); tap("Layer"); tap("Facecam"); time.sleep(1); shot("cloth-before"); kept = layers()
b = find("Remove green cloth", 8)
if not b: fails.append("no green cloth switch")
else:
    sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(3); shot("cloth-on"); alive("cloth"); say()
    for t in ("White + glow", "White", "Pick the cloth colour"): tap(t, 2); time.sleep(1.5); shot("cloth-" + t.replace(" ", "")); alive("cloth " + t)
    if find("No green or blue cloth"): fails.append("the green isn't seen")
    if not any("Green cloth: " in x and "not seen" not in x and "on" != x[-2:] for x in trail().splitlines()): fails.append("no cloth colour found")
    print("CLOTH", re.findall(r'"cloth\w+"[^/]*', sh(f"cat /data/data/{PKG}/shared_prefs/studio.xml")), [x for x in trail().splitlines() if "cloth" in x])
    for st in ("SCREEN", "FRAMED"):
        full(f'<string name="fullStyle">{st}</string><int name="fullSeconds" value="120" /><boolean name="clothOn" value="true" /><string name="clothLine">GLOW</string>'); shot("cloth-corner-" + st)
        tap("Layer"); tap("Facecam"); tap("Show full facecam now", 6); time.sleep(2); shot("cloth-full-" + st); tap("Back to corner"); time.sleep(2); alive("cloth full")
    b = find("Remove green cloth", 8)
    if b: sh(f"input tap 980 {(b[1] + b[3]) // 2}"); time.sleep(2); shot("cloth-off-again")
    if layers() != kept: fails.append("the green cloth changed the layout"); print("LAYERS", kept, layers())
# every format, the fill and move sliders, and that they are kept
for st, fm, fill, move in (("SCREEN", "AUTO", 1, -1), ("SCREEN", "AUTO", 1, 1), ("SCREEN", "AUTO", 0, 0), ("SCREEN", "SQUARE", 0, 0), ("FRAMED", "W16_9", 1, 0), ("FRAMED", "T2_3", 1, 0), ("SIDE", "SQUARE", 1, 0), ("SIDE", "W4_3", 1, 0)):
    full('<string name="fullStyle">%s</string><string name="fullFormat">%s</string><float name="fullFill" value="%s" /><float name="fullMove" value="%s" /><int name="fullSeconds" value="120" />' % (st, fm, fill, move))
    tap("Layer"); tap("Facecam"); tap("Show full facecam now", 5); time.sleep(2); shot(f"format-{st}-{fm}-{fill}-{move}"); alive("format")
def up(t):
    for _ in range(5):
        if find(t): return
        sh("input swipe 500 1100 500 1900 300"); time.sleep(1)
up("+ 30 seconds")
if tap("1:1"): time.sleep(1); shot("format-changed-while-open"); tap("Back to corner"); time.sleep(2); shot("format-back"); print("KEPT", re.findall(r'"full\w+"[^/]*', sh(f"cat /data/data/{PKG}/shared_prefs/studio.xml")))
full('<int name="fullSeconds" value="60" />')
if tap("Layer") and tap("Facecam") and tap("Show full facecam now", 5):
    time.sleep(2); tap("Sources"); shot("full-other-tab"); tap("Back to corner"); time.sleep(2); shot("full-by-button")
    if find("Back to corner"): fails.append("the button doesn't bring it back")
l = [x for x in trail().splitlines() if "Full facecam" in x]; print("FULL", l)
if not any("(button)" in x for x in l): fails.append("no way back by button")
# recording that starts with it, and the game phone that is turned sideways
prefs('<string name="gameName">ANDROID</string><boolean name="fullOnLive" value="true" /><int name="fullSeconds" value="120" /><string name="look">%s</string>' % look("F2")); start(); time.sleep(6)
adb("forward", "tcp:47800", "tcp:47800"); p = phone(100); time.sleep(6); shot("full-with-game"); tap("Layer"); tap("Facecam"); time.sleep(1); shot("full-game-before")
for st in ("Side by side", "Big with frame", "Full screen"):
    up(st)
    tap(st); tap("Show full facecam now", 5); time.sleep(2); shot("full-game-" + st[:4]); tap("Back to corner"); time.sleep(2)
sh("input swipe 500 1100 500 1900 300"); shot("full-game-after"); [adb("shell", "input swipe 900 910 100 910 300") for _ in range(2)]; tap("Go live"); time.sleep(1); shot("full-go-live"); say()
if tap("Record only", 3, must=False) or tap("Start recording", 3, must=False): time.sleep(5); shot("full-recording"); find("Back to corner") or fails.append("the recording didn't start with the full facecam")
print("FULL", [x for x in trail().splitlines() if "acecam: " in x or "live" in x]); p.kill(); p.wait(); time.sleep(3)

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
if "ANR in " + PKG in adb("logcat", "-d"): fails.append("the app stopped responding")
open("out/logcat.txt", "w").write("\n".join(adb("logcat", "-d", "-v", "time").splitlines()[-6000:]))
crash = adb("logcat", "-d", "-b", "crash"); open("out/crash.txt", "w").write(crash)
if "FATAL" in crash and PKG in crash: fails.append("crash in the log")
print("PROBLEMS:", fails or "none"); open("out/problems.txt", "w").write("\n".join(fails) or "none"); sys.exit(bool(fails))
# 0.7.7: all parts
