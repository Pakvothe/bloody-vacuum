"""Run: python3 -m unittest discover -s tests -v   (standard library only, no network but loopback)."""
import base64
import contextlib
import hashlib
import io
import json
import os
import re
import shutil
import socket
import stat
import struct
import subprocess
import sys
import tempfile
import unittest
import urllib.parse
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))

import fake_robot  # noqa: E402
import miio  # noqa: E402
import probe  # noqa: E402

H = bytes.fromhex
SP800_KEY = H("2b7e151628aed2a6abf7158809cf4f3c")
SP800_IV = H("000102030405060708090a0b0c0d0e0f")
SP800_PLAIN = H("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51"
                "30c81c46a35ce411e5fbc1191a0a52eff69f2445df4f9b17ad2b417be66c3710")
SP800_CIPHER = H("7649abac8119b246cee98e9b12e9197d5086cb9b507219ee95db113a917678b2"
                 "73bed6b8e3c1743b7116e69e222295163ff1caa1681fac09120eca307586e1a7")
TOKEN = fake_robot.TOKEN


class Crypto(unittest.TestCase):
    def test_fips_197_appendix_c1(self):
        key, plain = H("000102030405060708090a0b0c0d0e0f"), H("00112233445566778899aabbccddeeff")
        cipher = H("69c4e0d86a7b0430d8cdb78070b4c55a")
        self.assertEqual(miio.cbc_encrypt_raw(key, bytes(16), plain), cipher)
        self.assertEqual(miio.cbc_decrypt_raw(key, bytes(16), cipher), plain)

    def test_sp800_38a_cbc_aes128(self):
        self.assertEqual(miio.cbc_encrypt_raw(SP800_KEY, SP800_IV, SP800_PLAIN), SP800_CIPHER)
        self.assertEqual(miio.cbc_decrypt_raw(SP800_KEY, SP800_IV, SP800_CIPHER), SP800_PLAIN)

    def test_padding(self):
        for size in (0, 1, 15, 16, 17, 1000):
            data = bytes(range(256))[:size] if size <= 256 else os.urandom(size)
            sealed = miio.encrypt(SP800_KEY, SP800_IV, data)
            self.assertEqual(len(sealed), 16 * (size // 16 + 1))
            self.assertEqual(miio.decrypt(SP800_KEY, SP800_IV, sealed), data)

    def test_rc4_rfc_6229(self):
        # RFC 6229, key 0x0102030405, key stream at offset 1024.
        self.assertEqual(probe.rc4(H("0102030405"), bytes(16)), H("30abbcc7c20b01609f23ee2d5f6bb7df"))


class Packets(unittest.TestCase):
    def test_hello_as_published(self):
        # OpenMiHome/mihome-binary-protocol: 21310020 followed by 28 bytes of ff.
        self.assertEqual(miio.HELLO.hex(), "21310020" + "ff" * 28)

    def test_header_key_and_checksum(self):
        payload = b'{"id":1,"method":"miIO.info","params":[]}\x00'
        packet = miio.encode(TOKEN, H("01020304"), 0x0A0B0C0D, payload)
        self.assertEqual(packet[:2], b"\x21\x31")
        self.assertEqual(struct.unpack(">H", packet[2:4])[0], len(packet))
        self.assertEqual(packet[4:16], H("00000000" "01020304" "0a0b0c0d"))
        self.assertEqual(packet[16:32], hashlib.md5(packet[:16] + TOKEN + packet[32:]).digest())
        key = hashlib.md5(TOKEN).digest()
        iv = hashlib.md5(key + TOKEN).digest()
        self.assertEqual(miio.decrypt(key, iv, packet[32:]), payload)
        self.assertEqual(miio.decode(TOKEN, packet), payload)

    def test_damaged_or_foreign_packets_are_refused(self):
        packet = miio.encode(TOKEN, H("01020304"), 1, b"x")
        for bad in (packet[:-1], packet[:-1] + bytes([packet[-1] ^ 1]), miio.HELLO):
            with self.assertRaises(ValueError):
                miio.decode(TOKEN, bad)
        with self.assertRaises(ValueError):
            miio.decode(bytes(16), packet)

    @unittest.skipUnless(shutil.which("openssl"), "openssl not installed")
    def test_body_matches_openssl(self):
        payload = os.urandom(300)
        key, iv = miio.token_key_iv(TOKEN)  # a public test token, so it may go on a command line
        reference = subprocess.run(["openssl", "enc", "-aes-128-cbc", "-K", key.hex(), "-iv", iv.hex()],
                                   input=payload, capture_output=True, check=True).stdout
        self.assertEqual(miio.encode(TOKEN, bytes(4), 0, payload)[32:], reference)


    @unittest.skipUnless(shutil.which("openssl"), "openssl not installed")
    def test_map_key_matches_openssl(self):
        # MD5(AES-CBC(key = last 16 characters of the model, those characters + did)).
        short, did = probe.MODEL[-16:], "123456789"
        self.assertEqual(short, "mi.vacuum.ov42gl")
        reference = subprocess.run(
            ["openssl", "enc", "-aes-128-cbc", "-K", short.encode().hex(), "-iv", probe.MAP_IV.hex()],
            input=(short + did).encode(), capture_output=True, check=True).stdout
        self.assertEqual(probe.map_key(probe.MODEL, did), hashlib.md5(reference).digest())


class ReadOnly(unittest.TestCase):
    def test_robot_send_refuses_everything_else(self):
        with fake_robot.Server() as server:
            for method in ("set_properties", "action", "miIO.restore", "miIO.config_router"):
                with self.assertRaises(probe.ProbeError):
                    probe.robot_request(server.address, TOKEN, method, [])
            with self.assertRaises(probe.ProbeError):
                probe.robot_request(server.address, TOKEN, "get_properties",
                                    [{"did": "x", "siid": 2, "piid": 2, "value": 1}])
            self.assertEqual(server.methods, [])

    def test_cloud_refuses_other_calls_and_hosts(self):
        cloud = probe.Cloud.__new__(probe.Cloud)
        for path in ("/miotspec/action", "/miotspec/prop/set", "/home/rpc/123"):
            with self.assertRaises(probe.ProbeError):
                cloud.call("us", path, {})
        for url in ("http://account.xiaomi.com/x", "https://xiaomi.com.evil.example/x", "https://evilmi.com/x"):
            with self.assertRaises(probe.ProbeError):
                probe.check_url(url)

    def test_the_probe_source_has_no_write_method(self):
        with open(probe.__file__, encoding="utf-8") as handle:
            source = handle.read()
        for forbidden in ("set_properties", '"action"', "'action'", "/miotspec", "fake_robot"):
            self.assertNotIn(forbidden, source)
        self.assertEqual(probe.ROBOT_METHODS, ("miIO.info", "get_properties"))
        self.assertEqual(source.count(".sendto("), 1)

    def test_robot_address_must_be_local(self):
        for bad in ("8.8.8.8", "0.0.0.0", "robot.local", ""):
            with self.assertRaises(probe.ProbeError):
                probe.robot_address(bad)


class FakeRobot(unittest.TestCase):
    def test_cleaning_and_docking_keep_state(self):
        now = [0.0]
        robot = fake_robot.Robot(clock=lambda: now[0])
        status = lambda: robot.get(2, 2)["value"]  # noqa: E731
        self.assertEqual(status(), fake_robot.CHARGING)
        for action, expected in (((2, 1), 4), ((2, 7), 5), ((2, 8), 4), ((2, 3), 6)):
            self.assertEqual(robot.action(*action, []), 0)
            self.assertEqual(status(), expected)
        now[0] += fake_robot.DOCK_SECONDS + 1
        self.assertEqual(status(), fake_robot.CHARGING)
        self.assertEqual(robot.action(2, 16, ["3,4"]), 0)
        self.assertEqual(robot.get(2, 5)["value"], 3)
        self.assertEqual(robot.action(9, 9, []), -4004)
        self.assertEqual(robot.set(2, 9, 4)["code"], 0)
        self.assertNotEqual(robot.set(2, 9, 9)["code"], 0)
        self.assertNotEqual(robot.set(2, 2, 1)["code"], 0)

    def test_over_udp(self):
        def call(server, method, params):
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                sock.settimeout(2)
                sock.sendto(miio.HELLO, server.address)
                hello = sock.recv(100)
                stamp = struct.unpack(">I", hello[12:16])[0] + 1
                payload = json.dumps({"id": 7, "method": method, "params": params}).encode()
                sock.sendto(miio.encode(TOKEN, hello[8:12], stamp, payload), server.address)
                return json.loads(miio.decode(TOKEN, sock.recv(65535)).rstrip(b"\x00"))["result"]

        with fake_robot.Server() as server:
            self.assertEqual(call(server, "action", {"siid": 2, "aiid": 1, "in": []})["code"], 0)
            self.assertEqual(call(server, "get_properties", [{"did": "s", "siid": 2, "piid": 2}])[0]["value"], 4)


def picture(modules, scale=8, margin=30):
    """A 1-bit grey PNG of a module grid, for the terminal QR test."""
    size = len(modules) * scale + 2 * margin
    lines = b""
    for y in range(size):
        bits = ""
        for x in range(size):
            i, j = (x - margin) // scale, (y - margin) // scale
            inside = 0 <= i < len(modules) and 0 <= j < len(modules)
            bits += "0" if inside and modules[j][i] else "1"
        bits += "0" * (-len(bits) % 8)
        lines += b"\x00" + bytes(int(bits[n : n + 8], 2) for n in range(0, len(bits), 8))
    chunk = lambda kind, body: struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))  # noqa: E731
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 1, 0, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(lines)) + chunk(b"IEND", b""))


# A 25x25 grid with the three finder patterns and some noise.
def sample_modules():
    grid = [[(x * 7 + y * 3) % 5 == 0 for x in range(25)] for y in range(25)]
    for ox, oy in ((0, 0), (18, 0), (0, 18)):
        for y in range(-1, 8):
            for x in range(-1, 8):
                if 0 <= ox + x < 25 and 0 <= oy + y < 25:
                    ring = max(abs(x - 3), abs(y - 3))
                    grid[oy + y][ox + x] = ring in (0, 1, 3)
    return grid


UID, DID = "1111111111", str(fake_robot.DEVICE_ID)
SECRETS = {"ssecurity": base64.b64encode(b"test-ssecurity!!").decode(), "passToken": "PASS-secret-value",
           "serviceToken": "SERVICE-secret-value", "token": TOKEN.hex()}


class FakeCloud:
    """Stands in for probe.transport: Xiaomi's account, API and file servers."""

    def __init__(self):
        self.paths, self.polls = [], 0
        cells = bytes([0, 1, 3, 4] * 25)
        self.map = {"map_id": 1, "width": 10, "height": 10, "resolution": 50,
                    "map_data": base64.b64encode(zlib.compress(cells)).decode(),
                    "map_room_info": [{"grid_id": 3, "room_id": 3}]}
        sealed = miio.encrypt(probe.map_key(probe.MODEL, DID), probe.MAP_IV,
                              zlib.compress(json.dumps(self.map).encode()))
        self.blob = json.dumps({"version": 2, "data": base64.b64encode(sealed).decode()}).encode()

    def __call__(self, method, url, headers, body, timeout):
        parts = urllib.parse.urlsplit(url)
        host, path = parts.hostname, parts.path
        ok = lambda data, extra=(): (200, list(extra), data)  # noqa: E731
        start = lambda value: ok(b"&&&START&&&" + json.dumps(value).encode())  # noqa: E731
        if path == "/pass/serviceLogin":
            return start({"qs": "q", "_sign": "s", "callback": "https://sts.api.io.mi.com/sts", "location": ""})
        if path == "/longPolling/loginUrl":
            return start({"qr": "https://account.xiaomi.com/qr.png", "lp": "https://c3.account.xiaomi.com/lp",
                          "timeout": 30})
        if path == "/qr.png":
            return ok(picture(sample_modules()))
        if path == "/lp":
            self.polls += 1
            if self.polls == 1:
                return ok(b'&&&START&&&{"code":700}')
            return start({"code": 0, "userId": int(UID), "ssecurity": SECRETS["ssecurity"],
                          "passToken": SECRETS["passToken"], "location": "https://sts.api.io.mi.com/sts"})
        if path == "/sts":
            return 302, [("Set-Cookie", f"serviceToken={SECRETS['serviceToken']}; Path=/"),
                         ("Location", "https://sts.api.io.mi.com/done")], b""
        if path == "/done":
            return ok(b"ok")
        if host == "files.mi-fds.com":
            assert "Cookie" not in headers, "the session went to the file server"
            return ok(self.blob) if path == "/map" else (404, [], b"")
        return self.api(host, path.removeprefix("/app"), headers, body)

    def api(self, host, path, headers, body):
        assert host.endswith("api.io.mi.com"), host
        fields = dict(urllib.parse.parse_qsl(body.decode()))
        key = probe.signed_nonce(SECRETS["ssecurity"], fields["_nonce"])
        sent = {k: fields[k] for k in ("data", "rc4_hash__")}
        assert fields["signature"] == probe.signature(path, key, sent)
        plain = {k: probe.rc4(base64.b64decode(key), base64.b64decode(v)).decode() for k, v in sent.items()}
        assert plain["rc4_hash__"] == probe.signature(path, key, {"data": plain["data"]})
        data = json.loads(plain["data"])
        region = host.split(".")[0] if host != "api.io.mi.com" else "cn"
        self.paths.append(path)
        result = {}
        device = {"did": DID, "model": probe.MODEL, "name": "Robot", "isOnline": True,
                  "localip": "127.0.0.1", "token": SECRETS["token"], "uid": int(UID)}
        if path == "/home/device_list":
            result = {"list": [device] if region == "us" else []}
        elif path == "/v2/homeroom/gethome":
            result = {"homelist": [], "share_home_list": []}
        elif path == "/user/get_user_device_data":
            result = []
        elif path.startswith("/v2/home/get_interim_file_url"):
            name = "map" if data["obj_name"].endswith("/2") else "gone"
            result = {"url": f"https://files.mi-fds.com/{name}?sig=x"}
        answer = json.dumps({"code": 0, "result": result}).encode()
        return 200, [], base64.b64encode(probe.rc4(base64.b64decode(key), answer))


class EndToEnd(unittest.TestCase):
    def setUp(self):
        self.real_transport = probe.transport
        self.cloud = probe.transport = FakeCloud()
        self.folder = tempfile.mkdtemp()
        self.private = os.path.join(self.folder, "private")

    def tearDown(self):
        probe.transport = self.real_transport
        shutil.rmtree(self.folder)

    def run_probe(self, *arguments):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = probe.main([*arguments, "--private", self.private, "--poll-pause", "0"])
        text = out.getvalue()
        for name, secret in SECRETS.items():
            self.assertNotIn(secret[:10], text, f"{name} was printed")
        self.assertEqual(code, 0, text)
        return text

    def test_login_find_read_map(self):
        text = self.run_probe("login")
        self.assertIn("▀", text)
        self.assertFalse(os.path.exists(os.path.join(self.private, "qr.png")))
        self.assertIn(probe.MODEL, self.run_probe("find"))
        with fake_robot.Server() as server:
            port = str(server.address[1])
            text = self.run_probe("read", "--port", port)
            self.assertIn("2 (Charging)", text)
            self.assertIn("battery.battery-level", text)
            self.assertNotIn(f"{UID}/", text)
            total = int(re.search(r"(\d+) of (\d+) properties", text)[1])
            self.assertGreater(total, 100)
            text = self.run_probe("map", "--port", port)
            self.assertIn("DECODED", text)
            self.assertEqual(set(server.methods), {"miIO.info", "get_properties"})
        self.assertEqual(stat.S_IMODE(os.stat(self.private).st_mode), 0o700)
        names = os.listdir(self.private)
        self.assertLessEqual({"session.json", "devices.json", "read.json", "map.json", "map.png"}, set(names))
        for name in names:
            self.assertEqual(stat.S_IMODE(os.stat(os.path.join(self.private, name)).st_mode), 0o600, name)
        with open(os.path.join(self.private, "map.json"), "rb") as handle:
            self.assertEqual(json.load(handle), self.cloud.map)
        self.assertLessEqual(set(self.cloud.paths), set(probe.CLOUD_PATHS))

    def test_expired_session_is_renewed_without_a_qr(self):
        self.run_probe("login")
        refuse = [True]

        def expiring(method, url, headers, body, timeout):
            if "api.io.mi.com/app" in url and refuse:
                refuse.pop()
                return 401, [], b""
            if "/pass/serviceLogin" in url and "passToken" in headers.get("Cookie", ""):
                return 200, [], b"&&&START&&&" + json.dumps(
                    {"ssecurity": SECRETS["ssecurity"], "location": "https://sts.api.io.mi.com/sts"}).encode()
            if "/sts" in url:
                assert "passToken" not in headers.get("Cookie", "")
            return self.cloud(method, url, headers, body, timeout)

        probe.transport = expiring
        self.run_probe("find", "--region", "us")
        self.assertEqual(refuse, [])

    def test_qr_picture_round_trip(self):
        self.assertEqual(probe.qr_modules(picture(sample_modules())), sample_modules())

    def test_wrong_token_fails_cleanly(self):
        with fake_robot.Server(token=bytes(16)) as server:
            probe.write_private(self.private, "devices.json", [{
                "did": DID, "model": probe.MODEL, "name": "Robot", "online": True, "ip": "127.0.0.1",
                "token": TOKEN.hex(), "region": "us"}])
            out = io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
                code = probe.main(["read", "--private", self.private, "--port", str(server.address[1]),
                                   "--timeout", "0.05"])
        self.assertEqual(code, 1)
        self.assertIn("no reply from the robot", out.getvalue())


if __name__ == "__main__":
    unittest.main()
