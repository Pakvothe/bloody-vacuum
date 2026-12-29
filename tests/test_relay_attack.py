"""Hostile input from phones, the robot, the cloud and the private folder.

A test marked `expectedFailure` is a known problem that is still open: when it gets fixed the run
reports an unexpected success, and the mark has to be removed."""
import base64
import json
import os
import random
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import RELAY, Stack, free_port, until  # noqa: E402
import fake_cloud  # noqa: E402
import miio  # noqa: E402
import probe  # noqa: E402


def raw(port, data, wait=5):
    with socket.create_connection(("127.0.0.1", port), 5) as c:
        c.settimeout(wait)
        answer = b""
        try:
            c.sendall(data)
            c.shutdown(socket.SHUT_WR)
            while True:
                part = c.recv(65536)
                if not part:
                    break
                answer += part
        except OSError:
            pass
        return answer


def peak_mb(process):
    with open("/proc/%d/status" % process.pid) as f:
        return next(int(line.split()[1]) for line in f if line.startswith("VmHWM")) // 1024


def sealed_map(data):
    """The file the cloud would serve for this map JSON."""
    sealed = miio.encrypt(probe.map_key(fake_cloud.MODEL, fake_cloud.DID), probe.MAP_IV, zlib.compress(data))
    return json.dumps({"version": 2, "data": base64.b64encode(sealed).decode()}).encode()


def answers(status, body, headers=()):
    """A cloud.post that answers every API call the same way."""
    def post(request):
        request.rfile.read(int(request.headers.get("Content-Length", 0)))
        request.reply(status, body, headers)
    return post


class Base(unittest.TestCase):
    def setUp(self):
        self.s = Stack()
        self.s.ready()
        self.addCleanup(self.s.close)

    def alive(self):
        self.assertIsNone(self.s.process.poll(), self.s.logs()[-600:])

    def restart(self):
        self.s.kill()
        self.s.start()


class FromPhones(Base):
    def test_mutated_requests(self):
        auth = b"Authorization: Bearer " + self.s.secret.encode() + b"\r\n"
        body = json.dumps({"id": str(uuid.uuid4()), "action": "locate"}).encode()
        samples = [b"GET /v1/state HTTP/1.1\r\n" + auth + b"\r\n",
                   b"POST /v1/do HTTP/1.1\r\n" + auth + b"Content-Length: %d\r\n\r\n" % len(body) + body,
                   b'POST /v1/pair HTTP/1.1\r\nContent-Length: 2\r\n\r\n{}']
        rng = random.Random(5)
        for _ in range(400):
            data = bytearray(rng.choice(samples))
            for _ in range(rng.randrange(1, 5)):
                at = rng.randrange(len(data))
                data[at:at + rng.randrange(3)] = rng.choice(
                    [b"", b"\0", b"\xff", b"\r\n", b":", b" ", b"?", b"{", b"999999999", bytes([rng.randrange(256)])])
            raw(self.s.port, bytes(data))
        self.alive()
        self.assertEqual(self.s.request("GET", "/v1/health")[0], 200)

    def test_one_code_pairs_once(self):
        code = self.s.code()
        got = []

        def pair(i):
            body = json.dumps({"code": code, "name": "race%d" % i})
            got.append(self.s.request("POST", "/v1/pair", body, auth=False)[0])

        threads = [threading.Thread(target=pair, args=(i,)) for i in range(8)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(got.count(200), 1, got)

    def test_name_that_is_not_utf8_keeps_the_phone_list(self):
        for name in (b'"\xff\xfe"', b'"\xc0\xaf"', b'"a\\u0000"'):
            body = b'{"code":"%s","name":%s}' % (self.s.code().encode(), name)
            answer = raw(self.s.port, b"POST /v1/pair HTTP/1.1\r\nContent-Length: %d\r\n\r\n" % len(body) + body)
            self.assertIn(b" 400 ", answer[:20])
        self.assertEqual(self.s.request("GET", "/v1/state")[0], 200)

    def test_same_id_at_once_is_sent_once(self):
        order = str(uuid.uuid4())
        threads = [self.s.in_thread("locate", order) for _ in range(10)]
        for t, _ in threads:
            t.join(20)
        self.assertEqual(len(self.s.cloud.orders()), 1)

    def test_strangers_cannot_stop_a_pairing(self):
        code = self.s.code()
        for _ in range(10):
            raw(self.s.port, b"GET /v1/state HTTP/1.1\r\n\r\n")
        status = self.s.request("POST", "/v1/pair", {"code": code, "name": "new"}, auth=False)[0]
        self.assertEqual(status, 200)


class FromRobot(Base):
    def read_again_with(self, values):
        self.s.kill()
        self.s.robot.values.update(values)
        self.s.start()

    def test_wrong_types(self):
        big = 2 ** 63 - 1
        self.read_again_with({(2, 7): -big, (3, 1): "x", (2, 2): [1], (2, 16): "[" * 5000, (2, 18): '{"mode":1e999}',
                              (2, 19): '{"id":[%d],"on":5,"week":"a","time":[%d]}' % (big, -big), (10, 1): "5",
                              (10, 5): '{"map_array":5}'})
        self.s.ready()
        self.alive()

    def test_largest_area(self):
        self.read_again_with({(2, 6): 2 ** 63 - 1})
        self.s.ready()
        self.alive()


class FromCloud(Base):
    def test_redirect_and_other_hosts_are_not_followed(self):
        with socket.socket() as other:
            other.bind(("127.0.0.1", 0))
            other.listen()
            other.settimeout(0.3)
            url = "http://127.0.0.1:%d/x" % other.getsockname()[1]
            self.s.cloud.post = answers(302, b"", [("Location", url)])
            self.assertEqual(self.s.do("locate")["result"], "unsure")
            self.s.cloud.post = answers(200, json.dumps({"code": 0, "result": {"url": url}}).encode())
            self.s.robot.values[10, 1] = json.dumps({"obj_name": "a/b", "index": 1})
            self.restart()
            self.s.ready()
            self.s.request("GET", "/v1/map")
            with self.assertRaises(socket.timeout):
                other.accept()

    def test_deep_and_endless_answers(self):
        for body in (b'{"code":0,"result":' + b"[" * 200000, b"A" * 12000000, b"[]", b'{"code":0,"result":"x"}'):
            self.s.cloud.post = answers(200, body)
            self.assertEqual(self.s.do("locate")["result"], "unsure")
        self.alive()

    def fetch_map(self, data):
        sealed = sealed_map(data)
        real = fake_cloud.map_blob
        fake_cloud.map_blob = lambda _: sealed
        self.addCleanup(setattr, fake_cloud, "map_blob", real)
        self.s.robot.values[10, 1] = json.dumps({"obj_name": "a/b", "index": 1})
        self.restart()
        self.s.ready()
        connection = __import__("http.client").client.HTTPConnection("127.0.0.1", self.s.port, timeout=30)
        connection.request("GET", "/v1/map", headers={"Authorization": "Bearer " + self.s.secret})
        response = connection.getresponse()
        size = len(response.read())
        connection.close()
        return response.status, size

    def test_map_bomb_fits_the_unit_memory_limit(self):
        self.fetch_map(b"[" + b"0," * 2000000 + b"0]")  # 5 KB on the wire
        self.assertLess(peak_mb(self.s.process), 100)

    def test_long_room_name_is_cut(self):
        data = fake_cloud.map_json()
        data.update(width=61, height=1, map_data=base64.b64encode(zlib.compress(bytes(range(3, 64)))).decode(),
                    map_room_info=[{"grid_id": g, "room_id": 3} for g in range(3, 64)],
                    room_attrs=[{"id": 3, "name": "x" * 200000}])
        self.assertLess(self.fetch_map(json.dumps(data).encode())[1], 1000000)

    def renewal(self, pass_token):
        cloud = self.s.cloud

        def get(request):
            if request.path.startswith("/pass/"):
                answer = {"ssecurity": cloud.ssecurity, "location": cloud.base + "/sts", "passToken": pass_token}
                return request.reply(200, b"&&&START&&&" + json.dumps(answer).encode())
            request.reply(200, b"ok", [("Set-Cookie", "serviceToken=abc; Path=/")])

        cloud.get, cloud.post = get, answers(401, b"")
        self.assertEqual(self.s.do("locate")["result"], "refused")

    def test_token_with_line_break_is_not_saved(self):
        self.renewal('p"\r\nurl = "http://127.0.0.2/')
        with open(os.path.join(self.s.dir, "session.json")) as f:
            self.assertNotIn("\n", json.load(f)["passToken"])

    def test_giant_token_does_not_stop_the_next_start(self):
        self.renewal("p" * 5000000)
        self.restart()


class PrivateFolder(Base):
    def journal(self, content):
        self.s.kill()
        with open(os.path.join(self.s.dir, "orders.json"), "wb") as f:
            f.write(content)

    def test_unreadable_journal_stops_the_start(self):
        for content in (b"", b'[{"id":"a"', b"\xff\0"):
            self.journal(content)
            with self.assertRaises(RuntimeError):
                self.s.start()

    def test_journal_that_is_not_a_list_stops_the_start(self):
        self.journal(b"{}")
        with self.assertRaises(RuntimeError):
            self.s.start()

    def test_read_only_folder_sends_nothing(self):
        os.chmod(self.s.dir, 0o500)
        try:
            self.assertEqual(self.s.do("locate"), {"result": "refused", "reason": "cannot_record"})
        finally:
            os.chmod(self.s.dir, 0o700)
        self.assertEqual(self.s.cloud.orders(), [])

    def test_killed_during_an_order_is_never_resent(self):
        for delay in (0.0, 0.03, 0.12):
            order = str(uuid.uuid4())
            self.s.cloud.faults = ["slow_after"]
            self.s.cloud.slow = 0.3
            before = len(self.s.cloud.orders())
            thread, _ = self.s.in_thread("locate", order)
            time.sleep(delay)
            self.s.kill()
            thread.join(5)
            time.sleep(0.4)
            self.s.start()
            self.s.ready()
            self.s.do("locate", order)
            self.assertLessEqual(len(self.s.cloud.orders()) - before, 1)
            self.s.cloud.faults = []


def udp_port(pid):
    inodes = set()
    for fd in os.listdir("/proc/%d/fd" % pid):
        try:
            link = os.readlink("/proc/%d/fd/%s" % (pid, fd))
        except OSError:
            continue
        if link.startswith("socket:["):
            inodes.add(link[8:-1])
    with open("/proc/net/udp") as f:
        for line in f.readlines()[1:]:
            fields = line.split()
            if fields[9] in inodes:
                return int(fields[1].rpartition(":")[2], 16)
    raise AssertionError("no UDP socket")


def cpu_seconds(pid):
    with open("/proc/%d/stat" % pid) as f:
        fields = f.read().rsplit(") ", 1)[1].split()
    return (int(fields[11]) + int(fields[12])) / os.sysconf("SC_CLK_TCK")


class Demo(unittest.TestCase):
    def test_a_stray_datagram_does_not_spin_the_loop(self):
        with tempfile.TemporaryDirectory() as folder:
            port = free_port()
            process = subprocess.Popen([RELAY, "demo", "--private", folder, "--plain", "--local-port", str(port)],
                                       stderr=subprocess.DEVNULL)
            try:
                def listening():
                    with socket.socket() as c:
                        return c.connect_ex(("127.0.0.1", port)) == 0
                until(listening)
                with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as u:
                    u.sendto(b"x", ("127.0.0.1", udp_port(process.pid)))
                before = cpu_seconds(process.pid)
                time.sleep(0.5)
                self.assertLess(cpu_seconds(process.pid) - before, 0.2)
            finally:
                process.kill()
                process.wait()


if __name__ == "__main__":
    unittest.main()
