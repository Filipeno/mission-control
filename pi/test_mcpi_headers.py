"""SecurityHeadersMiddleware stamps hardening headers, handler values win."""
import asyncio

from mcpi import SecurityHeadersMiddleware


def run(headers):
    sent = []

    async def app(scope, receive, send):
        await send({"type": "http.response.start", "status": 200, "headers": list(headers)})
        await send({"type": "http.response.body", "body": b"{}"})

    async def receive():
        return {"type": "http.request"}

    async def send(message):
        sent.append(message)

    asyncio.run(SecurityHeadersMiddleware(app)({"type": "http"}, receive, send))
    return {k.decode().lower(): v.decode() for k, v in sent[0]["headers"]}


def test_stamps_all_six():
    h = run([(b"content-type", b"application/json")])
    assert h["x-content-type-options"] == "nosniff"
    assert h["referrer-policy"] == "no-referrer"
    assert h["cache-control"] == "no-store"
    assert "camera=()" in h["permissions-policy"]
    assert "clipboard-write=(self)" in h["permissions-policy"]
    assert h["cross-origin-opener-policy"] == "same-origin"
    assert h["cross-origin-resource-policy"] == "same-origin"


def test_handler_cache_control_wins():
    h = run([(b"Cache-Control", b"private, max-age=60")])
    assert h["cache-control"] == "private, max-age=60"
    assert h["x-content-type-options"] == "nosniff"
