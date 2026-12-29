"""Only the moving banner part of android.py, for a commit with [banner] in its message."""
s = open(".github/check/android.py").read()
a, b, c, d = s.index("# the new frames"), s.index("import json\n"), s.index("def look("), s.index("trail = lambda")
e, f, g = s.index("# moving banner:"), s.index("# receiving a game phone"), s.index('if "ANR in "')
exec(compile(s[:a] + s[b:c] + s[d:s.index("\n", d) + 1] + s[e:f] + s[g:], "banner", "exec"))
