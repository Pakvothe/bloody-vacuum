"""A pretend Xiaomi cloud on 127.0.0.1 that drives the robot of tools/fake_robot.py, so that an
order shows up in the local reads. Requests are checked and answered with tools/probe.py's crypto."""
import base64
import json
import os
import secrets
import sys
import threading
import time
import urllib.parse
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "tools"))
import fake_robot  # noqa: E402
import miio  # noqa: E402
import probe  # noqa: E402

DID = str(fake_robot.DEVICE_ID)
MODEL = probe.MODEL


def demo_grid():
    width, height = 20, 10
    cells = bytearray(width * height)
    for y in range(1, 9):
        for x in range(1, 19):
            cells[y * width + x] = 255 if x in (10,) else (3 if x < 10 else 4)
    cells[width + 1] = 1
    return width, height, bytes(cells)


def map_json(position=10):
    width, height, cells = demo_grid()
    return {"width": width, "height": height, "resolution": 50, "origin_x": -500, "origin_y": -250,
            "map_data": base64.b64encode(zlib.compress(cells)).decode(),
            "map_room_info": [{"grid_id": 3, "room_id": 3, "color": 1}, {"grid_id": 4, "room_id": 4, "color": 2}],
            "room_attrs": [{"id": 3, "name": "Kitchen"}], "have_pile": True, "pile_x": -400, "pile_y": -200,
            "position": {"x": position, "y": 20, "yaw": 0},
            "paths": {"points": json.dumps([{"x": 1, "y": 2}, {"x": 0, "y": 0}, {"x": 3, "y": 4}])}}


def map_blob(data):
    plain = zlib.compress(json.dumps(data).encode())
    sealed = miio.encrypt(probe.map_key(MODEL, DID), probe.MAP_IV, plain)
    return json.dumps({"version": 2, "data": base64.b64encode(sealed).decode()}).encode()


class Cloud:
    def __init__(self, robot):
        self.robot = robot
        self.ssecurity = base64.b64encode(secrets.token_bytes(16)).decode()
        self.service_token = "service-" + secrets.token_hex(16)
        self.pass_token = "pass-" + secrets.token_hex(16)
        self.calls = []  # (path, params) of every accepted API call
        self.problems = []
        self.account = []  # paths asked without API credentials
        # One entry is used up by each order call: ok, drop_after, drop_before, slow_after, slow_before,
        # http500, unauthorized, refuse, garbage
        self.faults = []
        self.slow = 3.0
        self.position, self.objects = 10, []
        self.hold = None  # an Event: order calls wait for it before doing anything
        cloud = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, status, body=b"", headers=()):
                self.send_response(status)
                for name, value in headers:
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_GET(self):
                cloud.get(self)

            def do_POST(self):
                cloud.post(self)

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.server.handle_error = lambda *args: None
        self.base = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()

    def close(self):
        if self.hold:
            self.hold.set()
        self.server.shutdown()
        self.server.server_close()

    def session(self):
        return {"userId": "1111111111", "ssecurity": self.ssecurity, "serviceToken": self.service_token,
                "passToken": self.pass_token, "deviceId": "abcdefghijklmnop", "created": 1}

    def get(self, request):
        path = urllib.parse.urlsplit(request.path).path
        cookie = request.headers.get("Cookie", "")
        self.account.append(path)
        if path == "/pass/serviceLogin":
            if f"passToken={self.pass_token}" not in cookie:
                return request.reply(200, b"&&&START&&&{\"code\":70016}")
            self.ssecurity = base64.b64encode(secrets.token_bytes(16)).decode()
            answer = {"ssecurity": self.ssecurity, "location": self.base + "/sts?auth=1"}
            return request.reply(200, b"&&&START&&&" + json.dumps(answer).encode())
        if "passToken" in cookie or "serviceToken" in cookie:
            self.problems.append("credentials sent to " + path)
        if path == "/sts":
            self.service_token = "service-" + secrets.token_hex(16)
            return request.reply(200, b"ok", [("Set-Cookie", f"serviceToken={self.service_token}; Path=/")])
        if path == "/file/map":
            return request.reply(200, map_blob(map_json(self.position)))
        return request.reply(404)

    def asks(self, fields):
        """Whether it only asks for a plan's steps: that comes at any time and must not take an order's fault."""
        try:
            key = probe.signed_nonce(self.ssecurity, fields["_nonce"])
            p = json.loads(probe.rc4(base64.b64decode(key), base64.b64decode(fields["data"])))["params"]
            return isinstance(p, dict) and (p["siid"], p["aiid"]) == (20, 2)
        except (ValueError, KeyError):
            return False

    def post(self, request):
        region, _, path = request.path.lstrip("/").partition("/app")
        body = request.rfile.read(int(request.headers["Content-Length"])).decode()
        fields = dict(urllib.parse.parse_qsl(body, strict_parsing=True))
        order = path.startswith("/miotspec/") and not self.asks(fields)
        if order and self.hold:
            self.hold.wait(20)
        fault = self.faults.pop(0) if order and self.faults else "ok"
        cookie = request.headers.get("Cookie", "")
        if fault == "unauthorized" or f"serviceToken={self.service_token};" not in cookie:
            return request.reply(401)
        if "passToken" in cookie:
            self.problems.append("passToken sent to the API")
        key = probe.signed_nonce(self.ssecurity, fields["_nonce"])
        sent = {k: fields[k] for k in ("data", "rc4_hash__")}
        if fields["signature"] != probe.signature(path, key, sent) or fields["ssecurity"] != self.ssecurity:
            self.problems.append("bad signature")
            return request.reply(403)
        plain = {k: probe.rc4(base64.b64decode(key), base64.b64decode(v)).decode() for k, v in sent.items()}
        if plain["rc4_hash__"] != probe.signature(path, key, {"data": plain["data"]}):
            self.problems.append("bad rc4_hash__")
            return request.reply(403)
        params = json.loads(plain["data"])

        def answer(value):
            data = json.dumps(value).encode()
            request.reply(200, base64.b64encode(probe.rc4(base64.b64decode(key), data)))

        def drop():
            request.close_connection = True

        if fault == "drop_before":
            return drop()
        if fault == "slow_before":
            time.sleep(self.slow)
            return drop()
        if fault == "http500":
            return request.reply(500)
        if fault == "garbage":
            return request.reply(200, b"\x00\xffnot base64")
        if fault == "refuse":
            return answer({"code": 0, "result": {"code": -4004}})
        self.calls.append((path, params))
        result = self.run(path, params)
        if fault == "drop_after":
            return drop()
        if fault == "slow_after":
            time.sleep(self.slow)
        return answer(result)

    def run(self, path, params):
        if path == "/miotspec/action":
            p = params["params"]
            if any(isinstance(x, dict) for x in p["in"]):  # the local form: the real one never answers it
                return {"code": 0, "result": {"code": -704083036}}
            result = {"code": self.robot.action(p["siid"], p["aiid"], p["in"])}
            out = self.robot.out(p["siid"], p["aiid"], p["in"])
            return {"code": 0, "result": result if out is None else dict(result, out=out)}
        if path == "/miotspec/prop/set":
            results = []
            for p in params["params"]:
                if (p["siid"], p["piid"]) == (2, 19):  # what the real one answers
                    results.append({"siid": 2, "piid": 19, "code": -704030023})
                else:
                    results.append(self.robot.set(p["siid"], p["piid"], p["value"]))
            return {"code": 0, "result": results}
        if path == "/v2/home/get_interim_file_url_pro":
            return {"code": -8, "message": "invalid config for fds"}
        if path == "/v2/home/get_interim_file_url":
            self.objects.append(params["obj_name"])
            return {"code": 0, "result": {"url": self.base + "/file/map"}}
        return {"code": -1}

    def orders(self):
        """What was told to the robot, without the questions about its plans."""
        def asks(call):
            p = call[1]["params"]
            return isinstance(p, dict) and (p["siid"], p["aiid"]) == (20, 2)
        return [c for c in self.calls if c[0].startswith("/miotspec/") and not asks(c)]
