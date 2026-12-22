"""Plays the part of an Android phone running "Send this phone's screen" (MirrorSender.kt):
the same packets, a moving 1280x720 test picture with black borders, and an 880 Hz tone."""
import math, re, socket, struct, subprocess, sys, time

seconds = int(sys.argv[1])
import os
if not os.path.exists("phone.h264"): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=960x720:rate=30", "-t", "10",
                "-vf", "pad=1280:720:160:0:black", "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-bf", "0", "-g", "30",
                "-pix_fmt", "yuv420p", "-x264-params", "aud=1:repeat-headers=1", "-f", "h264", "phone.h264"], check=True)
if len(sys.argv) < 3: sys.exit()
raw = open("phone.h264", "rb").read()
frames = [b"\0\0\0\1" + f for f in raw.split(b"\0\0\0\1\x09")[1:]]
frames = [b"\0\0\0\1\x09" + f[4:] for f in frames]
nals = re.split(b"\0\0\0?\1", raw[:2000])
sps = next(n for n in nals if n and n[0] & 31 == 7); pps = next(n for n in nals if n and n[0] & 31 == 8)
s = None
for _ in range(60):
    try: s = socket.create_connection(("127.0.0.1", 47800), 2); break
    except OSError: time.sleep(1)
s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
send = lambda kind, flags, t, data: s.sendall(struct.pack(">BBqi", kind, flags, t, len(data)) + data)
s.sendall(struct.pack(">II", 0x48414C4D, 1))
send(0, 0, 0, "Test Redmi".encode())
code = b"\0\0\0\1"
old = "old" in sys.argv   # an Android 9 phone: no sound
send(5, 0, 0, b"sound=old" if old else b"sound=on")
send(1, 0, 0, struct.pack(">iii", 1280, 720, len(sps) + 4) + code + sps + code + pps)
open(sys.argv[2], 'w').close()   # tells the check that the phone is sending
fps = 5 if "slow" in sys.argv else 30   # a virtual Android phone can't decode 30 a second
start = time.time(); i = 0
while time.time() - start < seconds:
    f = frames[i % len(frames)]
    send(2, 1 if i % 30 == 0 else 0, i * 1000000 // fps, f)
    n = 44100 // fps
    if not old: send(3, 0, i * 1000000 // fps, b"".join(struct.pack("<hh", v, v) for v in (int(9000 * math.sin(2 * math.pi * 880 * (i * n + k) / 44100)) for k in range(n))))
    i += 1
    time.sleep(max(0, start + i / fps - time.time()))
send(4, 0, 0, b"")
print("sent", i, "frames")
