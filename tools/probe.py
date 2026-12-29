#!/usr/bin/env python3
"""Read-only probe for a Xiaomi Robot Vacuum H50 Pro (xiaomi.vacuum.ov42gl).

    python3 tools/probe.py login     QR code sign-in with the Xiaomi Home app
    python3 tools/probe.py find      list the vacuums of the account
    python3 tools/probe.py read      read the robot's properties on the local network
    python3 tools/probe.py map       download the map object and say what it is

READ-ONLY BY CONSTRUCTION
  * The robot only ever gets the miio hello and the methods in ROBOT_METHODS (robot_request).
  * The cloud API only ever gets the paths in CLOUD_PATHS (Cloud.call), all of them reads.
  * HTTPS goes to Xiaomi's domains only, checked on every redirect (check_url).
  * No password is asked for. Session and token live in ./private/ (0700, files 0600)
    and are never printed.

The sign-in and request signing follow PiotrMachowski/Xiaomi-cloud-tokens-extractor (MIT).
The map decryption follows al-one/hass-xiaomi-miot (Apache-2.0) and tomasloksa/xiaomi-vac
(MIT). The code here is our own. See docs/protocol.md.
"""
import argparse
import base64
import hashlib
import http.client
import ipaddress
import json
import os
import re
import secrets
import socket
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import zlib

import miio

HERE = os.path.dirname(os.path.abspath(__file__))
MODEL = "xiaomi.vacuum.ov42gl"
ROBOT_METHODS = ("miIO.info", "get_properties")
CLOUD_PATHS = (
    "/home/device_list",
    "/v2/homeroom/gethome",
    "/v2/home/home_device_list",
    "/user/get_user_device_data",
    "/v2/home/get_interim_file_url",
    "/v2/home/get_interim_file_url_pro",
)
DOMAINS = ("xiaomi.com", "mi.com", "xiaomi.net", "mi-fds.com")
REGIONS = ("us", "de", "sg", "cn", "ru", "tw", "in", "i2")
MAX_DOWNLOAD = 10 * 1024 * 1024
MAP_IV = b"ABCDEF1234123412"
BATCH = 8


class ProbeError(Exception):
    """An error with a safe message: no URL, token or session in it."""


# ---------------------------------------------------------------- private files

def private_dir(path):
    os.makedirs(path, mode=0o700, exist_ok=True)
    if os.path.islink(path):
        raise ProbeError(f"{path} is a link; refusing to keep secrets there")
    os.chmod(path, 0o700)
    return path


def write_private(folder, name, data):
    path = os.path.join(private_dir(folder), name)
    temporary = path + ".tmp"
    if os.path.lexists(temporary):
        os.unlink(temporary)
    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as handle:
        os.fchmod(handle.fileno(), 0o600)
        handle.write(data if isinstance(data, bytes) else json.dumps(data, indent=1).encode())
    os.replace(temporary, path)
    return path


def read_private(folder, name, hint):
    try:
        with open(os.path.join(folder, name), "rb") as handle:
            return json.load(handle)
    except FileNotFoundError:
        raise ProbeError(f"{name} is missing: run `probe.py {hint}` first") from None


# ---------------------------------------------------------------------- HTTPS

def check_url(url):
    parts = urllib.parse.urlsplit(url)
    host = (parts.hostname or "").lower()
    if parts.scheme != "https" or not any(host == d or host.endswith("." + d) for d in DOMAINS):
        raise ProbeError(f"blocked a request to a host that is not Xiaomi's: {host or '?'}")
    return url


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


# No redirects followed on their own and no proxy taken from the environment.
_OPENER = urllib.request.build_opener(_NoRedirect, urllib.request.ProxyHandler({}))


def transport(method, url, headers, body, timeout):
    """One HTTPS exchange: (status, [(header, value)], body). Tests replace this function."""
    host = urllib.parse.urlsplit(check_url(url)).hostname
    request = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        try:
            response = _OPENER.open(request, timeout=timeout)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            return response.status, list(response.headers.items()), response.read(MAX_DOWNLOAD + 1)
    except (OSError, http.client.HTTPException) as error:
        reason = getattr(error, "reason", error)
        if isinstance(reason, TimeoutError):
            raise TimeoutError from None
        raise ProbeError(f"network error ({type(reason).__name__}) talking to {host}") from None


def fetch(url, *, method="GET", headers=None, body=None, cookies=None, timeout=20):
    """Follow redirects by hand. Cookies go only to account and API hosts, never to file hosts."""
    jar = cookies if cookies is not None else {}
    for _ in range(6):
        sent = dict(headers or {})
        if cookies is not None and jar:
            sent["Cookie"] = "; ".join(f"{k}={v}" for k, v in jar.items())
        status, received, data = transport(method, check_url(url), sent, body, timeout)
        location = None
        for name, value in received:
            if name.lower() == "set-cookie":
                key, _, rest = value.partition("=")
                content = rest.partition(";")[0]
                if content and content != "EXPIRED":
                    jar[key.strip()] = content
            elif name.lower() == "location":
                location = value
        if status in (301, 302, 303, 307, 308) and location:
            url, method, body = urllib.parse.urljoin(url, location), "GET", None
            continue
        if len(data) > MAX_DOWNLOAD:
            raise ProbeError("the answer is larger than expected")
        return status, data
    raise ProbeError("too many redirects")


def login_json(data):
    try:
        answer = json.loads(data.decode().replace("&&&START&&&", ""))
        assert isinstance(answer, dict)
    except (ValueError, AssertionError):
        raise ProbeError("unexpected answer from the Xiaomi account server") from None
    return answer


# ---------------------------------------------------------------------- cloud

def rc4(key, data):
    """RC4 with the first 1024 bytes of key stream dropped, as Xiaomi's API wants."""
    state = list(range(256))
    j = 0
    for i in range(256):
        j = (j + state[i] + key[i % len(key)]) & 255
        state[i], state[j] = state[j], state[i]
    i = j = 0
    out = bytearray()
    for n, byte in enumerate(bytes(1024) + data):
        i = (i + 1) & 255
        j = (j + state[i]) & 255
        state[i], state[j] = state[j], state[i]
        if n >= 1024:
            out.append(byte ^ state[(state[i] + state[j]) & 255])
    return bytes(out)


def signed_nonce(ssecurity, nonce):
    return base64.b64encode(hashlib.sha256(base64.b64decode(ssecurity) + base64.b64decode(nonce)).digest()).decode()


def signature(path, key, fields):
    parts = ["POST", path, *(f"{k}={v}" for k, v in fields.items()), key]
    return base64.b64encode(hashlib.sha1("&".join(parts).encode()).digest()).decode()


USER_AGENT = "Android-7.1.1-1.0.0-ONEPLUS A3010-136 APP/com.xiaomi.mihome APPV/10.5.201"


class Cloud:
    def __init__(self, folder):
        self.folder = folder
        self.session = read_private(folder, "session.json", "login")

    def renew(self):
        """A new serviceToken from the long-lived passToken, without a QR code."""
        session = self.session
        jar = {"userId": session["userId"], "passToken": session["passToken"],
               "deviceId": session["deviceId"], "sdkVersion": "accountsdk-18.8.15"}
        _, data = fetch("https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true",
                        headers={"User-Agent": USER_AGENT}, cookies=jar)
        answer = login_json(data)
        if not answer.get("ssecurity") or not answer.get("location"):
            raise ProbeError("the session expired: run `probe.py login` again")
        # A fresh jar: the passToken is only for the account server.
        jar = {"deviceId": session["deviceId"]}
        fetch(answer["location"], headers={"User-Agent": USER_AGENT}, cookies=jar)
        if not jar.get("serviceToken"):
            raise ProbeError("the session could not be renewed: run `probe.py login` again")
        session.update(ssecurity=answer["ssecurity"], serviceToken=jar["serviceToken"],
                       passToken=answer.get("passToken") or session["passToken"])
        write_private(self.folder, "session.json", session)

    def call(self, region, path, payload, renewed=False):
        if path not in CLOUD_PATHS:
            raise ProbeError("refused: that cloud call is not in the read-only list")
        if region not in REGIONS:
            raise ProbeError("unknown region")
        session = self.session
        nonce = base64.b64encode(secrets.token_bytes(8) + struct.pack(">I", int(time.time() // 60))).decode()
        key = signed_nonce(session["ssecurity"], nonce)
        fields = {"data": json.dumps(payload, separators=(",", ":"))}
        fields["rc4_hash__"] = signature(path, key, fields)
        fields = {k: base64.b64encode(rc4(base64.b64decode(key), v.encode())).decode() for k, v in fields.items()}
        fields.update(signature=signature(path, key, fields), ssecurity=session["ssecurity"], _nonce=nonce)
        host = "api.io.mi.com" if region == "cn" else f"{region}.api.io.mi.com"
        status, data = fetch(
            f"https://{host}/app{path}", method="POST", body=urllib.parse.urlencode(fields).encode(),
            headers={
                "User-Agent": USER_AGENT, "Accept-Encoding": "identity",
                "Content-Type": "application/x-www-form-urlencoded",
                "x-xiaomi-protocal-flag-cli": "PROTOCAL-HTTP2", "MIOT-ENCRYPT-ALGORITHM": "ENCRYPT-RC4",
            },
            cookies={"userId": session["userId"], "serviceToken": session["serviceToken"],
                     "yetAnotherServiceToken": session["serviceToken"], "locale": "en_GB",
                     "channel": "MI_APP_STORE"},
        )
        if status == 401 and not renewed:
            self.renew()
            return self.call(region, path, payload, renewed=True)
        if status != 200:
            raise ProbeError(f"{path}: HTTP {status}")
        try:
            if not data.lstrip().startswith(b"{"):
                data = rc4(base64.b64decode(key), base64.b64decode(data))
            answer = json.loads(data)
            code = answer.get("code")
        except (ValueError, AttributeError):
            raise ProbeError(f"{path}: unreadable answer") from None
        if code != 0:
            raise ProbeError(f"{path}: the cloud answered with code {int(code) if isinstance(code, int) else '?'}")
        return answer.get("result")


# ------------------------------------------------------------------------ QR

def png_rows(data):
    """Grey levels (0-255) of a non-interlaced PNG, row by row."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    position, compressed, palette = 8, b"", b""
    while position + 8 <= len(data):
        length, kind = struct.unpack(">I4s", data[position : position + 8])
        chunk = data[position + 8 : position + 8 + length]
        position += 12 + length
        if kind == b"IHDR":
            width, height, depth, colour, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
        elif kind == b"PLTE":
            palette = chunk
        elif kind == b"IDAT":
            compressed += chunk
    if interlace or not 0 < width <= 2048 or not 0 < height <= 2048:
        raise ValueError("unsupported PNG")
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour]
    stride, step = (width * channels * depth + 7) // 8, max(1, channels * depth // 8)
    raw = zlib.decompressobj().decompress(compressed, (stride + 1) * height)
    previous, rows = bytearray(stride), []
    for y in range(height):
        start = y * (stride + 1)
        method, line = raw[start], bytearray(raw[start + 1 : start + 1 + stride])
        for i in range(stride):
            left = line[i - step] if i >= step else 0
            up = previous[i]
            corner = previous[i - step] if i >= step else 0
            if method == 4:
                guess = left + up - corner
                nearest = min((abs(guess - left), 0, left), (abs(guess - up), 1, up), (abs(guess - corner), 2, corner))[2]
            else:
                nearest = (0, left, up, (left + up) // 2)[method]
            line[i] = (line[i] + nearest) & 255
        previous = line
        if depth < 8:
            samples = [(line[i * depth // 8] >> (8 - depth - i * depth % 8)) & ((1 << depth) - 1)
                       for i in range(width * channels)]
        else:
            samples = line[:: depth // 8]
        scale = 255 // ((1 << min(depth, 8)) - 1)
        pixels = []
        for x in range(width):
            px = samples[x * channels : (x + 1) * channels]
            if colour == 3:
                r, g, b = palette[3 * px[0] : 3 * px[0] + 3]
                pixels.append((r + g + b) // 3)
            elif colour in (2, 6):
                grey = sum(px[:3]) // 3
                pixels.append(255 if colour == 6 and px[3] < 128 else grey)
            else:
                pixels.append(255 if colour == 4 and px[1] < 128 else px[0] * scale)
        rows.append(pixels)
    return rows


def qr_modules(data):
    """The black/white module grid of a QR picture (straight, unrotated, as servers make them)."""
    dark = [[p < 128 for p in row] for row in png_rows(data)]
    ys = [y for y, row in enumerate(dark) if any(row)]
    xs = [x for x in range(len(dark[0])) if any(row[x] for row in dark)]
    left, right, top, bottom = xs[0], xs[-1] + 1, ys[0], ys[-1] + 1
    run = 0
    while left + run < right and dark[top][left + run]:
        run += 1
    count = round((right - left) / (run / 7))
    if not 21 <= count <= 177 or (count - 21) % 4:
        raise ValueError("no QR grid found")
    cell_x, cell_y = (right - left) / count, (bottom - top) / count
    return [[dark[int(top + (j + 0.5) * cell_y)][int(left + (i + 0.5) * cell_x)] for i in range(count)]
            for j in range(count)]


def terminal_qr(modules):
    """Two rows per text line, black on white whatever the terminal's theme is."""
    size = len(modules) + 4
    grid = [[False] * size for _ in range(2)] + [[False] * 2 + r + [False] * 2 for r in modules]
    grid += [[False] * size for _ in range(2 + size % 2)]
    lines = []
    for y in range(0, len(grid), 2):
        text = "".join(" ▄▀█"[2 * upper + lower] for upper, lower in zip(grid[y], grid[y + 1]))
        lines.append(f"\x1b[30;107m{text}\x1b[0m")
    return "\n".join(lines)


def cmd_login(args):
    private_dir(args.private)
    device_id = "".join(secrets.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(16))
    jar = {"deviceId": device_id, "sdkVersion": "accountsdk-18.8.15"}
    headers = {"User-Agent": USER_AGENT}
    _, data = fetch("https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true",
                    headers=headers, cookies=jar)
    start = login_json(data)
    location_query = urllib.parse.parse_qs(urllib.parse.urlsplit(start.get("location", "")).query)
    # No "_json" here: the sign-in page would inherit it and show data instead of a form.
    query = {
        "_qrsize": "480", "qs": start.get("qs", "%3Fsid%3Dxiaomiio%26_json%3Dtrue"),
        "callback": start.get("callback", "https://sts.api.io.mi.com/sts"),
        "sid": "xiaomiio", "serviceParam": location_query.get("serviceParam", [""])[0],
        "_sign": start.get("_sign", ""), "_hasLogo": "false", "_locale": "en_GB",
        "_dc": str(int(time.time() * 1000)),
    }
    _, data = fetch("https://account.xiaomi.com/longPolling/loginUrl?" + urllib.parse.urlencode(query),
                    headers=headers, cookies=jar)
    answer = login_json(data)
    try:
        picture_url, poll_url = check_url(answer["qr"]), check_url(answer["lp"])
        lifetime = min(int(answer.get("timeout", 300)), 600)
    except (KeyError, TypeError, ValueError):
        raise ProbeError("the account server did not offer a QR code") from None
    _, picture = fetch(picture_url, headers=headers, cookies=jar)
    name = "qr.png" if picture.startswith(b"\x89PNG") else "qr.jpg"
    path = write_private(args.private, name, picture)
    try:
        print(terminal_qr(qr_modules(picture)))
    except (ValueError, KeyError, IndexError, ZeroDivisionError, zlib.error, struct.error):
        print("(this picture cannot be drawn in the terminal: open the image)")
    print(f"\nQR image: {path}\nScan it with Xiaomi Home (Profile tab, scan icon at the top) and confirm.")
    # The same confirmation as a web page, for whoever does not find the scanner.
    link = answer.get("loginUrl")
    if isinstance(link, str):
        print(f"\nOr open this page in a browser and sign in there:\n{check_url(link)}\n")
    print(f"It expires in {lifetime // 60} minutes. Do not share it.", flush=True)

    deadline = time.monotonic() + lifetime
    confirmed = None
    try:
        while time.monotonic() < deadline:
            asked = time.monotonic()
            try:
                status, data = fetch(poll_url, headers=headers, cookies=jar,
                                     timeout=max(1.0, min(60.0, deadline - asked)))
                if status == 200 and b"ssecurity" in data:
                    confirmed = login_json(data)
                    break
            except TimeoutError:
                continue
            time.sleep(max(0.0, args.poll_pause - (time.monotonic() - asked)))
    finally:
        os.unlink(path)
    if not confirmed:
        raise ProbeError("the QR code expired without being confirmed")
    try:
        fetch(confirmed["location"], headers=headers, cookies=jar)
        session = {
            "userId": str(confirmed["userId"]), "ssecurity": confirmed["ssecurity"],
            "passToken": confirmed.get("passToken", ""), "serviceToken": jar["serviceToken"],
            "deviceId": device_id, "created": int(time.time()),
        }
    except KeyError:
        raise ProbeError("signed in, but Xiaomi returned no service token") from None
    write_private(args.private, "session.json", session)
    print("Signed in. The session is saved in private/session.json (not shown).")


# ----------------------------------------------------------------------- find

def cmd_find(args):
    cloud = Cloud(args.private)
    found, problems = {}, []
    for region in [args.region] if args.region else REGIONS:
        records = []
        try:
            listed = cloud.call(region, "/home/device_list", {"getVirtualModel": False, "getHuamiDevices": 0})
            records += [(d, d.get("uid"), False) for d in (listed or {}).get("list") or []]
        except (ProbeError, TimeoutError) as error:
            problems.append(f"{region}: {str(error) or 'timeout'}")
            continue
        try:
            homes = cloud.call(region, "/v2/homeroom/gethome", {
                "fg": True, "fetch_share": True, "fetch_share_dev": True, "limit": 300, "app_ver": 7}) or {}
            for key, shared in (("homelist", False), ("share_home_list", True)):
                for home in homes.get(key) or []:
                    inside = cloud.call(region, "/v2/home/home_device_list", {
                        "home_id": int(home["id"]), "home_owner": int(home["uid"]), "limit": 200,
                        "get_split_device": True, "support_smart_home": True}) or {}
                    records += [(d, home.get("uid"), shared) for d in inside.get("device_info") or []]
        except (ProbeError, TimeoutError, KeyError, ValueError) as error:
            problems.append(f"{region} homes: {type(error).__name__}")
        for device, owner, shared in records:
            if ".vacuum." not in str(device.get("model", "")):
                continue
            did = str(device.get("did", ""))
            old = found.get(did, {})
            new = {
                "did": did, "model": device.get("model"), "name": str(device.get("name", "")),
                "region": region, "online": device.get("isOnline") is True,
                "ip": device.get("localip") or device.get("local_ip") or old.get("ip", ""),
                "token": device.get("token") or old.get("token", ""),
                "owner_uid": str(owner or old.get("owner_uid") or ""),
                "shared": shared or old.get("shared", False),
            }
            if not old or new["online"] >= old["online"]:
                found[did] = new
    if not found:
        for line in problems:
            print("  " + line)
        raise ProbeError("no vacuum found on this account")
    write_private(args.private, "devices.json", list(found.values()))
    for d in found.values():
        print(f"{d['name']!r}  {d['model']}  region={d['region']}  "
              f"{'online' if d['online'] else 'offline'}  ip={d['ip'] or '?'}  "
              f"{'shared with this account' if d['shared'] else 'own'}  "
              f"local token: {'yes' if d['token'] else 'NO'}")
    for line in problems:
        print("  note: " + line)


def pick_device(args):
    devices = read_private(args.private, "devices.json", "find")
    matching = [d for d in devices if d["model"] == MODEL and (not args.name or d["name"] == args.name)]
    if not matching:
        raise ProbeError(f"no {MODEL} in private/devices.json" + (" with that name" if args.name else ""))
    matching.sort(key=lambda d: (not d["online"], d["name"]))
    return matching[0]


# ---------------------------------------------------------------------- robot

def robot_address(address):
    try:
        ip = ipaddress.ip_address(address)
    except ValueError:
        raise ProbeError("the robot address must be an IPv4 address (use --ip)") from None
    if ip.version != 4 or not (ip.is_private or ip.is_loopback) or ip.is_unspecified:
        raise ProbeError("the robot address is not on the local network (use --ip)")
    return str(ip)


def _exchange(sock, address, packet):
    sock.sendto(packet, address)
    while True:
        answer, sender = sock.recvfrom(65535)
        if sender == address:
            return answer


def robot_request(address, token, method, params, *, timeout=3.0, attempts=3):
    """The only function that talks to the robot. Read methods only."""
    if method not in ROBOT_METHODS:
        raise ProbeError(f"refused: {method!r} is not a read-only method")
    if method == "get_properties":
        if not all(isinstance(p, dict) and set(p) == {"did", "siid", "piid"} for p in params):
            raise ProbeError("refused: get_properties takes only did, siid and piid")
    elif params:
        raise ProbeError("refused: miIO.info takes no parameters")
    message_id = secrets.randbelow(60000) + 1
    payload = json.dumps({"id": message_id, "method": method, "params": params}).encode() + b"\x00"
    failure = "no reply from the robot"
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.settimeout(timeout)
        for _ in range(attempts):
            try:
                # A new hello each time keeps our stamp in step with the robot's clock.
                hello = _exchange(sock, address, miio.HELLO)
                if len(hello) < miio.HEADER_SIZE or hello[:2] != miio.MAGIC:
                    continue
                stamp = struct.unpack(">I", hello[12:16])[0] + 1
                answer = _exchange(sock, address, miio.encode(token, hello[8:12], stamp, payload))
                reply = json.loads(miio.decode(token, answer).rstrip(b"\x00"))
                if reply.get("id") != message_id:
                    continue
                if "result" not in reply:
                    code = (reply.get("error") or {}).get("code")
                    failure = f"the robot answered with error {int(code) if isinstance(code, int) else '?'}"
                    continue
                return reply["result"]
            except TimeoutError:
                continue
            except (ValueError, AttributeError, struct.error) as error:
                failure = f"unreadable reply: {error}" if "token" in str(error) else "unreadable reply"
            except OSError as error:
                raise ProbeError(f"socket error ({type(error).__name__})") from None
    raise ProbeError(failure)


def load_model():
    with open(os.path.join(HERE, "model_ov42gl.json"), encoding="utf-8") as handle:
        return json.load(handle)


def robot_target(args, device):
    try:
        token = bytes.fromhex(device["token"])
        assert len(token) == 16
    except (ValueError, AssertionError, KeyError):
        raise ProbeError("there is no usable local token for this robot") from None
    return (robot_address(args.ip or device.get("ip", "")), args.port), token


def read_properties(address, token, wanted, timeout):
    """{(siid, piid): reply item}. Small batches; texts one at a time, as they can be long."""
    numbers = [p for p in wanted if p["format"] != "string"]
    groups = [numbers[i : i + BATCH] for i in range(0, len(numbers), BATCH)]
    groups += [[p] for p in wanted if p["format"] == "string"]
    results, silent = {}, 0
    while groups:
        group = groups.pop(0)
        params = [{"did": f"{p['siid']}.{p['piid']}", "siid": p["siid"], "piid": p["piid"]} for p in group]
        try:
            for item in robot_request(address, token, "get_properties", params, timeout=timeout):
                results[item["siid"], item["piid"]] = item
            silent = 0
        except ProbeError as error:
            # Only silence counts: an error answer for one property says the robot is there.
            silent = silent + 1 if str(error) == "no reply from the robot" else 0
            if silent >= 4:
                if not results:
                    raise ProbeError(f"{error}. Check the IP, the Wi-Fi network and `find`") from None
                print("the robot stopped answering; showing what arrived")
                break
            if len(group) > 1:
                groups[:0] = [[p] for p in group]
        except (KeyError, TypeError):
            raise ProbeError("unexpected reply content") from None
    return results


def shown(prop, value):
    if prop.get("values") and str(value) in prop["values"]:
        return f"{value} ({prop['values'][str(value)].strip()})"
    if isinstance(value, str):
        # Account and device ids and serial numbers are long digit runs: keep them off the screen.
        value = re.sub(r"\d{6,}(?=/)|(?<=/)\d{6,}", "<id>", value)
        if prop["name"].endswith(("serial-number", "serial-no")):
            value = "(hidden)"
        return repr(value if len(value) <= 600 else value[:600] + "…")
    unit = {"percentage": " %", "seconds": " s", "minutes": " min", "hours": " h"}.get(prop.get("unit"), "")
    return f"{value}{unit}"


def cmd_read(args):
    device = pick_device(args)
    address, token = robot_target(args, device)
    print(f"Robot {device['name']!r} at {address[0]}:{address[1]} (local network, read only)")
    try:
        info = robot_request(address, token, "miIO.info", [], timeout=args.timeout)
        print(f"miIO.info: model={info.get('model')} firmware={info.get('fw_ver')} hardware={info.get('hw_ver')}")
    except (ProbeError, AttributeError) as error:
        print(f"miIO.info: {error}")
    wanted = [p for p in load_model()["properties"] if "r" in p["access"] or "n" in p["access"]]
    results = read_properties(address, token, wanted, args.timeout)
    answered, report = 0, {}
    for prop in wanted:
        item = results.get((prop["siid"], prop["piid"]))
        label = f"{prop['siid']:>2}.{prop['piid']:<3} {prop['name']}"
        if item and item.get("code") == 0 and "value" in item:
            answered += 1
            report[f"{prop['siid']}.{prop['piid']}"] = item["value"]
            print(f"{label:<55} {shown(prop, item['value'])}")
        else:
            code = item.get("code") if item else "no reply"
            print(f"{label:<55} -  (code {code if isinstance(code, int) else 'none'})")
    write_private(args.private, "read.json", report)
    print(f"\n{answered} of {len(wanted)} properties answered. Raw values in private/read.json.")
    if not answered:
        raise ProbeError("the robot returned no property")


# ------------------------------------------------------------------------ map

def map_key(model, did):
    short = model[-16:].encode()
    return hashlib.md5(miio.encrypt(short, MAP_IV, short + did.encode())).digest()


def decode_map(blob, model, did):
    """The map as a dict. Raises ValueError when it is not the version 2 JSON envelope."""
    envelope = json.loads(blob)
    if not isinstance(envelope, dict) or envelope.get("version") != 2:
        raise ValueError("not a version 2 envelope")
    plain = miio.decrypt(map_key(model, did), MAP_IV, base64.b64decode(envelope["data"]))
    inflater = zlib.decompressobj()
    data = inflater.decompress(plain, 30 * 1024 * 1024)
    if inflater.unconsumed_tail:
        raise ValueError("map too large")
    result = json.loads(data)
    if not isinstance(result, dict):
        raise ValueError("not a map object")
    return result


def describe_blob(blob):
    if blob.startswith(b"\x89PNG"):
        return "a PNG picture"
    if blob[:2] in (b"\x78\x9c", b"\x78\x01", b"\x78\xda"):
        return "zlib data"
    try:
        value = json.loads(blob)
        return f"JSON with keys {sorted(value)}" if isinstance(value, dict) else "JSON"
    except ValueError:
        pass
    if re.fullmatch(rb"[A-Za-z0-9+/_=,\s-]+", blob[:2000]):
        return "base64 text (the Dreame or Viomi style, not what was expected)"
    return "unknown binary data (maybe the ijai/AES-ECB style)"


def map_picture(data):
    """A PNG of the grid: 0 outside, 1-2 floor, 3-63 rooms, above that walls."""
    width, height = int(data["width"]), int(data["height"])
    if not (0 < width <= 4096 and 0 < height <= 4096):
        raise ValueError("unexpected map size")
    cells = zlib.decompressobj().decompress(base64.b64decode(data["map_data"]), width * height)
    if len(cells) != width * height:
        raise ValueError("short map grid")
    rooms = ((171, 199, 248), (249, 224, 125), (184, 217, 141), (255, 190, 170), (214, 190, 235), (170, 225, 205))
    colours = [(255, 255, 255), (200, 200, 200), (200, 200, 200)]
    colours += [rooms[v % len(rooms)] for v in range(3, 64)] + [(80, 90, 100)] * 192
    palette = bytes(c for colour in colours for c in colour)
    # Robot y grows upwards, picture rows downwards.
    lines = b"".join(b"\x00" + cells[y * width : (y + 1) * width] for y in reversed(range(height)))

    def chunk(kind, body):
        return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 3, 0, 0, 0))
            + chunk(b"PLTE", palette) + chunk(b"IDAT", zlib.compress(lines)) + chunk(b"IEND", b""))


def object_names(args, cloud, device):
    """Where the map may be, best source first: the robot, the cloud history, the usual names."""
    names = []

    def add(value):
        if isinstance(value, str) and value.startswith(("{", "[")):
            try:
                value = json.loads(value)
            except ValueError:
                return
        if isinstance(value, dict):
            entries = value.get("map_array")
            if isinstance(entries, list):
                for entry in sorted((e for e in entries if isinstance(e, dict)),
                                    key=lambda e: not e.get("is_current")):
                    add(entry.get("obj_name"))
            else:
                add(value.get("obj_name") or value.get("value"))
        elif isinstance(value, list):
            for entry in value:
                add(entry)
        elif isinstance(value, str) and re.fullmatch(r"[\w.-]+(/[\w.-]+)+(,[\w.-]+)?", value):
            name = value.partition(",")[0]
            if name not in names:
                names.append(name)

    try:
        address, token = robot_target(args, device)
        wanted = [{"siid": 10, "piid": p, "format": "string"} for p in (5, 1)]
        results = read_properties(address, token, wanted, args.timeout)
        for key in ((10, 5), (10, 1)):
            add(results.get(key, {}).get("value"))
        print(f"object names from the robot: {len(names)}")
    except ProbeError as error:
        print(f"the robot gave no map name: {error}")
    before = len(names)
    uid = device.get("owner_uid") or cloud.session["userId"]
    for key, kind in (("10.1", "prop"), ("10.1", "event")):
        try:
            history = cloud.call(device["region"], "/user/get_user_device_data", {
                "uid": uid, "did": device["did"], "time_start": 0, "time_end": 9999999999,
                "limit": 3, "key": key, "type": kind})
            for entry in history or []:
                add(entry.get("value"))
        except (ProbeError, TimeoutError, AttributeError) as error:
            print(f"cloud history ({kind}): {str(error) or 'timeout'}")
    print(f"object names added by the cloud history: {len(names) - before}")
    for slot in ("0", "1", "2"):
        add(f"{uid}/{device['did']}/{slot}")
    return names


def cmd_map(args):
    device = pick_device(args)
    cloud = Cloud(args.private)
    downloaded = 0
    for number, name in enumerate(object_names(args, cloud, device)):
        label = f"object {number} (slot {name.rsplit('/', 1)[-1]!r})"
        blob, problems = None, []
        for path in ("/v2/home/get_interim_file_url_pro", "/v2/home/get_interim_file_url"):
            try:
                url = cloud.call(device["region"], path, {"obj_name": name})["url"]
                # No cookies: the file server never sees the session.
                status, body = fetch(url, timeout=30)
                if status != 200 or not body:
                    problems.append(f"HTTP {status}")
                    continue
                blob = body
                print(f"{label}: {len(blob)} bytes through {path}")
                break
            except (ProbeError, TimeoutError) as error:
                problems.append(str(error) or "timeout")
            except (KeyError, TypeError):
                problems.append(f"{path}: no address returned")
        if blob is None:
            print(f"{label}: not available ({'; '.join(problems)})")
            continue
        downloaded += 1
        write_private(args.private, f"map-{number}.bin", blob)
        try:
            data = decode_map(blob, device["model"], device["did"])
        except (ValueError, KeyError, TypeError, zlib.error):
            print(f"{label}: could not be decoded. It looks like {describe_blob(blob)}. Saved in private/.")
            continue
        write_private(args.private, "map.json", data)
        rooms = data.get("map_room_info")
        print(f"{label}: DECODED. version 2 envelope, AES-128-CBC, zlib, JSON.")
        print(f"  size {data.get('width')}x{data.get('height')}, {data.get('resolution')} mm per cell, "
              f"rooms listed: {len(rooms) if isinstance(rooms, list) else 0}")
        print(f"  keys: {', '.join(sorted(data))}")
        try:
            write_private(args.private, "map.png", map_picture(data))
            print("  picture: private/map.png   data: private/map.json")
        except (ValueError, KeyError, TypeError, zlib.error):
            print("  data: private/map.json (the grid could not be drawn)")
        return
    raise ProbeError("no map object could be " + ("decoded" if downloaded else "downloaded"))


# ----------------------------------------------------------------------- main

def main(argv=None):
    parser = argparse.ArgumentParser(description="Read-only probe for the Xiaomi H50 Pro.")
    parser.add_argument("command", choices=("login", "find", "read", "map"))
    parser.add_argument("--private", default=os.path.join(os.path.dirname(HERE), "private"),
                        help="folder for the session and the token (default: ./private)")
    parser.add_argument("--region", choices=REGIONS, help="find: ask only this region")
    parser.add_argument("--name", help="read/map: which robot, if the account has several")
    parser.add_argument("--ip", help="read/map: the robot's address, instead of the one the cloud knows")
    parser.add_argument("--port", type=int, default=miio.PORT, help=argparse.SUPPRESS)
    parser.add_argument("--timeout", type=float, default=3.0, help="seconds to wait for the robot")
    parser.add_argument("--poll-pause", type=float, default=2.0, help=argparse.SUPPRESS)
    args = parser.parse_args(argv)
    os.umask(0o077)
    commands = {"login": cmd_login, "find": cmd_find, "read": cmd_read, "map": cmd_map}
    try:
        commands[args.command](args)
    except ProbeError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1
    except TimeoutError:
        print("Error: timeout", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    except Exception as error:  # noqa: BLE001 - a traceback could show a URL or a session
        line = error.__traceback__
        while line.tb_next:
            line = line.tb_next
        print(f"Error: unexpected {type(error).__name__} (probe.py line {line.tb_lineno})", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
