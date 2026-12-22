"""Signed writes (security audit S2b / S8).

Every write the app makes (any method but GET / HEAD / OPTIONS sent with an app login token) carries a signature by
the phone's tap key (ECDSA P-256 in the Android KeyStore, no prompt) over

    mc-req-v1\\n<METHOD>\\n<path?query as sent>\\n<sha256 hex of the body>\\n<unix ts>\\n<nonce>

in X-MC-Key (key fingerprint), X-MC-Ts, X-MC-Nonce and X-MC-Sig. So a stolen app token or login password alone
changes nothing. The PC helper's and a host's own tokens are separate credentials and are not affected.

Which keys count is decided on the Pi: the owner allows the first one with the CLI (mcpi.py tap-key-allow); later
ones may also be added by a request signed with an allowed key. Modes: "accept" (rollout: a request signed by an
allowed key is checked, unsigned ones still pass) and "enforce". No file = accept with no keys; a file that cannot
be read = enforce with no keys (fail closed). Turning enforcement on also leaves a tap-enforced file, so deleting a
damaged allowlist (the way to recover) does not quietly turn enforcement off.
"""
import base64
import binascii
import hashlib
import json
import os
import re
import tempfile
import threading
import time
from pathlib import Path

import p256

SAFE_METHODS = ("GET", "HEAD", "OPTIONS")
# Writes that cannot be signed (no key yet) or change nothing that runs. /api/tap-keys checks the signature itself:
# unsigned, it only files a request the owner has to allow on the Pi.
EXEMPT = {("POST", "/api/login"), ("POST", "/api/logout"), ("POST", "/api/push/register"),
          ("POST", "/api/push/unregister"), ("POST", "/api/tap-keys")}
MAX_SKEW = 300                       # seconds a signed request stays usable
MAX_BODY = 26 * 1024 * 1024          # the largest upload (launch_hub.MAX_UPLOAD) plus overhead
MAX_KEYS, MAX_PENDING = 8, 10
NONCE_RE = re.compile(r"[A-Za-z0-9_-]{16,64}")
FP_RE = re.compile(r"[0-9A-F]{4}(-[0-9A-F]{4}){4}")

ENFORCED = "tap-enforced"
RECOVER = ("Delete it and allow the key again. Enforcement stays on if it was on; check tap-status, and run "
           "tap-enforce on if it says accept.")
UNSIGNED = ("This must be signed by the phone's approval key. Update Mission Control, "
            "then allow the key on the Pi (Settings, Approval key).")


class BadSignature(Exception):
    pass


def fingerprint(der: bytes) -> str:
    """What the phone, the Pi and the PC installer show: 80 bits of SHA-256 over the key."""
    h = hashlib.sha256(der).hexdigest()[:20].upper()
    return "-".join(h[i:i + 4] for i in range(0, 20, 4))


def parse_key(spki_b64: str):
    """(der, fingerprint) of a base64 P-256 public key; ValueError otherwise."""
    try:
        der = base64.b64decode(str(spki_b64).strip(), validate=True)
    except binascii.Error:
        raise ValueError("not base64") from None
    p256.public_point(der)
    return der, fingerprint(der)


def request_message(method: str, target: str, body_sha256: str, ts: int, nonce: str) -> bytes:
    return f"mc-req-v1\n{method}\n{target}\n{body_sha256}\n{ts}\n{nonce}".encode("utf-8")


class TapKeys:
    """The allowlist (tap-keys.json) and the used nonces (tap-nonces.json). Read on every use, so the CLI and the
    running server see each other's changes without a restart."""

    def __init__(self, state_dir):
        self.dir = Path(state_dir)
        self.lock = threading.Lock()

    # ------------------------------------------------------------ files

    def _write(self, name: str, obj) -> None:
        self.dir.mkdir(parents=True, exist_ok=True)
        tmp = self.dir / (name + ".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(obj, f)
        tmp.replace(self.dir / name)

    def load(self) -> dict:
        d = self._read()
        if (self.dir / ENFORCED).exists():
            d["mode"] = "enforce"
        return d

    def _read(self) -> dict:
        try:
            text = (self.dir / "tap-keys.json").read_text(encoding="utf-8")
        except FileNotFoundError:
            return {"mode": "accept", "keys": {}, "pending": {}}
        except (OSError, UnicodeError):
            return self._broken()
        try:
            d = json.loads(text)
            keys = {str(fp): {"spki": str(k["spki"]), "name": str(k.get("name", ""))[:40], "added": k.get("added")}
                    for fp, k in d["keys"].items()}
            pending = {str(fp): dict(k) for fp, k in d.get("pending", {}).items()}
            if d["mode"] not in ("accept", "enforce") or any(parse_key(k["spki"])[1] != fp for fp, k in keys.items()):
                return self._broken()
        except (ValueError, TypeError, KeyError, AttributeError):
            return self._broken()
        return {"mode": d["mode"], "keys": keys, "pending": pending}

    @staticmethod
    def _broken() -> dict:
        return {"mode": "enforce", "keys": {}, "pending": {}, "broken": True}

    def _nonces(self) -> dict:
        try:
            d = json.loads((self.dir / "tap-nonces.json").read_text(encoding="utf-8"))
            return {"last_ok": d.get("last_ok"), "seen": {str(k): float(v) for k, v in d["seen"].items()}}
        except FileNotFoundError:
            return {"last_ok": None, "seen": {}}

    # ------------------------------------------------------------ keys

    def _change(self, fn):
        with self.lock:
            d = self.load()
            if d.get("broken"):
                raise ValueError(f"{self.dir / 'tap-keys.json'} is damaged. {RECOVER}")
            out = fn(d)
            self._write("tap-keys.json", d)
            return out

    def propose(self, spki_b64: str, name: str, owner: str) -> str:
        """An unsigned request to allow a key: it waits until the owner allows it. One per login."""
        der, fp = parse_key(spki_b64)

        def add(d):
            if fp in d["keys"]:
                return fp
            for k in [k for k, v in d["pending"].items() if v.get("owner") == owner]:
                del d["pending"][k]
            while len(d["pending"]) >= MAX_PENDING:
                del d["pending"][min(d["pending"], key=lambda k: d["pending"][k].get("added") or 0)]
            d["pending"][fp] = {"spki": base64.b64encode(der).decode(), "name": str(name)[:40],
                                "added": time.time(), "owner": owner}
            return fp
        return self._change(add)

    def enrol(self, spki_b64: str, name: str) -> str:
        """Add a key directly: only for a request already signed by an allowed key."""
        der, fp = parse_key(spki_b64)

        def add(d):
            if fp not in d["keys"] and len(d["keys"]) >= MAX_KEYS:
                raise ValueError("too many approval keys; remove one on the Pi first")
            d["keys"][fp] = {"spki": base64.b64encode(der).decode(), "name": str(name)[:40], "added": time.time()}
            d["pending"].pop(fp, None)
            return fp
        return self._change(add)

    def allow(self, fp: str) -> None:
        """The owner's CLI: allow a waiting key."""
        def move(d):
            k = d["pending"].get(fp)
            if not k or parse_key(k.get("spki"))[1] != fp:
                raise ValueError("no waiting key with that fingerprint (see tap-key-list)")
            del d["pending"][fp]
            d["keys"][fp] = {"spki": k["spki"], "name": k.get("name", ""), "added": time.time()}
        self._change(move)

    def remove(self, fp: str) -> bool:
        def drop(d):
            return (d["keys"].pop(fp, None) is not None) | (d["pending"].pop(fp, None) is not None)
        return bool(self._change(drop))

    def set_enforce(self, on: bool) -> None:
        def put(d):
            if on and not d["keys"]:
                raise ValueError("no key is allowed yet: enforcing now would refuse every write from the app")
            d["mode"] = "enforce" if on else "accept"
            if on:
                self._write(ENFORCED, {})
        self._change(put)
        if not on:
            (self.dir / ENFORCED).unlink(missing_ok=True)

    def status(self, fp: str) -> str:
        d = self.load()
        return "enrolled" if fp in d["keys"] else "pending" if fp in d["pending"] else "unknown"

    def last_ok(self):
        try:
            return self._nonces()["last_ok"]
        except (ValueError, TypeError, KeyError, AttributeError, OSError):
            return None

    # ------------------------------------------------------------ requests

    def check(self, d: dict, method: str, target: str, body_sha256: str, headers) -> str:
        """The allowed key's fingerprint if this request is signed by it, "" if it carries no signature of an
        allowed key; BadSignature if it claims one and does not check out. d is load()'s result."""
        fp = headers.get("x-mc-key", "")
        key = d["keys"].get(fp)
        if not key:
            return ""
        nonce, sig = headers.get("x-mc-nonce", ""), headers.get("x-mc-sig", "")
        try:
            ts = int(headers.get("x-mc-ts", ""))
            der = base64.b64decode(sig, validate=True)
        except (ValueError, binascii.Error):
            raise BadSignature("bad signature") from None
        if not NONCE_RE.fullmatch(nonce):
            raise BadSignature("bad signature")
        now = time.time()
        if abs(now - ts) > MAX_SKEW:
            raise BadSignature("signature too old: check the phone's and the Pi's clock")
        point = p256.public_point(base64.b64decode(key["spki"]))
        if not p256.verify(point, request_message(method, target, body_sha256, ts, nonce), der):
            raise BadSignature("bad signature")
        with self.lock:
            try:
                n = self._nonces()
            except (ValueError, TypeError, KeyError, AttributeError, OSError):
                raise BadSignature("the Pi cannot check for replays (tap-nonces.json is damaged: delete it)") from None
            if nonce in n["seen"]:
                raise BadSignature("this signed request was already used")
            seen = {k: t for k, t in n["seen"].items() if now - t < MAX_SKEW * 2}
            seen[nonce] = max(now, float(ts))
            self._write("tap-nonces.json", {"last_ok": now, "seen": seen})
        return fp


class SignedWrites:
    """Pure ASGI: refuses a write by an app login that is not signed (enforce) or is signed wrongly (always).
    scope["mc_tap_key"] is the fingerprint of the key that signed, when one did."""

    def __init__(self, app, keys: TapKeys, app_token):
        self.app, self.keys, self.app_token = app, keys, app_token

    async def __call__(self, scope, receive, send):
        from starlette.concurrency import run_in_threadpool
        from starlette.datastructures import Headers

        if scope.get("type") == "websocket":                  # no websocket API; never an unchecked door
            await send({"type": "websocket.close", "code": 1008})
            return
        method, path = scope.get("method"), scope.get("path")
        if scope.get("type") != "http" or method in SAFE_METHODS or \
                ((method, path) in EXEMPT and path != "/api/tap-keys"):
            await self.app(scope, receive, send)
            return
        headers = Headers(scope=scope)
        auth = headers.get("authorization", "")             # the same reading as the handlers'
        token = auth[7:] if auth.lower().startswith("bearer ") else ""
        if not self.app_token(token):
            await self.app(scope, receive, send)            # PC / host / no token: the handler's own check applies
            return

        async def refuse(status: int, text: str):
            body = json.dumps({"error": text}).encode()
            await send({"type": "http.response.start", "status": status,
                        "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]})
            await send({"type": "http.response.body", "body": body})

        with tempfile.SpooledTemporaryFile(max_size=1024 * 1024) as spool:
            digest, size = hashlib.sha256(), 0
            while True:
                m = await receive()
                if m["type"] == "http.disconnect":
                    return
                chunk = m.get("body", b"")
                size += len(chunk)
                if size > MAX_BODY:
                    await refuse(413, "too large")
                    return
                digest.update(chunk)
                spool.write(chunk)
                if not m.get("more_body"):
                    break
            raw = (scope.get("raw_path") or path.encode()).split(b"?")[0]
            query = scope.get("query_string") or b""
            target = (raw + (b"?" + query if query else b"")).decode("latin-1")
            state = self.keys.load()
            try:
                fp = await run_in_threadpool(self.keys.check, state, method, target, digest.hexdigest(), headers)
            except BadSignature as e:
                print(f"refused {method} {path}: {e}", flush=True)
                await refuse(403, str(e))
                return
            if fp:
                scope["mc_tap_key"] = fp
            elif state["mode"] == "enforce" and (method, path) not in EXEMPT:
                print(f"refused {method} {path}: not signed", flush=True)
                await refuse(403, UNSIGNED)
                return

            spool.seek(0)
            done = False

            async def replay():
                nonlocal done
                if done:
                    return await receive()
                chunk = spool.read(65536)
                done = spool.tell() >= size
                return {"type": "http.request", "body": chunk, "more_body": not done}

            await self.app(scope, replay, send)
