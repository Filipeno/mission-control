"""Usage view for Mission Control (PC side). Stdlib only, usable with ``python -I``.

The usage guard (a separate PC-side job) keeps ``D:\\ai-hub\\state\\usage-guard.json``: Claude 5-hour / weekly limits, one
row per running chat (context %, model, flags), its settings, the connector catalog and an event feed. This module

* ``python -I mc_usage.py snapshot``  prints that file as one JSON object for mc-pc to send to mc-pi. Every time is
  converted to unix seconds here, so the Pi (Python 3.10, where ``fromisoformat`` cannot read a trailing ``Z``) never
  parses ISO text. A missing / unreadable file gives ``{"exists": false, ...}`` (nothing is invented).
* ``python -I mc_usage.py settings-write``  applies a settings patch from the phone (JSON in env ``MC_ITEM``).

Settings are the ONLY part the phone may change. The write is read-modify-write: the file is read again right before
writing, only the keys in ``SETTINGS_KEYS`` change (unknown keys, ``limits``, ``sessions``, ``events`` ... stay as the
guard wrote them), the new file goes next to the old one and replaces it with ``os.replace`` (atomic; retried a few
times because the guard may hold the file open on Windows). A missing file is an error: this module never creates it.
"""
import json
import os
import re
import sys
import tempfile
import time
from datetime import datetime
from pathlib import Path

HUB = Path(os.environ.get("MC_HUB", r"D:\ai-hub"))
SETTINGS_KEYS = ("auto_handoff", "ctx_warn_pct", "opus_block", "opus_allowed_sessions", "limit_warn_5h", "limit_warn_7d")
SID_OK = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
MAX_SESSIONS, MAX_EVENTS, MAX_CATALOG, MAX_ALLOWED = 60, 60, 80, 100


def guard_path(hub=None):
    return Path(os.environ.get("MC_USAGE_FILE") or (Path(hub or HUB) / "state" / "usage-guard.json"))


def _read_json(path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return None


def to_epoch(v):
    """Unix seconds from an epoch (seconds or milliseconds), a numeric string or an ISO time (``Z``, offset or naive =
    local time). None when it is none of those."""
    if isinstance(v, bool) or v is None:
        return None
    if isinstance(v, (int, float)):
        x = float(v)
    elif isinstance(v, str):
        s = v.strip()
        if not s:
            return None
        try:
            x = float(s)
        except ValueError:
            s = s[:-1] + "+00:00" if s[-1:] in "zZ" else s
            s = re.sub(r"(\.\d{6})\d+", r"\1", s)          # Python 3.10: at most 6 fraction digits
            try:
                return datetime.fromisoformat(s).timestamp()
            except ValueError:
                return None
    else:
        return None
    if x != x or x in (float("inf"), float("-inf")) or x <= 0:
        return None
    return x / 1000.0 if x > 1e11 else x                  # milliseconds -> seconds


def _num(v):
    return float(v) if isinstance(v, (int, float)) and not isinstance(v, bool) and v == v else None


def _text(v, n):
    return None if v is None else str(v)[:n]


def clean_settings(s):
    """The six known settings, malformed values dropped (the key is then simply absent)."""
    out = {}
    if not isinstance(s, dict):
        return out
    for k in ("auto_handoff", "opus_block"):
        if isinstance(s.get(k), bool):
            out[k] = s[k]
    for k in ("ctx_warn_pct", "limit_warn_5h", "limit_warn_7d"):
        n = _num(s.get(k))
        if n is not None and 1 <= n <= 100:
            out[k] = int(round(n))
    if isinstance(s.get("opus_allowed_sessions"), list):
        out["opus_allowed_sessions"] = [str(x)[:64] for x in s["opus_allowed_sessions"] if isinstance(x, str)][:MAX_ALLOWED]
    return out


def clean_snapshot(raw, mtime=None, now=None):
    """The guard file as the Pi wants it: times in unix seconds, sizes capped. None when [raw] is not an object."""
    now = time.time() if now is None else now
    if not isinstance(raw, dict):
        return None
    lim = raw.get("limits") if isinstance(raw.get("limits"), dict) else {}
    sessions = []
    for s in (raw.get("sessions") if isinstance(raw.get("sessions"), list) else [])[:MAX_SESSIONS]:
        if not isinstance(s, dict) or not isinstance(s.get("id"), str) or not s["id"]:
            continue
        sessions.append({
            "id": s["id"][:80], "title": _text(s.get("title"), 120) or "", "cwd": _text(s.get("cwd"), 200) or "",
            "model": _text(s.get("model"), 60) or "", "context_pct": _num(s.get("context_pct")),
            "turns": int(_num(s.get("turns")) or 0), "opus": s.get("opus") is True,
            "flags": [str(f)[:20] for f in (s.get("flags") if isinstance(s.get("flags"), list) else [])[:6]],
            "suggest": _text(s.get("suggest"), 20) or "none", "updated": to_epoch(s.get("updated")),
        })
    conn = raw.get("connectors") if isinstance(raw.get("connectors"), dict) else {}
    catalog = []
    for c in (conn.get("catalog") if isinstance(conn.get("catalog"), list) else [])[:MAX_CATALOG]:
        if isinstance(c, dict) and isinstance(c.get("name"), str) and c["name"]:
            catalog.append({"name": c["name"][:60], "id": _text(c.get("id"), 80) or "", "tools": int(_num(c.get("tools")) or 0),
                            "group": _text(c.get("group"), 30) or "", "blurb": _text(c.get("blurb"), 160) or "",
                            "default_on": c.get("default_on") is True})
    events = []
    for e in (raw.get("events") if isinstance(raw.get("events"), list) else [])[-MAX_EVENTS:]:
        if isinstance(e, dict):
            at = to_epoch(e.get("at"))
            if at:
                events.append({"at": at, "session": _text(e.get("session"), 80) or "", "kind": _text(e.get("kind"), 12) or "",
                               "text": _text(e.get("text"), 200) or ""})
    return {
        "exists": True, "at": now, "updated": to_epoch(raw.get("updated")) or mtime,
        "limits": {"five_hour_pct": _num(lim.get("five_hour_pct")), "seven_day_pct": _num(lim.get("seven_day_pct")),
                   "five_hour_resets": to_epoch(lim.get("five_hour_resets")), "seven_day_resets": to_epoch(lim.get("seven_day_resets"))},
        "sessions": sessions, "settings": clean_settings(raw.get("settings")),
        "connectors": {"always_on": [x[:60] for x in (conn.get("always_on") if isinstance(conn.get("always_on"), list) else [])[:80]
                                     if isinstance(x, str)], "catalog": catalog},
        "events": events,
    }


def snapshot(path=None, now=None):
    p = Path(path) if path else guard_path()
    now = time.time() if now is None else now
    try:
        mtime = p.stat().st_mtime
    except OSError:
        return {"exists": False, "at": now}
    s = clean_snapshot(_read_json(p), mtime, now)
    return s if s else {"exists": False, "at": now, "detail": "usage-guard.json is not readable"}


# ------------------------------------------------------------------ settings write

def _patch_values(patch):
    """Validated changes from the phone: {key: value} plus opus_allowed_add / opus_allowed_remove. ValueError when bad."""
    if not isinstance(patch, dict):
        raise ValueError("patch must be an object")
    out = {}
    for k, v in patch.items():
        if k in ("auto_handoff", "opus_block"):
            if not isinstance(v, bool):
                raise ValueError(f"{k} must be true or false")
            out[k] = v
        elif k in ("ctx_warn_pct", "limit_warn_5h", "limit_warn_7d"):
            n = _num(v)
            if n is None or not 1 <= n <= 100:
                raise ValueError(f"{k} must be 1-100")
            out[k] = int(round(n))
        elif k in ("opus_allowed_sessions", "opus_allowed_add", "opus_allowed_remove"):
            if not isinstance(v, list) or len(v) > MAX_ALLOWED or not all(isinstance(x, str) and SID_OK.match(x) for x in v):
                raise ValueError(f"{k} must be a list of session ids")
            out[k] = list(dict.fromkeys(v))
        else:
            raise ValueError(f"unknown setting: {str(k)[:30]}")
    if not out:
        raise ValueError("nothing to change")
    return out


def _replace(tmp, dst, tries=6):
    for i in range(tries):
        try:
            os.replace(tmp, dst)
            return
        except PermissionError:
            if i == tries - 1:
                raise
            time.sleep(0.15)


def apply_settings(patch, path=None):
    """Read-modify-write of ``settings`` in the guard file. Returns the new settings; raises ValueError / OSError."""
    p = Path(path) if path else guard_path()
    change = _patch_values(patch)
    if not p.is_file():
        raise ValueError("usage-guard.json does not exist yet (the guard has not run)")
    raw = _read_json(p)                                       # read as late as possible: the guard writes this file too
    if not isinstance(raw, dict):
        raise ValueError("usage-guard.json is not readable")
    st = raw.get("settings")
    st = dict(st) if isinstance(st, dict) else {}
    for k in SETTINGS_KEYS:
        if k in change:
            st[k] = change[k]
    if "opus_allowed_add" in change or "opus_allowed_remove" in change:
        allowed = list(st.get("opus_allowed_sessions") or []) if isinstance(st.get("opus_allowed_sessions"), list) else []
        allowed = [x for x in allowed if x not in change.get("opus_allowed_remove", [])]
        allowed += [x for x in change.get("opus_allowed_add", []) if x not in allowed]
        st["opus_allowed_sessions"] = allowed[-MAX_ALLOWED:]
    raw["settings"] = st
    fd, tmp = tempfile.mkstemp(prefix=".usage-guard.", suffix=".tmp", dir=str(p.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as f:
            json.dump(raw, f, ensure_ascii=False, indent=2)
            f.write("\n")
        _replace(tmp, p)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise
    return clean_settings(st)


def main(argv):
    if len(argv) > 1 and argv[1] == "settings-write":          # patch JSON in env MC_ITEM (mc-pc, from the phone)
        try:
            print(json.dumps({"ok": True, "settings": apply_settings(json.loads(os.environ.get("MC_ITEM", "")))}))
        except (ValueError, OSError) as e:
            print(json.dumps({"ok": False, "detail": str(e)[:200]}))
        return
    print(json.dumps(snapshot(), ensure_ascii=False))


if __name__ == "__main__":
    main(sys.argv)
