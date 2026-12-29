"""Starts the built relay against the fake robot and the fake cloud."""
import http.client
import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
RELAY = os.path.join(ROOT, "out", "relay")
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(ROOT, "tools"))
import fake_cloud  # noqa: E402
import fake_robot  # noqa: E402

ALL = ["start", "pause", "resume", "stop", "dock", "locate", "clean_rooms", "run_plan", "set", "empty_dust",
       "wash_mop", "dry_mop", "stop_station", "schedule_on",
       "plan_save", "plan_delete", "schedule_save", "schedule_delete"]


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def write(folder, name, value):
    with open(os.path.join(folder, name), "w") as f:
        json.dump(value, f)


class Stack:
    """Fake robot + fake cloud + relay in --plain mode."""

    def __init__(self, enabled=ALL, extra=(), pair=True):
        self.temp = tempfile.TemporaryDirectory()
        self.dir = self.temp.name
        self.robot_server = fake_robot.Server()
        self.robot_server.__enter__()
        self.robot = self.robot_server.robot
        self.cloud = fake_cloud.Cloud(self.robot)
        write(self.dir, "session.json", self.cloud.session())
        write(self.dir, "devices.json", [{"did": fake_cloud.DID, "model": fake_cloud.MODEL, "name": "r", "region": "us",
                                          "online": True, "ip": "127.0.0.1", "token": fake_robot.TOKEN.hex()}])
        if enabled is not None:
            write(self.dir, "enabled.json", enabled)
        write(self.dir, "plans.json", [{"id": 1, "name": "Kitchen only", "rooms": [3], "suction": 4}])
        self.port = free_port()
        self.extra = list(extra)
        self.log = open(os.path.join(self.dir, "relay.log"), "w+")
        self.process = None
        self.start()
        self.secret = self.pair("phone") if pair else None

    def start(self):
        args = [RELAY, "serve", "--private", self.dir, "--plain", "--local-port", str(self.port), "--cloud",
                self.cloud.base, "--robot", "%s:%d" % self.robot_server.address, "--cloud-timeout", "2", *self.extra]
        self.process = subprocess.Popen(args, stderr=self.log, stdout=self.log)
        for _ in range(300):
            try:
                # An answer and not only a connection: a helper of a relay just killed may hold its port for an instant.
                with socket.create_connection(("127.0.0.1", self.port), 0.2) as c:
                    c.sendall(b"GET /v1/health HTTP/1.1\r\n\r\n")
                    if c.recv(12):
                        return
            except OSError:
                if self.process.poll() is not None:
                    break
                time.sleep(0.01)
        raise RuntimeError("the relay did not start: " + self.logs())

    def kill(self):
        self.process.kill()
        self.process.wait()

    def close(self):
        if self.process:
            self.process.terminate()
            try:
                self.process.wait(5)
            except subprocess.TimeoutExpired:
                self.kill()
        self.cloud.close()
        self.robot_server.__exit__()
        self.log.close()
        self.temp.cleanup()

    def logs(self):
        with open(os.path.join(self.dir, "relay.log")) as f:
            return f.read()

    def code(self):
        out = subprocess.run([RELAY, "pair", "--private", self.dir, "--host", "127.0.0.1", "--print-link"],
                             capture_output=True, text=True, check=True).stdout
        return out.strip().rpartition("code=")[2]

    def pair(self, name):
        status, body, _ = self.request("POST", "/v1/pair", {"code": self.code(), "name": name}, auth=False)
        assert status == 200, body
        return body["secret"]

    def request(self, method, path, body=None, auth=True, secret=None, headers=None, timeout=20):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)
        headers = dict(headers or {})
        if auth:
            headers["Authorization"] = "Bearer " + (secret or self.secret)
        if isinstance(body, (dict, list)):
            body = json.dumps(body)
        connection.request(method, path, body, headers)
        response = connection.getresponse()
        data = response.read()
        connection.close()
        return response.status, json.loads(data) if data else None, dict(response.headers)

    def state(self, query="", **kw):
        status, body, _ = self.request("GET", "/v1/state" + query, **kw)
        assert status == 200, (status, body)
        return body

    def ready(self):
        """The state once the robot was read."""
        for _ in range(100):
            state = self.state()
            if state["online"]:
                return state
            time.sleep(0.02)
        raise AssertionError("the robot was never read: " + self.logs())

    def do(self, action, order_id=None, secret=None, **args):
        body = {"id": order_id or str(uuid.uuid4()), "action": action, **args}
        status, answer, _ = self.request("POST", "/v1/do", body, secret=secret)
        assert status == 200, (status, answer)
        return answer

    def in_thread(self, *args, **kw):
        result = []

        def run():
            try:
                result.append(self.do(*args, **kw))
            except (OSError, http.client.HTTPException) as error:
                result.append(error)

        thread = threading.Thread(target=run, daemon=True)
        thread.start()
        return thread, result


def until(condition, seconds=10, what="condition"):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if condition():
            return
        time.sleep(0.02)
    raise AssertionError("timed out waiting for " + what)
