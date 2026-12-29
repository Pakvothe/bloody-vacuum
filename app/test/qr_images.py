#!/usr/bin/env python3
"""qr_images.py DIR: camera-like pictures of invented QR codes, as requests for op 14 of the core.

Writes NAME.bin (width, height u16 LE, luma), `list` (the harness's input) and `expected` (what it must
answer). Needs qrencode and ImageMagick. Everything is seeded, so every run makes the same pictures.
"""
import concurrent.futures
import os
import random
import struct
import subprocess
import sys

OUT = sys.argv[1]
PIN = "0123456789abcdef" * 4
LINK = "bloodyvacuum://pair?host=192.168.1.20&port=8788&pin=" + PIN + "&code=00112233445566778899aabbccddeeff"
# Byte capacity by level for some versions: what fills the symbol, so that every block is used.
CAPACITY = {
    1: (17, 14, 11, 7), 2: (32, 26, 20, 14), 3: (53, 42, 32, 24), 4: (78, 62, 46, 34), 5: (106, 84, 60, 44),
    6: (134, 106, 74, 58), 7: (154, 122, 86, 64), 8: (192, 152, 108, 84), 9: (230, 180, 130, 98),
    10: (271, 213, 151, 119), 11: (321, 251, 177, 137), 12: (367, 287, 203, 155), 13: (425, 331, 241, 177),
    14: (458, 362, 258, 194), 15: (520, 412, 292, 220), 16: (586, 450, 322, 250), 17: (644, 504, 364, 280),
    18: (718, 560, 394, 310), 19: (792, 624, 442, 338), 20: (858, 666, 482, 382), 21: (929, 711, 509, 403),
    22: (1003, 779, 565, 439), 23: (1091, 857, 611, 461), 24: (1171, 911, 661, 511), 25: (1273, 997, 715, 535),
    27: (1465, 1125, 805, 625), 30: (1732, 1370, 982, 742), 32: (1952, 1538, 1112, 842),
    35: (2303, 1809, 1283, 983), 40: (2953, 2331, 1663, 1273),
}
LEVELS = "LMQH"


def text_of(length, seed):
    r = random.Random(seed)
    return "".join(r.choice("abcdefghijklmnopqrstuvwxyz0123456789:/?&=.-_") for _ in range(length))


def modules(version):
    return version * 4 + 17


def render(name, text, version=0, level="L", scale=6, size=(1280, 720), ops=(), mode=("-8",)):
    """One picture: the code centered on a gray-white frame, then ImageMagick operations."""
    cmd = ["qrencode", "-t", "PNG", "-s", str(scale), "-m", "4", "-l", level, *mode, "-o", "-"]
    if version:
        cmd += ["-v", str(version)]
    png = subprocess.run(cmd, input=text.encode(), capture_output=True, check=True).stdout
    w, h = size
    cmd = ["magick", "-seed", "7", "png:-", "-colorspace", "gray", "-depth", "8", "-type", "TrueColor", "-colorspace", "gray", "-background", "gray85", "-gravity", "center",
           "-virtual-pixel", "background", "-extent", "%dx%d" % (w, h), *ops, "-depth", "8", "gray:-"]
    env = dict(os.environ, MAGICK_THREAD_LIMIT="1")
    raw = subprocess.run(cmd, input=png, capture_output=True, check=True, env=env).stdout
    assert len(raw) == w * h, (name, len(raw))
    save(name, w, h, raw)


def save(name, w, h, raw):
    with open(os.path.join(OUT, name + ".bin"), "wb") as f:
        f.write(struct.pack("<HH", w, h) + raw)


def tilt(dx, dy, size=(1280, 720)):
    """Perspective: the frame's right side or bottom shrinks by the given fraction."""
    w, h = size
    points = [(0, 0, 0, 0), (w, 0, w - w * dy / 2, h * dx), (0, h, w * dy, h - h * dx / 4), (w, h, w - w * dy, h - h * dx)]
    return ["-distort", "Perspective", " ".join("%d,%d %d,%d" % p for p in points)]


SHADOW = ["(", "-size", "1280x720", "gradient:gray100-gray25", "-rotate", "90", "-resize", "1280x720!", ")",
          "-compose", "multiply", "-composite"]
NOISE = ["-attenuate", "0.6", "+noise", "Gaussian", "-colorspace", "gray"]


def cases():
    out = {}

    def add(name, text, expect=None, **kw):
        out[name] = (text if expect is None else expect, lambda: render(name, text, **kw))

    for v in (1, 2, 3, 5, 6, 7, 8, 9, 10, 12, 14, 15, 17, 20):
        for i, level in enumerate(LEVELS):
            add("v%02d%s" % (v, level), text_of(CAPACITY[v][i], v * 4 + i), version=v, level=level,
                scale=min(10, 640 // (modules(v) + 8)))
    for v in (21, 24, 25, 27, 30, 32, 35, 40):
        for i, level in enumerate(LEVELS):
            add("v%02d%s" % (v, level), text_of(CAPACITY[v][i], v * 4 + i), version=v, level=level, scale=4,
                size=(760, 760))
    add("link", LINK, scale=8)
    add("numeric", "31415926535897932384626433832795028841971693993751", mode=(), level="M")
    add("numeric1", "7", mode=())
    add("numeric2", "12345678901", mode=())
    add("alnum", "HTTP://EXAMPLE.COM/$%*+-./: ABC", mode=(), level="Q")
    add("alnum-even", "AB CD EF GH", mode=())
    add("mixed", "ABCDEFGHIJKLMNOP0123456789012345678901234567890abcdefgh", mode=())
    add("utf8", "café ñandú — 東京", level="M")
    for angle in (3, 11, 23, 37, 45, 62, 90, 135, 180, 222, 270, 341):
        add("rot%03d" % angle, LINK, scale=8, ops=["-distort", "SRT", str(angle)])
    add("rot30-v17", text_of(300, 1), level="M", scale=6, ops=["-distort", "SRT", "30"])
    add("tilt-right", LINK, scale=9, ops=tilt(0.14, 0.0))
    add("tilt-down", LINK, scale=9, ops=tilt(0.0, 0.10))
    add("tilt-both", LINK, scale=9, ops=tilt(0.10, 0.07))
    add("tilt-rot", LINK, scale=8, ops=["-distort", "SRT", "28", *tilt(0.10, 0.06)])
    add("tilt-v20", text_of(600, 2), scale=6, ops=tilt(0.09, 0.05))
    add("tilt-v2", "bloodyvacuum", level="M", scale=14, ops=tilt(0.12, 0.08))
    add("shadow", LINK, scale=8, ops=SHADOW)
    add("shadow-rot", LINK, scale=8, ops=["-distort", "SRT", "17", *SHADOW])
    add("dim", LINK, scale=8, ops=["+level", "5%,28%"])
    add("washed", LINK, scale=8, ops=["+level", "62%,96%"])
    add("inverted", LINK, scale=8, ops=["-negate"])
    add("inverted-rot", LINK, scale=8, ops=["-negate", "-distort", "SRT", "19"])
    add("inverted-shadow", LINK, scale=8, ops=["-negate", *SHADOW])
    add("blur", LINK, scale=8, ops=["-gaussian-blur", "0x2"])
    add("blur-small", LINK, scale=4, ops=["-gaussian-blur", "0x1"])
    add("noisy", LINK, scale=8, ops=NOISE)
    add("noisy-blur-rot-tilt", LINK, scale=8, ops=["-distort", "SRT", "14", *tilt(0.07, 0.04), "-gaussian-blur", "0x1", *NOISE])
    add("small", LINK, scale=3)
    add("small-rot", LINK, scale=4, ops=["-distort", "SRT", "33"])
    add("large", LINK, scale=12)
    add("crop720", LINK, scale=10, size=(720, 720))
    add("frame1080", LINK, scale=8, size=(1920, 1080))
    # Parts covered or missing: real error correction.
    add("covered-H", LINK, level="H", scale=8, ops=["-fill", "gray40", "-draw", "rectangle 640,360 740,460"])
    add("covered-Q", LINK, level="Q", scale=8, ops=["-fill", "white", "-draw", "rectangle 600,400 690,470"])
    add("covered-M", LINK, level="M", scale=8, ops=["-fill", "black", "-draw", "circle 690,390 690,418"])
    add("covered-much", LINK, expect="", level="L", scale=8, ops=["-fill", "gray40", "-draw", "rectangle 560,300 720,460"])
    add("covered-finder", LINK, expect="", scale=8, ops=["-fill", "gray85", "-draw", "rectangle 440,160 540,260"])
    return out


def broken(expected):
    """Pictures with no readable code: the answer must be nothing, never a trap."""
    r = random.Random(1)
    for i, (w, h) in enumerate([(720, 720), (720, 720), (1280, 720), (21, 21), (2048, 1000), (333, 77)]):
        save("noise%d" % i, w, h, r.randbytes(w * h))
        expected["noise%d" % i] = ""
    # Black and white noise in blocks, which makes many false finder patterns.
    for i, block in enumerate([2, 3, 5]):
        row = lambda: bytes(v for _ in range(720 // block + 1) for v in [r.choice((0, 255))] * block)[:720]
        raw = b"".join(line * block for line in (row() for _ in range(720 // block + 1)))
        save("blocks%d" % i, 720, 720, raw[:720 * 720])
        expected["blocks%d" % i] = ""
    # Nothing but finder patterns, and stripes.
    tile = 4
    finder = ["1111111", "1000001", "1011101", "1011101", "1011101", "1000001", "1111111"]
    raw = bytearray([255]) * (720 * 720)
    for y in range(720):
        for x in range(720):
            cx, cy = (x // tile) % 11, (y // tile) % 11
            if cx < 7 and cy < 7 and finder[cy][cx] == "1":
                raw[y * 720 + x] = 0
    save("finders", 720, 720, bytes(raw))
    save("flat", 720, 720, bytes([128]) * (720 * 720))
    save("stripes", 720, 720, bytes(0 if (x // 4) % 5 in (0, 2) else 255 for x in range(720)) * 720)
    expected.update(finders="", flat="", stripes="")


def mutated(expected):
    """Real codes damaged at random: the right text or nothing, never another one."""
    r = random.Random(2)
    either = []
    for source in ("link", "v07M", "v14Q", "tilt-rot", "small"):
        data = open(os.path.join(OUT, source + ".bin"), "rb").read()
        w, h = struct.unpack("<HH", data[:4])
        for i in range(12):
            raw = bytearray(data[4:])
            for _ in range(r.randint(1, 60)):
                bw, bh = r.randint(2, 60), r.randint(2, 60)
                x0, y0 = r.randrange(w - bw), r.randrange(h - bh)
                kind = r.randrange(3)
                for y in range(y0, y0 + bh):
                    for x in range(x0, x0 + bw):
                        raw[y * w + x] = 255 - raw[y * w + x] if kind == 0 else 0 if kind == 1 else 255
            name = "mut-%s-%02d" % (source, i)
            save(name, w, h, bytes(raw))
            expected[name] = expected[source]
            either.append(name)
    return either


def masks_used():
    """The masks of the matrix cases' symbols, read back from qrencode: all eight should appear."""
    seen = set()
    for v in (1, 2, 3, 5, 6, 7, 8, 9, 10, 12, 14, 15, 17, 20):
        for i, level in enumerate(LEVELS):
            art = subprocess.run(["qrencode", "-t", "ASCII", "-m", "0", "-l", level, "-v", str(v), "-8", "-o", "-"],
                                 input=text_of(CAPACITY[v][i], v * 4 + i).encode(), capture_output=True, check=True).stdout
            rows = art.decode().split("\n")
            dark = lambda x, y: rows[y][x * 2] == "#"
            bits = sum(dark(8, i) << i for i in range(6)) | dark(8, 7) << 6 | dark(8, 8) << 7 | dark(7, 8) << 8
            bits |= sum(dark(14 - i, 8) << i for i in range(9, 15))
            seen.add((bits ^ 0x5412) >> 10 & 7)
    return seen


def main():
    os.makedirs(OUT, exist_ok=True)
    all_cases = cases()
    with concurrent.futures.ThreadPoolExecutor(os.cpu_count()) as pool:
        list(pool.map(lambda c: c[1](), all_cases.values()))
    expected = {name: c[0] for name, c in all_cases.items()}
    broken(expected)
    either = mutated(expected)
    assert masks_used() == set(range(8)), "not all masks are covered"
    names = sorted(expected)
    with open(os.path.join(OUT, "list"), "w") as f:
        f.writelines("file:%s\n" % os.path.join(OUT, n + ".bin") for n in names)
    with open(os.path.join(OUT, "expected"), "w", encoding="utf-8") as f:
        for n in names:
            text = expected[n]
            f.write("%s\t%s\t%s\n" % (n, "either" if n in either else "exact", text))


main()
