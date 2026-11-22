"""Fetch one source over HTTP, using its ETag so unchanged content costs a 304 and no body."""

from dataclasses import dataclass
from typing import Literal

import httpx

USER_AGENT = "driftline-collector/0.1"


@dataclass(frozen=True)
class FetchResult:
    outcome: Literal["not_modified", "ok", "error"]
    status: int | None = None
    etag: str | None = None
    body: bytes = b""
    error: str | None = None


def fetch(client: httpx.Client, url: str, etag: str | None, max_bytes: int) -> FetchResult:
    headers = {"User-Agent": USER_AGENT}
    if etag:
        headers["If-None-Match"] = etag
    try:
        with client.stream("GET", url, headers=headers, follow_redirects=True) as response:
            if response.status_code == 304:
                return FetchResult("not_modified", status=304, etag=etag)
            if response.status_code != 200:
                return FetchResult("error", status=response.status_code, error=f"HTTP {response.status_code}")
            declared = response.headers.get("Content-Length")
            if declared and declared.isdigit() and int(declared) > max_bytes:
                return FetchResult("error", status=200, error=f"body is {declared} bytes, over {max_bytes}")
            chunks: list[bytes] = []
            size = 0
            for chunk in response.iter_bytes():
                size += len(chunk)
                if size > max_bytes:
                    return FetchResult("error", status=200, error=f"body over {max_bytes} bytes")
                chunks.append(chunk)
            return FetchResult("ok", status=200, etag=response.headers.get("ETag"), body=b"".join(chunks))
    except httpx.HTTPError as exc:
        return FetchResult("error", error=f"{type(exc).__name__}: {exc}"[:500])
