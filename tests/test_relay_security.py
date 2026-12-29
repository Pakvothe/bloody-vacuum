"""What must not get in, out, or stuck."""
import glob
import json
import os
import shutil
import socket
import ssl
import stat
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import RELAY, Stack, free_port, until  # noqa: E402
import fake_robot  # noqa: E402


class Security(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.s = Stack()
        cls.s.ready()

    @classmethod
    def tearDownClass(cls):
        cls.s.close()

    def tearDown(self):
        self.assertIsNone(self.s.process.poll(), self.s.logs())
        self.assertEqual(self.s.cloud.problems, [])

    def raw(self, data, wait=15):
        with socket.create_connection(("127.0.0.1", self.s.port), 5) as c:
            c.settimeout(wait)
            c.sendall(data)
            answer = b""
            try:
                while True:
                    part = c.recv(65536)
                    if not part:
                        return answer
                    answer += part
            except ConnectionError:
                return answer

    def status(self, data):
        return int(self.raw(data).split(b" ")[1])

    def test_bad_requests(self):
        auth = b"Authorization: Bearer " + self.s.secret.encode() + b"\r\n"
        for request, want in [
            (b"GET /v1/state HTTP/1.1\r\nX: " + b"a" * 9000 + b"\r\n\r\n", 431),
            (b"POST /v1/do HTTP/1.1\r\n" + auth + b"Content-Length: 16385\r\n\r\n", 413),
            (b"POST /v1/do HTTP/1.1\r\n" + auth + b"Content-Length: -1\r\n\r\n", 400),
            (b"POST /v1/do HTTP/1.1\r\n" + auth + b"Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n", 400),
            (b"POST /v1/do HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\nab", 400),
            (b"\x16\x03\x01garbage\r\n\r\n", 400),
            (b"GET\r\n\r\n", 400),
            (b"GET /v1/state?wait=x HTTP/1.1\r\n" + auth + b"\r\n", 400),
            (b"GET /v1/state?after=99999999999999999999 HTTP/1.1\r\n" + auth + b"\r\n", 400),
            (b"GET /etc/passwd HTTP/1.1\r\n" + auth + b"\r\n", 404),
            (b"PUT /v1/do HTTP/1.1\r\n" + auth + b"\r\n", 405),
        ]:
            self.assertEqual(self.status(request), want, request[:80])

    def test_bad_orders(self):
        before = len(self.s.cloud.orders())
        uid = str(uuid.uuid4())
        bad = ["", "[]", "{", "[" * 16000, {"action": "locate"}, {"id": "1", "action": "locate"},
               {"id": uid, "action": "reboot"}, {"id": uid, "action": "locate", "extra": 1},
               {"id": uid, "action": "clean_rooms"}, {"id": uid, "action": "clean_rooms", "rooms": []},
               {"id": uid, "action": "clean_rooms", "rooms": [99]}, {"id": uid, "action": "clean_rooms", "rooms": ["3"]},
               {"id": uid, "action": "clean_rooms", "rooms": [3], "suction": 9},
               {"id": uid, "action": "clean_rooms", "rooms": [3], "times": 1.5},
               {"id": uid, "action": "run_plan", "plan": 7}, {"id": uid, "action": "set", "name": "token", "value": 1},
               {"id": uid, "action": "set", "name": "volume", "value": 101},
               {"id": uid, "action": "set", "name": "volume", "value": True},
               {"id": uid, "action": "schedule_on", "schedule": 5, "on": True},
               '{"id":"%s","action":"locate","action":"start"}' % uid]
        for body in bad:
            status, _, _ = self.s.request("POST", "/v1/do", body)
            self.assertEqual(status, 400, str(body)[:100])
        self.assertEqual(len(self.s.cloud.orders()), before)

    def test_slow_clients_do_not_block(self):
        slow = [socket.create_connection(("127.0.0.1", self.s.port), 5) for _ in range(40)]
        for c in slow:
            c.sendall(b"GET /v1/state HTTP/1.1\r\n")
        started = time.monotonic()
        self.s.state()
        self.assertLess(time.monotonic() - started, 1)
        # And they are let go after the request deadline (10 s).
        slow[0].settimeout(13)
        self.assertIn(b" 408 ", slow[0].recv(1000))
        for c in slow:
            c.close()

    def test_secrets_stay_secret(self):
        secrets = [self.s.secret, self.s.cloud.ssecurity, self.s.cloud.service_token, self.s.cloud.pass_token,
                   fake_robot.TOKEN.hex()]
        seen, stop = [], threading.Event()

        def watch():
            while not stop.is_set():
                for path in glob.glob("/proc/[0-9]*/cmdline"):
                    try:
                        with open(path, "rb") as f:
                            line = f.read()
                    except OSError:
                        continue
                    if line.startswith(b"curl\0"):
                        try:
                            with open(path[:-7] + "stat") as f:
                                parent = int(f.read().rsplit(")", 1)[1].split()[1])
                        except OSError:
                            continue
                        if parent == self.s.process.pid:  # not some other curl of this machine
                            seen.append(line)
                time.sleep(0.01)

        watcher = threading.Thread(target=watch)
        watcher.start()
        self.s.cloud.faults.append("slow_after")
        answer = self.s.do("set", name="volume", value=40)
        stop.set()
        watcher.join()
        self.assertEqual(answer, {"result": "done"})
        self.assertTrue(seen, "curl was not seen")
        with open(os.path.join(self.s.dir, "phones.json")) as f:
            stored = f.read()
        for secret in secrets:
            self.assertNotIn(secret, self.s.logs())
            self.assertNotIn(secret, stored)
            for line in seen:
                self.assertNotIn(secret.encode(), line)
        self.assertEqual(set(seen), {b"curl\0-q\0-K\0-\0"})
        body = json.dumps(self.s.state())
        for secret in secrets + [fake_robot.TOKEN.hex(), "123456789"]:
            self.assertNotIn(secret, body)
        for name in os.listdir(self.s.dir):
            if name in ("phones.json", "pairing.json", "orders.json"):
                self.assertEqual(stat.S_IMODE(os.stat(os.path.join(self.s.dir, name)).st_mode), 0o600, name)


class Guessing(unittest.TestCase):
    """Its own stack: the failures here use up the rate limit."""

    def test_auth_and_pairing(self):
        s = Stack()
        try:
            code = s.code()
            link_code = s.code()
            for headers in ({}, {"Authorization": "Bearer " + "0" * 64}, {"Authorization": s.secret}):
                status, _, _ = s.request("GET", "/v1/state", auth=False, headers=headers)
                self.assertEqual(status, 401)
            ok = s.request("POST", "/v1/pair", {"code": code, "name": "two"}, auth=False)
            self.assertEqual(ok[0], 200)
            again = s.request("POST", "/v1/pair", {"code": code, "name": "three"}, auth=False)
            self.assertEqual(again[:2], (401, {"error": "bad_code"}))
            with open(os.path.join(s.dir, "pairing.json")) as f:
                codes = json.load(f)
            for entry in codes:
                entry["expires"] = int(time.time()) - 1
            with open(os.path.join(s.dir, "pairing.json"), "w") as f:
                json.dump(codes, f)
            late = s.request("POST", "/v1/pair", {"code": link_code, "name": "late"}, auth=False)
            self.assertEqual(late[0], 401)
            for _ in range(8):
                s.request("GET", "/v1/state", secret="1" * 64)
            self.assertEqual(s.request("GET", "/v1/state", secret="1" * 64)[0], 429)
            self.assertEqual(s.request("POST", "/v1/pair", {"code": "0" * 32, "name": "x"}, auth=False)[0], 429)
            # the right code still works too: a stranger cannot stop a pairing
            self.assertEqual(s.request("GET", "/v1/state")[0], 200)  # the right secret still works
            subprocess.run([RELAY, "forget", "phone", "--private", s.dir], check=True, capture_output=True)
            self.assertEqual(s.request("GET", "/v1/state")[0], 429)
            names = subprocess.run([RELAY, "phones", "--private", s.dir], capture_output=True, text=True).stdout
            self.assertEqual(names, "two\n")
        finally:
            s.close()


class Front(unittest.TestCase):
    """Demo mode behind socat, as the phones see it."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.port = free_port()
        self.process = subprocess.Popen([RELAY, "demo", "--private", self.temp.name, "--port", str(self.port),
                                         "--local-port", str(free_port()), "--bind", "127.0.0.1"],
                                        stderr=subprocess.DEVNULL)
        self.context = ssl.create_default_context()
        self.context.check_hostname = False
        self.context.verify_mode = ssl.CERT_NONE
        until(self.listening, what="socat")

    def tearDown(self):
        if self.process.poll() is None:
            self.process.kill()
        self.process.wait()
        self.temp.cleanup()

    def listening(self):
        try:
            socket.create_connection(("127.0.0.1", self.port), 0.2).close()
            return True
        except OSError:
            return False

    def call(self, path, body=None, secret=None):
        headers = {"Authorization": "Bearer " + secret} if secret else {}
        request = urllib.request.Request("https://127.0.0.1:%d%s" % (self.port, path),
                                         json.dumps(body).encode() if body else None, headers)
        with urllib.request.urlopen(request, context=self.context, timeout=30) as answer:
            return json.load(answer)

    def front_running(self):
        return subprocess.run(["pgrep", "-f", "OPENSSL-LISTEN:%d," % self.port], capture_output=True).returncode == 0

    @unittest.skipUnless(shutil.which("qrencode"), "qrencode is not installed")
    def test_pair_draws_the_code(self):
        shown = subprocess.run([RELAY, "pair", "--demo", "--private", self.temp.name, "--host", "127.0.0.1"],
                               capture_output=True, text=True, check=True).stdout
        self.assertGreater(shown.count("█"), 200)
        self.assertNotIn("bloodyvacuum://", shown)

    def test_pin_long_poll_silent_handshakes_and_death(self):
        link = subprocess.run([RELAY, "pair", "--demo", "--private", self.temp.name, "--port", str(self.port), "--host",
                               "127.0.0.1", "--print-link"], capture_output=True, text=True, check=True).stdout.strip()
        parts = dict(p.split("=") for p in link.partition("?")[2].split("&"))
        pem = ssl.get_server_certificate(("127.0.0.1", self.port))
        import hashlib
        self.assertEqual(hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest(), parts["pin"])
        self.assertEqual(stat.S_IMODE(os.stat(os.path.join(self.temp.name, "key.pem")).st_mode), 0o600)
        secret = self.call("/v1/pair", {"code": parts["code"], "name": "p"})["secret"]
        version = self.call("/v1/state", secret=secret)["version"]
        result = []
        poll = threading.Thread(target=lambda: result.append(
            self.call("/v1/state?after=%d&wait=25" % version, secret=secret)))
        poll.start()
        time.sleep(0.3)
        order = self.call("/v1/do", {"id": str(uuid.uuid4()), "action": "start"}, secret=secret)
        self.assertEqual(order, {"result": "done"})
        poll.join(10)
        self.assertEqual(result[0]["activity"], "cleaning")
        # More silent connections than places: the handshake timeout frees them.
        held = [socket.create_connection(("127.0.0.1", self.port), 5) for _ in range(40)]
        self.assertEqual(self.call("/v1/state", secret=secret)["activity"], "cleaning")
        for c in held:
            c.close()
        self.process.kill()
        self.process.wait()
        until(lambda: not self.front_running(), what="socat to die with the relay")


if __name__ == "__main__":
    unittest.main()
