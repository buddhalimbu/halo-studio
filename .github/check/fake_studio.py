"""Plays the streaming phone: accepts a screen from Sajilo Live, checks every packet the way
MirrorReceiver.kt does, and saves the picture and sound. Use: fake_studio.py port seconds name [slow]
With "slow", it reads at about 1 Mbit/s for the middle part, like bad Wi-Fi."""
import socket, struct, sys, time
port, seconds, name = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
slow = len(sys.argv) > 4
s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
if slow: s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 32768)
s.bind(("0.0.0.0", port)); s.listen(1); s.settimeout(120)
c, _ = s.accept(); c.settimeout(20); start = time.time()
def read(n):
    b = b""
    while len(b) < n:
        limit = slow and 5 < time.time() - start < 5 + seconds * 0.45
        d = c.recv(min(n - len(b), 6000 if limit else 1 << 20))
        if not d: raise EOFError
        b += d
        if limit: time.sleep(len(d) / 125000)
    return b
assert struct.unpack(">II", read(8)) == (0x48414C4D, 1)
video = open(name + ".h264", "wb"); audio = open(name + ".pcm", "wb")
frames = keys = sound = 0; last = -1; first_after_config = False; per = {}; csd = b""; part = 0; piece = open(f"{name}-0.h264", "wb")
def log(*a): print(f"{time.time() - start:6.1f}", *a, flush=True)
try:
    while time.time() - start < seconds:
        kind, flags, t, n = struct.unpack(">BBqi", read(14)); assert 0 <= n <= 8 << 20
        d = read(n)
        if kind == 0: log("hello", d.decode())
        elif kind == 1:
            w, h, k = struct.unpack(">iii", d[:12]); sps, pps = d[12:12 + k], d[12 + k:]
            assert sps[:5] in (b"\0\0\0\1\x67", b"\0\0\0\1\x27"), sps[:8]
            assert pps[:5] in (b"\0\0\0\1\x68", b"\0\0\0\1\x28"), pps[:8]
            log("config", w, "x", h); csd = sps + pps; first_after_config = True
            part += 1; piece.close(); piece = open(f"{name}-{part}.h264", "wb"); piece.write(csd)
        elif kind == 2:
            assert csd and (d[:4] == b"\0\0\0\1" or d[:3] == b"\0\0\1")
            if first_after_config: assert flags & 1, "first picture isn't a full one"; first_after_config = False
            assert t >= last, "time went backwards"; last = t
            open(f"{name}-{part}.txt", "a").write(f"{time.time():.2f}\n"); frames += 1; keys += flags & 1; piece.write(d); per[int(time.time() - start) // 5] = per.get(int(time.time() - start) // 5, 0) + len(d)
        elif kind == 3: sound += n; audio.write(d)
        elif kind == 4: log("bye"); break
        elif kind == 5: log("info", d.decode())
except (EOFError, socket.timeout) as e: log("ended", type(e).__name__)
took = time.time() - start
log(f"frames {frames} ({frames / took:.1f} a second), full pictures {keys}, sound {sound / 176400:.1f} s")
log("kbit/s each 5 s:", [round(v * 8 / 5000) for _, v in sorted(per.items())])
