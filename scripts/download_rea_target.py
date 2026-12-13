#!/usr/bin/env python3
"""Download a public HTTPS REA target with redirect/IP/size/checksum guards."""
from __future__ import annotations
import argparse, hashlib, ipaddress, socket, sys, urllib.error, urllib.parse, urllib.request
from pathlib import Path

DEFAULT_MAX_BYTES = 2 * 1024 * 1024 * 1024
REDIRECT_CODES = {301, 302, 303, 307, 308}

def validate_public_https_url(url: str) -> str:
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password:
        raise ValueError("target URL must be credential-free HTTPS")
    if parsed.port not in (None, 443):
        raise ValueError("target URL must use HTTPS port 443")
    host = parsed.hostname.rstrip(".")
    try:
        addresses = [str(ipaddress.ip_address(host))]
    except ValueError:
        try:
            records = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
        except OSError as exc:
            raise ValueError(f"cannot resolve target host: {exc}") from exc
        addresses = sorted({record[4][0].split("%", 1)[0] for record in records})
    if not addresses:
        raise ValueError("target host resolved to no addresses")
    for address in addresses:
        if not ipaddress.ip_address(address).is_global:
            raise ValueError(f"target host resolves to a non-public address: {address}")
    return url

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def download(url: str, destination: Path, expected_sha256: str = "", max_bytes: int = DEFAULT_MAX_BYTES) -> tuple[str, int]:
    if expected_sha256 and (len(expected_sha256) != 64 or any(c not in "0123456789abcdefABCDEF" for c in expected_sha256)):
        raise ValueError("expected SHA-256 must be 64 hexadecimal characters")
    opener = urllib.request.build_opener(NoRedirect)
    current = url
    response = None
    for redirect_count in range(6):
        validate_public_https_url(current)
        request = urllib.request.Request(current, headers={"User-Agent": "REA-CI/1.0", "Accept": "*/*"})
        try:
            response = opener.open(request, timeout=45)
            break
        except urllib.error.HTTPError as exc:
            if exc.code not in REDIRECT_CODES or not exc.headers.get("Location") or redirect_count == 5:
                raise
            current = urllib.parse.urljoin(current, exc.headers["Location"])
            exc.close()
    if response is None:
        raise RuntimeError("target download did not return a response")
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_suffix(destination.suffix + ".part")
    digest = hashlib.sha256()
    total = 0
    try:
        length = response.headers.get("Content-Length")
        if length and int(length) > max_bytes:
            raise ValueError(f"target exceeds {max_bytes} byte limit")
        with response, temporary.open("wb") as output:
            while True:
                block = response.read(1024 * 1024)
                if not block:
                    break
                total += len(block)
                if total > max_bytes:
                    raise ValueError(f"target exceeds {max_bytes} byte limit")
                digest.update(block)
                output.write(block)
        actual = digest.hexdigest()
        if expected_sha256 and actual.lower() != expected_sha256.lower():
            raise ValueError("SHA-256 mismatch")
        temporary.replace(destination)
        return actual, total
    except Exception:
        temporary.unlink(missing_ok=True)
        raise

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url")
    parser.add_argument("destination", type=Path)
    parser.add_argument("--expected-sha256", default="")
    parser.add_argument("--max-bytes", type=int, default=DEFAULT_MAX_BYTES)
    args = parser.parse_args()
    try:
        digest, size = download(args.url, args.destination, args.expected_sha256, args.max_bytes)
    except Exception as exc:
        print(f"rea-download: {exc}", file=sys.stderr)
        return 2
    print(f"sha256={digest}")
    print(f"size={size}")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
