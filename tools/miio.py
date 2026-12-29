"""AES-128-CBC and the miio packet format. No network code in this file.

Standard library only. The AES implementation is ours, checked against the FIPS-197 and
NIST SP 800-38A vectors (tests/test_probe.py). It is not constant time: it is meant for a
robot on the home network and for the user's own map file.

Packet format: https://github.com/OpenMiHome/mihome-binary-protocol (doc/PROTOCOL.md).
"""
import hashlib
import struct


def _xtime(a):
    return ((a << 1) ^ (0x1B if a & 0x80 else 0)) & 0xFF


def _mul(a, b):
    result = 0
    while b:
        if b & 1:
            result ^= a
        a, b = _xtime(a), b >> 1
    return result


def _make_tables():
    inverse = [0] * 256
    for a in range(1, 256):
        for b in range(1, 256):
            if _mul(a, b) == 1:
                inverse[a] = b
                break
    sbox = []
    for a in range(256):
        b = inverse[a]
        x = b
        for shift in range(1, 5):
            x ^= ((b << shift) | (b >> (8 - shift))) & 0xFF
        sbox.append(x ^ 0x63)
    inv_sbox = [0] * 256
    for i, v in enumerate(sbox):
        inv_sbox[v] = i

    def table(box, factors):
        words = [int.from_bytes(bytes(_mul(box[x], f) for f in factors), "big") for x in range(256)]
        return [[((w >> (8 * n)) | (w << (32 - 8 * n))) & 0xFFFFFFFF for w in words] for n in range(4)]

    return sbox, inv_sbox, table(sbox, (2, 1, 1, 3)), table(inv_sbox, (14, 9, 13, 11))


_SBOX, _INV_SBOX, _TE, _TD = _make_tables()


def _round_keys(key):
    if len(key) != 16:
        raise ValueError("AES-128 needs a 16-byte key")
    words = list(struct.unpack(">4I", key))
    rcon = 1
    for i in range(4, 44):
        t = words[i - 1]
        if i % 4 == 0:
            t = ((t << 8) | (t >> 24)) & 0xFFFFFFFF
            t = int.from_bytes(bytes(_SBOX[b] for b in t.to_bytes(4, "big")), "big") ^ (rcon << 24)
            rcon = _xtime(rcon)
        words.append(words[i - 4] ^ t)
    return words


def _inverse_round_keys(words):
    def inv_mix(w):
        a, b, c, d = w.to_bytes(4, "big")
        return _TD[0][_SBOX[a]] ^ _TD[1][_SBOX[b]] ^ _TD[2][_SBOX[c]] ^ _TD[3][_SBOX[d]]

    keys = []
    for r in range(10, -1, -1):
        chunk = words[4 * r : 4 * r + 4]
        keys.extend(chunk if r in (0, 10) else [inv_mix(w) for w in chunk])
    return keys


def _block(block, keys, tables, box, step):
    """One AES block. step is 1 to encrypt and 3 (that is, -1) to decrypt."""
    t0, t1, t2, t3 = tables
    s = [w ^ k for w, k in zip(struct.unpack(">4I", block), keys)]
    for r in range(4, 40, 4):
        s = [
            t0[s[i] >> 24] ^ t1[(s[(i + step) & 3] >> 16) & 0xFF] ^ t2[(s[(i + 2) & 3] >> 8) & 0xFF]
            ^ t3[s[(i + 3 * step) & 3] & 0xFF] ^ keys[r + i]
            for i in range(4)
        ]
    return struct.pack(">4I", *(
        (box[s[i] >> 24] << 24 | box[(s[(i + step) & 3] >> 16) & 0xFF] << 16
         | box[(s[(i + 2) & 3] >> 8) & 0xFF] << 8 | box[s[(i + 3 * step) & 3] & 0xFF]) ^ keys[40 + i]
        for i in range(4)
    ))


def cbc_encrypt_raw(key, iv, data):
    keys, previous, out = _round_keys(key), iv, bytearray()
    for n in range(0, len(data), 16):
        previous = _block(bytes(a ^ b for a, b in zip(data[n : n + 16], previous)), keys, _TE, _SBOX, 1)
        out += previous
    return bytes(out)


def cbc_decrypt_raw(key, iv, data):
    if len(data) % 16:
        raise ValueError("ciphertext is not a multiple of 16 bytes")
    keys, previous, out = _inverse_round_keys(_round_keys(key)), iv, bytearray()
    for n in range(0, len(data), 16):
        chunk = data[n : n + 16]
        out += bytes(a ^ b for a, b in zip(_block(chunk, keys, _TD, _INV_SBOX, 3), previous))
        previous = chunk
    return bytes(out)


def encrypt(key, iv, data):
    """AES-128-CBC with PKCS#7 padding."""
    pad = 16 - len(data) % 16
    return cbc_encrypt_raw(key, iv, data + bytes([pad]) * pad)


def decrypt(key, iv, data):
    plain = cbc_decrypt_raw(key, iv, data)
    pad = plain[-1] if plain else 0
    if not 1 <= pad <= 16 or plain[-pad:] != bytes([pad]) * pad:
        raise ValueError("bad padding (wrong key?)")
    return plain[:-pad]


PORT = 54321
MAGIC = b"\x21\x31"
HEADER_SIZE = 32
HELLO = MAGIC + b"\x00\x20" + b"\xff" * 28


def token_key_iv(token):
    key = hashlib.md5(token).digest()
    return key, hashlib.md5(key + token).digest()


def encode(token, device_id, stamp, payload):
    """A data packet: header, MD5(header + token + body), encrypted body."""
    body = encrypt(*token_key_iv(token), payload)
    header = MAGIC + struct.pack(">H", HEADER_SIZE + len(body)) + bytes(4) + device_id + struct.pack(">I", stamp)
    return header + hashlib.md5(header + token + body).digest() + body


def decode(token, packet):
    """The decrypted payload of a data packet, after checking its length and checksum."""
    if len(packet) <= HEADER_SIZE or packet[:2] != MAGIC or struct.unpack(">H", packet[2:4])[0] != len(packet):
        raise ValueError("bad packet")
    if hashlib.md5(packet[:16] + token + packet[32:]).digest() != packet[16:32]:
        raise ValueError("bad checksum (wrong token?)")
    return decrypt(*token_key_iv(token), packet[32:])
