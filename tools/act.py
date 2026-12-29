#!/usr/bin/env python3
"""Sends ONE approved action to the robot, once, on the local network: python3 tools/act.py locate --ip ADDRESS

Kept apart from probe.py, which stays read-only. An order is never sent twice: without an answer it may have arrived.
"""
import argparse
import json
import secrets
import socket
import struct
import sys
import time

import miio
import probe

ACTIONS = {"locate": (6, 1), "start": (2, 1), "pause": (2, 7), "dock": (3, 1)}


def send(address, token, did, siid, aiid, timeout=8.0):
    message_id = secrets.randbelow(60000) + 1
    params = {"did": did, "siid": siid, "aiid": aiid, "in": []}
    payload = json.dumps({"id": message_id, "method": "action", "params": params}).encode() + b"\x00"
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.settimeout(timeout)
        hello = probe._exchange(sock, address, miio.HELLO)
        stamp = struct.unpack(">I", hello[12:16])[0] + 1
        started = time.monotonic()
        answer = probe._exchange(sock, address, miio.encode(token, hello[8:12], stamp, payload))
        reply = json.loads(miio.decode(token, answer).rstrip(b"\x00"))
    return reply, time.monotonic() - started


def through_cloud(args, device):
    # Only this tool may use the path that gives orders; probe.py keeps refusing it.
    probe.CLOUD_PATHS = (*probe.CLOUD_PATHS, "/miotspec/action")
    siid, aiid = ACTIONS[args.action]
    started = time.monotonic()
    answer = probe.Cloud(args.private).call(device["region"], "/miotspec/action", {
        "params": {"did": device["did"], "siid": siid, "aiid": aiid, "in": []}})
    result = answer.get("result", answer) if isinstance(answer, dict) else {}
    code = result.get("code") if isinstance(result, dict) else None
    print(f"{args.action} by cloud: code={code} in {(time.monotonic() - started) * 1000:.0f} ms")
    return 0 if code == 0 else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=sorted(ACTIONS))
    parser.add_argument("--ip")
    parser.add_argument("--cloud", action="store_true", help="through Xiaomi's servers instead of the local network")
    args = parser.parse_args()
    args.name, args.port = None, miio.PORT
    args.private = probe.os.path.join(probe.os.path.dirname(probe.HERE), "private")
    device = probe.pick_device(args)
    if args.cloud:
        return through_cloud(args, device)
    address, token = probe.robot_target(args, device)
    try:
        reply, took = send(address, token, device["did"], *ACTIONS[args.action])
    except TimeoutError:
        print("no answer: it may or may not have arrived")
        return 1
    result = reply.get("result")
    code = result.get("code") if isinstance(result, dict) else None
    print(f"{args.action}: code={code} error={reply.get('error')} in {took * 1000:.0f} ms")
    return 0 if code == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
