#!/usr/bin/env python3
"""A pretend relay for developing the app: the API of the contract over HTTPS, with invented rooms and map.

    python3 tests/fake_relay.py [--host 0.0.0.0] [--port 8788] [--advertise 10.0.2.2] [--can all|locate]

It prints a pairing link (and a QR code if qrencode is installed). Nothing here talks to any robot.
While it runs, POST /__test {"fail": "..."} on it forces trouble: unsure, refused, offline, garbage, huge,
forget, silent, fault, slow, none.
"""
import argparse
import base64
import hashlib
import json
import os
import secrets
import shutil
import ssl
import subprocess
import tempfile
import threading
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

ACTIONS = ["start", "pause", "resume", "stop", "dock", "locate", "clean_rooms", "run_plan", "set", "empty_dust",
           "wash_mop", "dry_mop", "stop_station", "schedule_on", "plan_save", "plan_delete", "schedule_save",
           "schedule_delete"]
# What the robot does not take while it cleans.
STARTS = ("start", "clean_rooms", "run_plan", "empty_dust", "wash_mop", "dry_mop")
MAX_PLANS, MAX_SCHEDULES, MAX_STEPS, MAX_NAME_BYTES = 5, 10, 5, 21
STEP_RANGES = {"mode": (1, 4), "suction": (1, 4), "water": (0, 3), "times": (1, 3), "path": (1, 3)}
ORDER_KEYS = {"clean_rooms": {"rooms", "times", "suction", "water", "mode"}, "run_plan": {"plan"},
              "set": {"name", "value"}, "schedule_on": {"schedule", "on"}, "plan_save": {"plan", "name", "steps"},
              "plan_delete": {"plan"}, "schedule_delete": {"schedule"},
              "schedule_save": {"schedule", "plan", "days", "hour", "minute", "repeat", "on"}}
ROOMS = [(1, "Kitchen", 4, 4, 34, 28), (2, "Living room", 35, 4, 76, 36), (3, "Bedroom", 4, 29, 30, 56),
         (4, "Study", 52, 37, 76, 56)]
W, H, RES, X0, Y0 = 80, 60, 50, -2000, -1500


def world(cx, cy):
    return [X0 + cx * RES + RES // 2, Y0 + cy * RES + RES // 2]


def the_map():
    cells = bytearray(W * H)
    for y in range(4, 57):
        for x in range(4, 77):
            cells[y * W + x] = 254
    for room, _, x0, y0, x1, y1 in ROOMS:
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                cells[y * W + x] = room
    floor = bytes(cells)
    for y in range(1, H - 1):
        for x in range(1, W - 1):
            if not floor[y * W + x] and any(floor[(y + dy) * W + x + dx] for dy in (-1, 0, 1) for dx in (-1, 0, 1)):
                cells[y * W + x] = 255
    rooms = []
    for room, name, x0, y0, x1, y1 in ROOMS:
        x, y = world((x0 + x1) // 2, (y0 + y1) // 2)
        rooms.append({"id": room, "name": name, "x": x, "y": y, "color": room})
    dock = world(33, 40)
    trail = [world(33, 40), world(40, 33), world(40, 8), world(46, 8), world(46, 30), world(52, 30), world(52, 10)]
    return {"width": W, "height": H, "resolution": RES, "originX": X0, "originY": Y0,
            "cells": base64.b64encode(zlib.compress(bytes(cells))).decode(), "rooms": rooms,
            "dock": {"x": dock[0], "y": dock[1]}, "robot": {"x": trail[-1][0], "y": trail[-1][1]}, "path": trail}


def whole(v, low, high):
    return type(v) is int and low <= v <= high


def step(rooms, mode=3, suction=2, water=2, times=1, path=2, dust=True, wash=True):
    return {"rooms": rooms, "mode": mode, "suction": suction, "water": water, "times": times, "path": path,
            "dust": dust, "wash": wash}


def plan(plan_id, name, steps, own=False):
    """A plan of the state: `rooms` is every room of its steps, none for the whole home."""
    whole_home = any(not x["rooms"] for x in steps)
    rooms = [] if whole_home else list(dict.fromkeys(r for x in steps for r in x["rooms"]))
    return {"id": plan_id, "name": name, "rooms": rooms, "own": own, "steps": None if own else steps}


def valid_step(x):
    if not isinstance(x, dict) or set(x) != {"rooms", "dust", "wash", *STEP_RANGES}:
        return False
    rooms = x["rooms"]
    if not isinstance(rooms, list) or not all(whole(r, 0, 10 ** 15) for r in rooms) or len(set(rooms)) != len(rooms):
        return False
    return (all(whole(x[k], *bounds) for k, bounds in STEP_RANGES.items())
            and type(x["dust"]) is bool and type(x["wash"]) is bool)


class Relay:
    def __init__(self, can):
        self.lock = threading.Condition()
        self.code = secrets.token_hex(16)
        self.phones = set()
        self.done = {}
        self.orders = []
        self.fail = "none"
        self.state = {
            "version": 1, "online": True, "stale": False, "at": int(time.time()), "status": 9, "statusText": "charged",
            "activity": "charging", "battery": 100, "charging": True, "area_m2": 0, "minutes": 0, "progress": 0,
            "fault": 0, "mode": 3, "suction": 2, "water": 2, "times": 1, "volume": 60, "dnd": False,
            "settings": {"path": 2, "child_lock": False, "carpet_boost": True, "auto_dust": True},
            "station": {"task": "none", "progress": 0, "dryLeftMin": 0, "clean": "ok", "dirty": "ok"},
            "supplies": [{"id": n, "percent": p, "hoursLeft": p * 3} for n, p in
                         [("main_brush", 82), ("side_brush", 64), ("filter", 8), ("mop", 45), ("dust_bag", 90)]],
            "rooms": [{"id": r[0], "name": r[1]} for r in ROOMS],
            "plans": [plan(1, "After dinner", [step([1, 2]), step([1], mode=2, water=3, dust=False)]),
                      plan(2, "Night rooms", [step([3], mode=1, suction=1)]),
                      plan(3, "Study only", [step([4])], own=True)],
            "schedules": [{"id": 11, "on": True, "days": [1, 3, 5], "repeat": True, "hour": 9, "minute": 30, "plan": 1},
                          {"id": 12, "on": False, "days": [6, 7], "repeat": True, "hour": 18, "minute": 0, "plan": None}],
            "can": ACTIONS if can == "all" else ["locate"],
        }

    def change(self, **values):
        with self.lock:
            self.state.update(values)
            self.state["version"] += 1
            self.state["at"] = int(time.time())
            self.lock.notify_all()

    def bad(self, order):
        """Whether a saving, deleting or running order is malformed or names something that is not there."""
        action, s = order["action"], self.state
        if action not in ("run_plan", "schedule_on", "plan_save", "plan_delete", "schedule_save", "schedule_delete"):
            return False
        if set(order) - {"id", "action"} != ORDER_KEYS[action]:
            return True
        robot = [x["id"] for x in s["plans"] if not x["own"]]
        schedules = [x["id"] for x in s["schedules"]]
        if action == "run_plan":
            return order["plan"] not in [x["id"] for x in s["plans"]]
        if action in ("schedule_on", "schedule_delete"):
            return order["schedule"] not in schedules or type(order.get("on", False)) is not bool
        if action == "plan_delete":
            return order["plan"] not in robot
        if action == "plan_save":
            name, steps = order["name"], order["steps"]
            known = [r["id"] for r in s["rooms"]]
            return not (whole(order["plan"], 0, 10 ** 15) and (order["plan"] == 0 or order["plan"] in robot)
                        and isinstance(name, str) and 1 <= len(name.encode("utf-8", "replace")) <= MAX_NAME_BYTES
                        and not any(ord(c) < 32 or 127 <= ord(c) < 160 for c in name)
                        and isinstance(steps, list) and 1 <= len(steps) <= MAX_STEPS
                        and all(valid_step(x) and set(x["rooms"]) <= set(known) for x in steps))
        days = order["days"]
        return not (order["schedule"] in [0, *schedules] and order["plan"] in robot
                    and isinstance(days, list) and 1 <= len(days) <= 7 and all(whole(d, 1, 7) for d in days)
                    and len(set(days)) == len(days) and whole(order["hour"], 0, 23) and whole(order["minute"], 0, 59)
                    and type(order["repeat"]) is bool and type(order["on"]) is bool)

    def refusal(self, order):
        action, s = order["action"], self.state
        if s["activity"] in ("cleaning", "paused") and action in STARTS:
            return "robot_busy"
        if action == "plan_save" and order["plan"] == 0 and sum(not x["own"] for x in s["plans"]) >= MAX_PLANS:
            return "too_many"
        if action == "plan_delete" and any(x["plan"] == order["plan"] for x in s["schedules"]):
            return "plan_in_use"
        if action == "schedule_save":
            if order["schedule"] == 0 and len(s["schedules"]) >= MAX_SCHEDULES:
                return "too_many"
            when = (set(order["days"]), order["hour"], order["minute"])
            if any(x["id"] != order["schedule"] and (set(x["days"]), x["hour"], x["minute"]) == when
                   for x in s["schedules"]):
                return "same_time"
        return None

    def save(self, list_name, wanted, make):
        """Replaces the item with that id, or appends one with a new id."""
        items = self.state[list_name]
        if wanted:
            self.change(**{list_name: [make(wanted) if x["id"] == wanted else x for x in items]})
        else:
            self.change(**{list_name: items + [make(max((x["id"] for x in items), default=0) + 1)]})

    def apply(self, order):
        action, s = order["action"], self.state
        moving = {"status": 4, "statusText": "sweeping", "activity": "cleaning", "charging": False, "minutes": 3,
                  "area_m2": 4, "progress": 12, "battery": 97}
        if action in ("start", "resume", "clean_rooms", "run_plan"):
            self.change(**moving)
        elif action == "pause":
            self.change(status=5, statusText="paused", activity="paused")
        elif action == "stop":
            self.change(status=1, statusText="idle", activity="idle")
        elif action == "dock":
            self.change(status=6, statusText="going_to_charge", activity="returning")
        elif action == "set":
            name, value = order["name"], order["value"]
            if name in s["settings"]:
                self.change(settings={**s["settings"], name: value})
            else:
                self.change(**{name: value})
        elif action == "schedule_on":
            self.change(schedules=[{**x, "on": order["on"]} if x["id"] == order["schedule"] else x
                                   for x in s["schedules"]])
        elif action == "plan_save":
            self.save("plans", order["plan"], lambda i: plan(i, order["name"], order["steps"]))
        elif action == "plan_delete":
            self.change(plans=[x for x in s["plans"] if x["id"] != order["plan"]])
        elif action == "schedule_save":
            keys = ("plan", "days", "hour", "minute", "repeat", "on")
            self.save("schedules", order["schedule"], lambda i: {"id": i, **{k: order[k] for k in keys}})
        elif action == "schedule_delete":
            self.change(schedules=[x for x in s["schedules"] if x["id"] != order["schedule"]])
        elif action in ("empty_dust", "wash_mop", "dry_mop"):
            task = {"empty_dust": "emptying", "wash_mop": "washing", "dry_mop": "drying"}[action]
            self.change(activity="station", station={**s["station"], "task": task, "progress": 5,
                                                     "dryLeftMin": 120 if task == "drying" else 0})
        elif action == "stop_station":
            self.change(activity="charging", station={**s["station"], "task": "none", "dryLeftMin": 0})

    def order(self, body):
        order_id, action = body.get("id"), body.get("action")
        allowed = ORDER_KEYS.get(action, set())
        if not isinstance(order_id, str) or action not in ACTIONS or set(body) - allowed - {"id", "action"}:
            return 400, {"error": "bad_order"}
        with self.lock:
            if order_id in self.done:
                return 200, self.done[order_id]
            if self.bad(body):
                return 400, {"error": "bad_order"}
            self.orders.append(body)
            reason = ("not_enabled" if action not in self.state["can"] else "busy" if self.fail == "refused"
                      else self.refusal(body))
            if reason:
                answer = {"result": "refused", "reason": reason}
            elif self.fail == "unsure":
                answer = {"result": "unsure"}
            else:
                if self.fail != "slow":  # "slow": taken, and the state does not show it yet
                    self.apply(body)
                answer = {"result": "done"}
            self.done[order_id] = answer
            return 200, answer


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def answer(self, status, value, etag=None, raw=None):
        data = raw if raw is not None else json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        if etag:
            self.send_header("ETag", etag)
        self.end_headers()
        self.wfile.write(data)

    def body(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length > 16384:
            raise ValueError
        value = json.loads(self.rfile.read(length))
        if not isinstance(value, dict):
            raise ValueError
        return value

    def authorised(self, relay):
        given = (self.headers.get("Authorization") or "").removeprefix("Bearer ")
        if relay.fail != "forget" and hashlib.sha256(given.encode()).hexdigest() in relay.phones:
            return True
        self.answer(401, {"error": "unknown"})
        return False

    def do_GET(self):
        relay, url = self.server.relay, urlsplit(self.path)
        if url.path == "/__test":
            return self.answer(200, {"orders": relay.orders, "code": relay.code})
        if not self.authorised(relay):
            return
        if url.path == "/v1/state":
            query = parse_qs(url.query)
            after, wait = int(query.get("after", ["0"])[0]), min(int(query.get("wait", ["0"])[0]), 25)
            with relay.lock:
                relay.lock.wait_for(lambda: relay.state["version"] != after or relay.fail == "silent", wait)
                state = dict(relay.state)
            if relay.fail == "silent":
                time.sleep(40)
                self.close_connection = True
                return
            if relay.fail == "garbage":
                return self.answer(200, None, raw=b'{"version": [[[[')
            if relay.fail == "huge":
                return self.answer(200, None, raw=b" " * (2 << 20))
            if relay.fail == "offline":
                state.update(online=False, stale=True, at=int(time.time()) - 600)
            if relay.fail == "fault":
                state.update(activity="error", statusText="error", fault=210005)
            return self.answer(200, state)
        if url.path == "/v1/news":
            after = int(parse_qs(url.query).get("after", ["0"])[0])
            now = int(time.time())
            news = [{"id": 1, "kind": "error", "at": now, "value": 210005, "minutes": 0, "name": ""},
                    {"id": 2, "kind": "finished", "at": now, "value": 42, "minutes": 50, "name": ""}]
            return self.answer(200, {"last": 2, "busy": False, "news": [n for n in news if n["id"] > after]})
        if url.path == "/v1/map":
            data = json.dumps(the_map()).encode()
            etag = '"' + hashlib.sha256(data).hexdigest()[:16] + '"'
            if self.headers.get("If-None-Match") == etag:
                return self.answer(304, None, etag, b"")
            return self.answer(200, None, etag, data)
        self.answer(404, {"error": "not_found"})

    def do_POST(self):
        relay = self.server.relay
        try:
            body = self.body()
        except (ValueError, UnicodeDecodeError):
            return self.answer(400, {"error": "bad_json"})
        if self.path == "/__test":
            relay.fail = body.get("fail", "none")
            relay.change(**body.get("state", {}))
            return self.answer(200, {})
        if self.path == "/v1/pair":
            with relay.lock:
                if not relay.code or not secrets.compare_digest(str(body.get("code")), relay.code):
                    return self.answer(403, {"error": "bad_code"})
                secret = secrets.token_urlsafe(32)
                relay.phones.add(hashlib.sha256(secret.encode()).hexdigest())
                relay.code = None
            return self.answer(200, {"secret": secret})
        if not self.authorised(relay):
            return
        if self.path == "/v1/do":
            return self.answer(*relay.order(body))
        self.answer(404, {"error": "not_found"})


def serve(host, port, can):
    """(server, certificate pin as hex)."""
    with tempfile.TemporaryDirectory() as folder:
        cert, key = os.path.join(folder, "cert.pem"), os.path.join(folder, "key.pem")
        subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                        "-nodes", "-days", "30", "-subj", "/CN=fake-relay", "-keyout", key, "-out", cert],
                       check=True, capture_output=True)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        with open(cert, encoding="ascii") as handle:
            pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(handle.read())).hexdigest()
    server = ThreadingHTTPServer((host, port), Handler)
    server.daemon_threads = True
    server.handle_error = lambda *_: None  # phones hang up on long polls
    server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    server.relay = Relay(can)
    return server, pin


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8788)
    parser.add_argument("--advertise", help="address the phone uses, if not --host")
    parser.add_argument("--can", choices=("all", "locate"), default="all")
    args = parser.parse_args()
    server, pin = serve(args.host, args.port, args.can)
    link = (f"bloodyvacuum://pair?host={args.advertise or args.host}&port={server.server_address[1]}"
            f"&pin={pin}&code={server.relay.code}")
    print(link, flush=True)
    if shutil.which("qrencode") and os.isatty(1):
        subprocess.run(["qrencode", "-t", "ANSIUTF8", link], check=False)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
