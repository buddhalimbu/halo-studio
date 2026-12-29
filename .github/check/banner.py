"""Only one part of android.py, for a commit with [banner] or [full] in its message."""
import sys
s = open(".github/check/android.py").read(); part = "full" if __file__.endswith("full.py") else "banner"
a, b, c, d = s.index("# the new frames"), s.index("import json\n"), s.index("def frame("), s.index("trail = lambda")
e, f, g = (s.index("# full facecam:"), s.index("# receiving a game phone"), s.index('if "ANR in "')) if part == "full" else (s.index("# moving banner:"), s.index("# full facecam:"), s.index('if "ANR in "'))
exec(compile(s[:a] + s[b:c] + s[d:s.index("\n", d) + 1] + s[e:f] + s[g:], part, "exec"))
