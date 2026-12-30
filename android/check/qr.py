"""Holds a real Sajilo Live QR code in front of the virtual phone's camera and lets Sajilo Share scan it."""
s = open("android/check/share.py").read(); exec(s[:s.index("# to a pretend streaming phone")].split('t0 = sh(')[0])
open_app(); time.sleep(3); tap("Scan QR", exact=True); tap("While using the app", False) or tap("Allow", False)
for i in range(5):
    time.sleep(3); shot("scan")
    if not find("Point the camera"): break
say(); alive("scan")
if find("record audio"): tap("While using the app", False) or tap("Allow", False)
time.sleep(2); shot("after-scan"); say(); tap("Cancel", False, True); time.sleep(2); shot("scanned"); say(); expect("to Test phone", "the code wasn't read")
c = adb("logcat", "-d", "-b", "crash"); print(c[-2500:] if PKG in c else "no crash"); print("PROBLEMS:", fails or "none"); sys.exit(1 if fails else 0)
