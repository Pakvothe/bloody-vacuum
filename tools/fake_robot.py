#!/usr/bin/env python3
"""A pretend xiaomi.vacuum.ov42gl over miio UDP, for development without the real robot.

    python3 tools/fake_robot.py                       # 127.0.0.1:54321
    python3 tools/fake_robot.py --write-private /tmp/fake-private
    python3 tools/probe.py read --private /tmp/fake-private

It keeps state: cleaning, pause, going to the dock, charging, station jobs, settings.
How the real robot answers is NOT known from this: values and transitions are our guesses,
except the sample texts, which follow the shapes reported in docs/protocol.md.
The token is a public test value, never a real one.
"""
import argparse
import json
import os
import socket
import struct
import threading
import time

import miio

TOKEN = bytes.fromhex("00112233445566778899aabbccddeeff")
DEVICE_ID = 123456789
DOCK_SECONDS = 5.0
IDLE, CHARGING, SWEEPING, PAUSED, GO_CHARGING, GO_WASH, STATION = 1, 2, 4, 5, 6, 7, 14
CONSUMABLES = (9, 12, 13, 14, 18, 19)

with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "model_ov42gl.json"), encoding="utf-8") as _f:
    MODEL = json.load(_f)
PROPERTIES = {(p["siid"], p["piid"]): p for p in MODEL["properties"]}
ACTIONS = {(a["siid"], a["aiid"]): a for a in MODEL["actions"]}


def default(prop):
    if prop.get("values"):
        return int(next(iter(prop["values"])))
    return {"string": "", "bool": False}.get(prop["format"], 0)


PLAN_COLUMNS = ["mode", "mop", "fan", "water", "clean_count", "more", "ai", "clean_path", "mode_data"]


class Robot:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.docking_since = None
        self.reads = 0
        self.cfgs = {1785800001: [PLAN_COLUMNS, [3, 3, 3, 1, 1, 3, 0, 2, [4, 3]]]}
        self.values = {key: default(prop) for key, prop in PROPERTIES.items()}
        uid = 1111111111
        self.values.update({
            (1, 1): "Xiaomi", (1, 2): MODEL["model"], (1, 4): "4.5.8_0000",
            (2, 2): CHARGING, (2, 9): 2, (2, 10): 2, (3, 1): 87, (3, 2): 1, (4, 2): 50,
            (2, 16): json.dumps({"rooms": [{"id": 3, "name": "Kitchen"}, {"id": 4, "name": "Living room"}]}),
            (2, 19): json.dumps({"id": [1785851231], "on": [1], "week": [170], "time": [2350],
                                 "clean_conf": [{"mode": 7, "cid": 1785800001}]}),
            (2, 42): json.dumps({"user_labels": [{"id": 1785800001, "name": "Quick", "v": 1, "source": 0, "en": 1,
                                                  "mop": [1], "room_ids": [3, 4], "user_cfg": []}]}),
            (2, 66): json.dumps({"ts": 0, "fault": [0]}),
            (10, 5): json.dumps({"index": 1, "map_array": [{"map_name": "", "obj_name": f"{uid}/{DEVICE_ID}/2",
                                                           "map_id": 1, "temp": 0, "is_current": True}]}),
            (10, 6): 1,
            (11, 2): (22 << 24) | (8 << 8),
        })
        for siid in CONSUMABLES:
            self.values[siid, 1] = 80
        for key in ((9, 2), (12, 2), (13, 2), (14, 2), (18, 4), (19, 2)):
            if key in self.values:
                self.values[key] = 120

    def tick(self):
        if self.docking_since is not None and self.clock() - self.docking_since >= DOCK_SECONDS:
            self.docking_since = None
            self.values[2, 2], self.values[3, 2] = CHARGING, 1

    def get(self, siid, piid):
        self.tick()
        prop = PROPERTIES.get((siid, piid))
        if prop is None or not ("r" in prop["access"] or "n" in prop["access"]):
            return {"siid": siid, "piid": piid, "code": -4001}
        return {"siid": siid, "piid": piid, "code": 0, "value": self.values[siid, piid]}

    def set(self, siid, piid, value):
        self.tick()
        prop = PROPERTIES.get((siid, piid))
        if prop is None or "w" not in prop["access"]:
            return {"siid": siid, "piid": piid, "code": -4003}
        if prop.get("values"):
            valid = str(value) in prop["values"]
        elif prop.get("range"):
            valid = isinstance(value, int) and prop["range"][0] <= value <= prop["range"][1]
        else:
            valid = isinstance(value, {"string": str, "bool": bool}.get(prop["format"], int))
        if valid:
            self.values[siid, piid] = value
        return {"siid": siid, "piid": piid, "code": 0 if valid else -4005}

    def action(self, siid, aiid, inputs):
        self.tick()
        if (siid, aiid) not in ACTIONS:
            return -4004
        name = ACTIONS[siid, aiid]["name"].split(".")[1]
        first = inputs[0] if inputs else None
        first = first.get("value") if isinstance(first, dict) else first
        sweep_types = {"start-sweep": 1, "start-only-sweep": 1, "start-mop": 1, "start-sweep-mop": 1,
                       "start-vacuum-room-sweep": 3, "start-zone-sweep": 2}
        if name in sweep_types:
            if name in ("start-vacuum-room-sweep", "start-zone-sweep") and not first:
                return -4005
            self.docking_since = None
            self.values.update({(2, 2): SWEEPING, (2, 5): sweep_types[name], (3, 2): 2})
        elif name == "pause-sweeping" and self.values[2, 2] == SWEEPING:
            self.values[2, 2] = PAUSED
        elif name == "continue-sweep" and self.values[2, 2] == PAUSED:
            self.values[2, 2] = SWEEPING
        elif name == "stop-sweeping":
            self.docking_since = None
            self.values[2, 2] = IDLE
        elif name in ("stop-and-gocharge", "start-charge"):
            if self.values[2, 2] not in (CHARGING, STATION):
                self.docking_since = self.clock()
                self.values[2, 2] = GO_CHARGING
        elif name in ("start-dust-arrest", "start-mop-wash", "start-dry"):
            self.values[2, 2] = GO_WASH if name == "start-mop-wash" else STATION
            mode = {"start-dry": 1, "start-dust-arrest": 2, "start-mop-wash": 3}[name]
            self.values[2, 18] = json.dumps({"mode": mode, "progress": 0})
        elif name in ("stop-dry", "stop-mop-wash"):
            self.values[2, 2], self.values[2, 18] = CHARGING, ""
        elif name == "switch-order-clean":
            orders = json.loads(self.values[2, 19])
            asked = json.loads(first) if isinstance(first, str) else {}
            if asked.get("id") in orders["id"]:  # the real one says 0 even when it does nothing
                orders["on"][orders["id"].index(asked["id"])] = asked["on"]
                self.values[2, 19] = json.dumps(orders)
        elif name in ("add-order-clean", "modify-order-clean", "delete-order-clean"):
            self.save_schedule(name, json.loads(first))
        elif name in ("add-user-sweep-setting", "modify-user-sweep-setting", "del-user-sweep-setting"):
            self.save_plan(name, first)
        elif name == "start-user-define-sweep":
            if first in [x["id"] for x in json.loads(self.values[2, 42])["user_labels"]]:
                self.docking_since = None
                self.values.update({(2, 2): SWEEPING, (2, 5): 7, (3, 2): 2})
        elif name.startswith("reset-"):
            self.values[siid, 1] = 100
        return 0

    def save_schedule(self, name, asked):
        orders = json.loads(self.values[2, 19])
        gone = asked if isinstance(asked, list) else [asked["id"]]
        rows = [r for r in zip(*(orders[k] for k in ("id", "on", "week", "time", "clean_conf"))) if r[0] not in gone]
        if name != "delete-order-clean":
            rows.append((asked["id"], asked["on"], asked["week"], asked["time"], {"mode": 7, "cid": asked["cid"]}))
        self.values[2, 19] = json.dumps(dict(zip(("id", "on", "week", "time", "clean_conf"), map(list, zip(*rows)))) if rows
                                        else {k: [] for k in ("id", "on", "week", "time", "clean_conf")})

    def save_plan(self, name, asked):
        plans = json.loads(self.values[2, 42])["user_labels"]
        asked = {"id": asked} if isinstance(asked, int) else json.loads(asked)
        plan_id = asked["id"]
        plans = [p for p in plans if p["id"] != plan_id]
        self.cfgs.pop(plan_id, None)
        if name != "del-user-sweep-setting":
            if name == "add-user-sweep-setting":
                if len(plans) >= 5:
                    return  # the real one says 0 and does nothing
                plan_id = max([1785800000] + [p["id"] for p in plans]) + 1
            steps = asked["user_cfg"]
            plans.append({"id": plan_id, "name": asked["name"], "v": 1, "source": asked["source"], "en": 1,
                          "mop": sorted({s["mop"] for s in steps}),
                          "room_ids": sorted({r for s in steps for r in s.get("room_ids", [])}), "user_cfg": []})
            self.cfgs[plan_id] = [PLAN_COLUMNS] + [
                [s["mode"], s["mop"], s["fan_level"], s["water_level"], s["clean_count"], s["more"], 0, s["clean_path"],
                 s.get("room_ids", [])] for s in steps]
        self.values[2, 42] = json.dumps({"user_labels": plans})

    def out(self, siid, aiid, inputs):
        """What the two "get" actions answer; None for the others."""
        if (siid, aiid) == (20, 2):
            cfg = self.cfgs.get(inputs[0])
            return [json.dumps(cfg) if cfg else "NULL"]
        return None

    def handle(self, method, params):
        if method == "miIO.info":
            return {"model": MODEL["model"], "fw_ver": "4.5.8_0000", "hw_ver": "fake"}
        if method == "get_properties":
            self.reads += sum((p["siid"], p["piid"]) == (2, 2) for p in params)
            return [dict(self.get(p["siid"], p["piid"]), did=p.get("did")) for p in params]
        if method == "set_properties":
            return [dict(self.set(p["siid"], p["piid"], p["value"]), did=p.get("did")) for p in params]
        if method == "action":
            return {"code": self.action(params["siid"], params["aiid"], params.get("in") or []), "out": []}
        return None


class Server:
    """The UDP side. Use as a context manager to run it in a thread."""

    def __init__(self, host="127.0.0.1", port=0, token=TOKEN, robot=None):
        self.token, self.robot = token, robot or Robot()
        self.methods = []  # every method received, for tests
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.bind((host, port))
        self.address = self.socket.getsockname()
        self.started = time.monotonic()
        self.silent = False

    def reply(self, packet):
        if self.silent:
            return None
        stamp = int(time.monotonic() - self.started) + 1000
        device = struct.pack(">I", DEVICE_ID)
        if packet == miio.HELLO:
            return miio.MAGIC + b"\x00\x20" + bytes(4) + device + struct.pack(">I", stamp) + b"\xff" * 16
        try:
            if abs(stamp - struct.unpack(">I", packet[12:16])[0]) > 10 or packet[8:12] != device:
                return None
            request = json.loads(miio.decode(self.token, packet).rstrip(b"\x00"))
            self.methods.append(request["method"])
            result = self.robot.handle(request["method"], request.get("params"))
            answer = {"id": request["id"], "result": result}
            if result is None:
                answer = {"id": request["id"], "error": {"code": -32601, "message": "unknown method"}}
        except (ValueError, KeyError, TypeError, struct.error):
            return None  # a real robot stays silent on a bad token or packet
        return miio.encode(self.token, device, stamp, json.dumps(answer).encode() + b"\x00")

    def serve(self):
        while True:
            try:
                packet, sender = self.socket.recvfrom(65535)
                if not packet:
                    return
                answer = self.reply(packet)
                if answer:
                    self.socket.sendto(answer, sender)
            except OSError:
                return

    def __enter__(self):
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.thread.start()
        return self

    def __exit__(self, *_):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as wake:
            wake.sendto(b"", self.address)
        self.thread.join(2)
        self.socket.close()


def main():
    parser = argparse.ArgumentParser(description="Fake H50 Pro over miio UDP.")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=miio.PORT)
    parser.add_argument("--write-private", metavar="DIR", help="write a devices.json that points probe.py here")
    args = parser.parse_args()
    server = Server(args.host, args.port)
    if args.write_private:
        import probe

        if os.path.exists(os.path.join(args.write_private, "devices.json")):
            raise SystemExit("that folder already has a devices.json; use another one")
        probe.write_private(args.write_private, "devices.json", [{
            "did": str(DEVICE_ID), "model": MODEL["model"], "name": "Fake robot", "region": "us",
            "online": True, "ip": server.address[0], "token": TOKEN.hex(), "owner_uid": "1111111111",
            "shared": False}])
    print(f"Fake robot on {server.address[0]}:{server.address[1]}  test token {server.token.hex()}", flush=True)
    try:
        server.serve()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
