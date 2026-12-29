"""GzipJsonMiddleware: big JSON is compressed when asked, everything else passes through."""
import asyncio
import gzip

from mcpi import GzipJsonMiddleware


def run(body, ctype=b"application/json", accept=b"gzip", more=False):
    sent = []

    async def app(scope, receive, send):
        await send({"type": "http.response.start", "status": 200,
                    "headers": [(b"content-type", ctype), (b"content-length", str(len(body)).encode())]})
        await send({"type": "http.response.body", "body": body, "more_body": more})
        if more:
            await send({"type": "http.response.body", "body": b""})

    async def receive():
        return {"type": "http.request"}

    async def send(message):
        sent.append(message)

    asyncio.run(GzipJsonMiddleware(app)({"type": "http", "headers": [(b"accept-encoding", accept)]}, receive, send))
    return dict(sent[0]["headers"]), b"".join(m.get("body", b"") for m in sent[1:])


BIG = b'{"rows":"' + b"abc " * 2000 + b'"}'


def test_big_json_is_compressed():
    headers, body = run(BIG)
    assert headers[b"content-encoding"] == b"gzip"
    assert int(headers[b"content-length"]) == len(body) < len(BIG) // 5
    assert gzip.decompress(body) == BIG


def test_passes_through():
    for kwargs in (dict(body=b'{"a":1}'), dict(body=BIG, accept=b"identity"), dict(body=BIG, accept=b"gzip;q=0"),
                   dict(body=BIG, ctype=b"image/png"), dict(body=BIG, ctype=b"text/event-stream"), dict(body=BIG, more=True)):
        headers, body = run(**kwargs)
        assert b"content-encoding" not in headers
        assert body == kwargs["body"]
