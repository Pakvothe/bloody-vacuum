"""Differential tests: the Blood formats against the Python reference, on the same bytes."""
import base64
import hashlib
import json
import os
import random
import struct
import subprocess
import sys
import unittest
import urllib.parse
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "tools"))
import fake_cloud  # noqa: E402
import miio  # noqa: E402
import probe  # noqa: E402

TOOL = os.path.join(HERE, "..", "out", "reltool")


def h(data):
    return data.hex() if data else "-"


def ask(lines):
    """One process for the whole batch: a trap would break it and fail the test."""
    done = subprocess.run([TOOL], input="".join(" ".join(x) + "\n" for x in lines), capture_output=True,
                          text=True, timeout=50)
    assert done.returncode == 0, (done.returncode, done.stderr[-500:])
    answers = done.stdout.split("\n")[:-1]
    assert len(answers) == len(lines), (len(answers), len(lines))
    return [None if a == "ERR" else b"" if a == "-" else bytes.fromhex(a) for a in answers]


def reference(function, *args):
    try:
        return function(*args)
    except Exception:  # noqa: BLE001 - any refusal of the reference counts the same
        return None


def mutate(rng, data):
    data = bytearray(data)
    for _ in range(rng.randint(1, 4)):
        kind = rng.randrange(4)
        if kind == 0 and data:
            data[rng.randrange(len(data))] ^= 1 << rng.randrange(8)
        elif kind == 1 and data:
            del data[rng.randrange(len(data)):]
        elif kind == 2:
            data[rng.randint(0, len(data)):0] = rng.randbytes(rng.randint(1, 20))
        elif data:
            a = rng.randrange(len(data))
            del data[a : a + rng.randint(1, 10)]
    return bytes(data)


class Formats(unittest.TestCase):
    def setUp(self):
        self.rng = random.Random(20261229)

    def same(self, lines, expected):
        for line, got, want in zip(lines, ask(lines), expected):
            self.assertEqual(got, want, " ".join(line)[:300])

    def test_aes(self):
        rng, lines, expected = self.rng, [], []
        for n in [0, 1, 15, 16, 17, 31, 32, 4096] + [rng.randrange(600) for _ in range(60)]:
            key, iv, data = rng.randbytes(16), rng.randbytes(16), rng.randbytes(n)
            sealed = miio.encrypt(key, iv, data)
            lines.append(("aes_enc", h(key), h(iv), h(data)))
            expected.append(sealed)
            lines.append(("aes_dec", h(key), h(iv), h(sealed)))
            expected.append(data)
            for bad in (mutate(rng, sealed), rng.randbytes(16), sealed[:-1], b""):
                lines.append(("aes_dec", h(key), h(iv), h(bad)))
                expected.append(reference(miio.decrypt, key, iv, bad))
        self.same(lines, expected)

    def test_miio(self):
        rng, lines, expected = self.rng, [], []
        for n in [0, 1, 16, 200, 1000] + [rng.randrange(300) for _ in range(60)]:
            token, device, stamp = rng.randbytes(16), rng.randbytes(4), rng.randrange(2**32)
            payload = rng.randbytes(n)
            packet = miio.encode(token, device, stamp, payload)
            lines.append(("miio_enc", h(token), h(device), h(str(stamp).encode()), h(payload)))
            expected.append(packet)
            lines.append(("miio_dec", h(token), h(packet)))
            expected.append(payload)
            # Broken in every way, some with the checksum put right again.
            fixed = bytearray(mutate(rng, packet))
            if len(fixed) > 32:
                fixed[2:4] = struct.pack(">H", len(fixed))
                fixed[16:32] = hashlib.md5(bytes(fixed[:16]) + token + bytes(fixed[32:])).digest()
            for bad in (mutate(rng, packet), bytes(fixed), packet[:32], packet[: rng.randrange(40)], miio.HELLO):
                lines.append(("miio_dec", h(token), h(bad)))
                expected.append(reference(miio.decode, token, bad))
        self.same(lines, expected)

    def test_rc4_and_signing(self):
        rng, lines, expected = self.rng, [], []
        for n in [0, 1, 100, 3000] + [rng.randrange(300) for _ in range(30)]:
            key, data = rng.randbytes(rng.choice([1, 16, 32])), rng.randbytes(n)
            lines.append(("rc4", h(key), h(data)))
            expected.append(probe.rc4(key, data))
        texts = ['{"params":{"did":"1","siid":6,"aiid":1,"in":[]}}', "{}", "a b+c&d=e~f%g/h", "ñandú ☂"]
        for n in range(24):
            ssecurity = base64.b64encode(rng.randbytes(16)).decode()
            nonce = base64.b64encode(rng.randbytes(12)).decode()
            payload = texts[n % len(texts)]
            path = rng.choice(["/miotspec/action", "/home/device_list"])
            key = probe.signed_nonce(ssecurity, nonce)
            lines.append(("nonce", h(ssecurity.encode()), h(nonce.encode())))
            expected.append(key.encode())
            fields = {"data": payload}
            fields["rc4_hash__"] = probe.signature(path, key, fields)
            fields = {k: base64.b64encode(probe.rc4(base64.b64decode(key), v.encode())).decode() for k, v in fields.items()}
            fields.update(signature=probe.signature(path, key, fields), ssecurity=ssecurity, _nonce=nonce)
            lines.append(("body", h(path.encode()), h(payload.encode()), h(ssecurity.encode()), h(nonce.encode())))
            expected.append(urllib.parse.urlencode(fields).encode())
            answer = json.dumps({"code": 0, "n": n}).encode()
            sealed = base64.b64encode(probe.rc4(base64.b64decode(key), answer))
            lines.append(("open", h(key.encode()), h(sealed)))
            expected.append(answer)
            lines.append(("open", h(key.encode()), h(b"  " + answer)))
            expected.append(b"  " + answer)
        for bad in (b"", b"!!!", b"A", rng.randbytes(50)):
            lines.append(("open", h(b"not base64 ?"), h(bad)))
            expected.append(None)
        self.same(lines, expected)

    def test_map_envelope(self):
        rng, lines, expected = self.rng, [], []
        for model, did in [(probe.MODEL, "123456789"), ("xiaomi.vacuum.ov42gl", "-1"), ("aaaaaaaaaaaaaaaaaaaa", "7")]:
            lines.append(("mapkey", h(model.encode()), h(did.encode())))
            expected.append(probe.map_key(model, did))
        model, did = probe.MODEL, fake_cloud.DID
        good = fake_cloud.map_blob(fake_cloud.map_json())
        plain = json.dumps(fake_cloud.map_json()).encode()

        def envelope(data, version=2):
            return json.dumps({"version": version, "data": base64.b64encode(data).decode()}).encode()

        key = probe.map_key(model, did)
        blobs = [good, b"", b"{}", b"[1]", b"null", envelope(b"x" * 15), envelope(b"x" * 32), envelope(good, 3),
                 envelope(miio.encrypt(key, probe.MAP_IV, b"not zlib")),
                 envelope(miio.encrypt(key, probe.MAP_IV, zlib.compress(plain)[:-20])),
                 b'{"version":2,"data":7}', b'{"version":2,"data":"@@@"}', b"[" * 100000]
        blobs += [mutate(rng, good) for _ in range(80)]
        answers = ask([("openmap", h(b), h(model.encode()), h(did.encode())) for b in blobs])
        self.assertEqual(json.loads(answers[0]), fake_cloud.map_json())
        for blob, got in zip(blobs, answers):
            want = reference(probe.decode_map, blob, model, did)
            if got is not None:
                # Never accepts what the reference refuses.
                self.assertIsNotNone(want, blob[:100])
                self.assertEqual(json.loads(got), want)

    def test_map_building(self):
        rng = self.rng
        source = fake_cloud.map_json()
        built = json.loads(ask([("buildmap", h(json.dumps(source).encode()))])[0])
        width, height, cells = fake_cloud.demo_grid()
        want = bytes(0 if v == 0 else 254 if v < 3 else v if v < 64 else 255 for v in cells)
        self.assertEqual(zlib.decompress(base64.b64decode(built["cells"])), want)
        self.assertEqual((built["width"], built["height"], built["originX"]), (width, height, -500))
        self.assertEqual([(r["id"], r["name"]) for r in built["rooms"]], [(3, "Kitchen"), (4, "Room 4")])
        self.assertEqual(built["dock"], {"x": -400, "y": -200})
        self.assertEqual(built["robot"], {"x": 10, "y": 20})
        self.assertEqual(built["path"], [[1, 2], [3, 4]])
        # Hostile values and broken texts: an answer or a refusal, never a crash.
        odd = [None, 0, -1, 1e308, "x", [], {}, [None], 2**63, 4097, True, "eJw="]
        lines = []
        for _ in range(300):
            bad = dict(source)
            for name in rng.sample(sorted(bad), rng.randint(1, 3)):
                bad[name] = rng.choice(odd)
            lines.append(("buildmap", h(json.dumps(bad).encode())))
        lines += [("buildmap", h(mutate(rng, json.dumps(source).encode()))) for _ in range(200)]
        bomb = dict(source, width=2, height=2, map_data=base64.b64encode(zlib.compress(bytes(10**6))).decode())
        lines.append(("buildmap", h(json.dumps(bomb).encode())))
        self.assertIsNone(ask(lines)[-1])

    def test_parsers_survive_noise(self):
        rng, lines = self.rng, []
        seeds = [b"GET /v1/state?after=1&wait=2 HTTP/1.1\r\nAuthorization: Bearer x\r\n\r\n",
                 b"POST /v1/do HTTP/1.1\r\nContent-Length: 3\r\n\r\nabc",
                 b"HTTP/1.1 200 OK\r\nSet-Cookie: serviceToken=a; b\r\nX:\r\n\r\nbody",
                 b'{"id":"11111111-1111-1111-1111-111111111111","action":"clean_rooms","rooms":[1],"times":1}']
        for op in ("http", "response", "order"):
            lines += [(op, h(mutate(rng, rng.choice(seeds)))) for _ in range(300)]
            lines += [(op, h(rng.randbytes(rng.randrange(200)))) for _ in range(50)]
        subprocess.run([TOOL], input="".join(" ".join(x) + "\n" for x in lines), capture_output=True, text=True,
                       timeout=50, check=True)


if __name__ == "__main__":
    unittest.main()
