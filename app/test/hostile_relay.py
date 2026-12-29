#!/usr/bin/env python3
"""A broken or hostile relay for HostileTest.java, on 127.0.0.1 only. Prints `port pin port2 pin2 ...` and serves until
killed. POST /__mode {"state": .., "do": .., "map": ..} chooses the trouble; GET /__stats says what arrived."""
import base64
import hashlib
import json
import os
import socket
import ssl
import subprocess
import tempfile
import threading
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODE = {"state": "ok", "do": "done", "map": "a"}
STATS = {"state": 0, "do": 0, "map": 0, "map304": 0, "elsewhere": 0, "stale_bytes": 0, "open": 0}
LOCK = threading.Lock()
BASE = {"version": 1, "online": True, "stale": False, "at": 1, "activity": "idle", "battery": 50,
        "rooms": [{"id": 1, "name": "A"}], "can": ["start", "pause", "dock", "locate", "clean_rooms"]}


def bump(key, by=1):
    with LOCK:
        STATS[key] += by
        return STATS[key]


def a_map(which):
    cells = bytes([2 if which == "b" else 1]) * 16
    return {"width": 4, "height": 4, "resolution": 50, "cells": base64.b64encode(zlib.compress(cells)).decode()}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def setup(self):
        super().setup()
        bump("open")

    def finish(self):
        bump("open", -1)
        try:
            super().finish()
        except OSError:
            pass

    def answer(self, status, data, headers=()):
        if not isinstance(data, bytes):
            data = json.dumps(data).encode()
        self.send_response(status)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def raw(self, head, chunk=b"", every=0.0, times=0):
        """An answer written by hand, then `chunk` again and again."""
        self.close_connection = True
        try:
            self.wfile.write(head)
            self.wfile.flush()
            for _ in range(times):
                self.wfile.write(chunk)
                self.wfile.flush()
                if every:
                    time.sleep(every)
        except OSError:
            pass

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/__stats":
            return self.answer(200, STATS)
        if path == "/__elsewhere":
            bump("elsewhere")
            return self.answer(200, BASE)
        if path == "/v1/map":
            bump("map")
            which = MODE["map"]
            tag = '"%s"' % which
            if self.headers.get("If-None-Match") == tag:
                bump("map304")
                self.send_response(304)
                self.send_header("ETag", tag)
                self.send_header("Content-Length", "0")
                return self.end_headers()
            return self.answer(200, a_map(which), [("ETag", tag)])
        if path != "/v1/state":
            return self.answer(404, {})
        n = bump("state")
        mode = MODE["state"]
        ok = b"HTTP/1.1 200 OK\r\n"
        if mode == "ok" or mode == "rooms":
            state = dict(BASE)
            if mode == "rooms":
                state.update(version=2, rooms=[{"id": 2, "name": "B"}])
            if "wait=0" not in self.path:
                time.sleep(0.3)
            return self.answer(200, state)
        if mode == "silent":
            if "wait=0" in self.path:
                return self.answer(200, BASE)
            time.sleep(30)
            return self.answer(200, BASE)
        if mode == "flap":
            return self.answer(200, dict(BASE, version=n % 2 + 1))
        if mode == "trickle":
            return self.raw(ok + b"Content-Length: 1000\r\n\r\n", b" ", 0.25, 12)
        if mode == "trickle_headers":
            return self.raw(ok, b"X-A: b\r\n", 0.25, 12)
        if mode == "endless":
            return self.raw(ok + b"Transfer-Encoding: chunked\r\n\r\n", b"1000\r\n" + b" " * 4096 + b"\r\n", 0, 100000)
        if mode == "gzip":
            packed = __import__("gzip").compress(b" " * (1 << 22))
            return self.answer(200, packed, [("Content-Encoding", "gzip")])
        if mode == "bigheaders":
            return self.raw(ok, b"X-A: " + b"b" * 8000 + b"\r\n", 0, 2000)
        if mode == "redirect":
            return self.answer(302, b"", [("Location", "/__elsewhere")])
        if mode == "junk":
            return self.raw(b"\x00\xff junk\r\n\r\n")
        if mode == "badlength":
            return self.raw(ok + b"Content-Length: -5\r\n\r\n{}")
        if mode == "badchunk":
            return self.raw(ok + b"Transfer-Encoding: chunked\r\n\r\nzz\r\n")
        if mode.startswith("status"):
            code = int(mode[6:])
            # Some of these have no body: what follows must not be read from the same connection.
            self.close_connection = True
            return self.answer(code, {}, [("WWW-Authenticate", "Basic realm=x")] if code in (401, 407) else [])
        return self.answer(200, BASE)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path == "/__mode":
            MODE.update(json.loads(body))
            if json.loads(body).get("reset"):
                for k in STATS:
                    if k != "open":
                        STATS[k] = 0
            return self.answer(200, {})
        n = bump("do")
        mode = MODE["do"]
        drop = mode == "drop" or mode.startswith("drop_then") and n == 1
        if drop:
            self.close_connection = True
            self.connection.shutdown(socket.SHUT_RDWR)
            return
        if mode.startswith("drop_then"):
            return self.answer(int(mode[9:]), {})
        if mode.startswith("status"):
            return self.answer(int(mode[6:]), {}, [("WWW-Authenticate", "Basic realm=x"), ("Location", "/__elsewhere")])
        return self.answer(200, {"result": mode})


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def get_request(self):
        sock, addr = self.socket.accept()
        return self.context.wrap_socket(sock, server_side=True, do_handshake_on_connect=False), addr

    def handle_error(self, *_):
        pass


def cert(where, name, extra=()):
    key, pem = os.path.join(where, name + ".key"), os.path.join(where, name + ".pem")
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
                    "-keyout", key, "-out", pem, "-subj", "/CN=" + name, *extra], check=True, capture_output=True)
    der = ssl.PEM_cert_to_DER_cert(open(pem).read())
    return key, pem, hashlib.sha256(der).hexdigest()


def serve(key, pem):
    s = Server(("127.0.0.1", 0), Handler)
    s.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    s.context.load_cert_chain(pem, key)
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return s.server_address[1]


def main():
    with tempfile.TemporaryDirectory() as d:
        good = cert(d, "relay")
        # Expired, for another name: the pin alone is the identity.
        old = cert(d, "other.example", ["-not_before", "20000101000000Z", "-not_after", "20010101000000Z"])
        # A stranger's certificate followed by the pinned one, which is public.
        stranger = cert(d, "stranger")
        chain = os.path.join(d, "chain.pem")
        with open(chain, "w") as f:
            f.write(open(stranger[1]).read() + open(good[1]).read())
        print(serve(good[0], good[1]), good[2], serve(old[0], old[1]), old[2], serve(stranger[0], chain), good[2], flush=True)
        threading.Event().wait()


main()
