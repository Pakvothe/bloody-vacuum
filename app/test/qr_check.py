#!/usr/bin/env python3
"""qr_check.py DIR ANSWERS: compares what the harness answered with what qr_images.py expects."""
import os
import sys

got = {}
with open(sys.argv[2], encoding="utf-8", errors="replace") as f:
    for line in f.read().split("\n"):
        if not line:
            continue
        path, answer = line.split(" -> ", 1)
        count, text = answer.split(" ", 1)
        got[os.path.basename(path)[:-4]] = (int(count), text)

bad = []
read = damaged = 0
with open(os.path.join(sys.argv[1], "expected"), encoding="utf-8") as f:
    for line in f.read().split("\n"):
        if not line:
            continue
        name, how, text = line.split("\t")
        count, answer = got.get(name, (-999, ""))
        ok = count == len(text.encode()) and answer == text
        if how == "either":
            damaged += 1
            read += ok
            ok = ok or count == 0
        if not ok:
            bad.append("%s: %d %r" % (name, count, answer[:60]))

if bad:
    print("\n".join(bad))
    sys.exit("qr: %d pictures answered wrong" % len(bad))
print("qr: %d pictures as expected (%d of %d damaged ones still read)" % (len(got), read, damaged))
