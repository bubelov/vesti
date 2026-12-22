#!/usr/bin/env python3
"""Vesti web proxy.

Same-origin fetch relay for the Vesti wasm app: the browser cannot read
cross-origin feed pages or OpenGraph images because most servers do not send
CORS headers. This service fetches a caller-supplied http(s) URL server-side
and returns the bytes.

Safety:
  * only http/https
  * only GET/HEAD
  * browser requests must carry Sec-Fetch-Site same-origin/same-site/none
  * the host (and every redirect target) must be public, and the connection is
    made to the exact address that was validated (pinning the DNS answer, so a
    rebinding server cannot swap in a private address after the check)
  * a response size cap and a timeout
"""
import http.client
import ipaddress
import socket
import sys
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BIND = ("127.0.0.1", 8787)
MAX_BYTES = 25 * 1024 * 1024
TIMEOUT = 25
CHUNK = 64 * 1024
USER_AGENT = "VestiFeedProxy/1.0 (+https://app.vestifeed.org)"
ALLOWED_FETCH_SITES = ("same-origin", "same-site", "none")


def is_public_ip(text: str) -> bool:
    try:
        ip = ipaddress.ip_address(text)
    except (ValueError, TypeError):
        return False
    return ip.is_global and not (
        ip.is_private
        or ip.is_loopback
        or ip.is_link_local
        or ip.is_reserved
        or ip.is_multicast
        or ip.is_unspecified
        or getattr(ip, "is_site_local", False)
    )


def is_public_host(host: str) -> bool:
    try:
        infos = socket.getaddrinfo(host, None)
    except Exception:  # noqa: BLE001 - any resolver failure means "not allowed"
        return False
    if not infos:
        return False
    return all(is_public_ip(info[4][0]) for info in infos)


def create_safe_socket(host: str, port: int, timeout):
    """Connect to [host] only after validating the very addresses used.

    Resolving here and passing the resulting sockaddr straight to connect()
    closes the check-then-resolve race: the IP the kernel connects to is the IP
    is_public_ip() accepted. The Host header and TLS SNI still use [host].
    """
    infos = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
    public = [info for info in infos if is_public_ip(info[4][0])]
    if not public:
        raise OSError("host resolves only to non-public addresses")

    last_error = None
    for family, socktype, proto, _, sockaddr in public:
        sock = socket.socket(family, socktype, proto)
        try:
            sock.settimeout(timeout)
            sock.connect(sockaddr)
            return sock
        except OSError as error:
            sock.close()
            last_error = error
    raise last_error or OSError("could not connect to host")


class SafeHTTPConnection(http.client.HTTPConnection):
    def connect(self):
        self.sock = create_safe_socket(self.host, self.port, self.timeout)


class SafeHTTPSConnection(http.client.HTTPSConnection):
    def connect(self):
        sock = create_safe_socket(self.host, self.port, self.timeout)
        self.sock = self._context.wrap_socket(sock, server_hostname=self.host)


class SafeHTTPHandler(urllib.request.HTTPHandler):
    def http_open(self, req):
        return self.do_open(SafeHTTPConnection, req)


class SafeHTTPSHandler(urllib.request.HTTPSHandler):
    def https_open(self, req):
        return self.do_open(SafeHTTPSConnection, req, context=self._context)


class SafeRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Rejects redirects that leave http(s) or point at a non-public host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        try:
            parts = urllib.parse.urlsplit(newurl)
            host = parts.hostname
        except ValueError:
            parts = None
            host = None
        if parts is None or parts.scheme not in ("http", "https"):
            raise urllib.error.HTTPError(newurl, 403, "forbidden redirect", headers, fp)
        if not host or not is_public_host(host):
            raise urllib.error.HTTPError(newurl, 403, "forbidden redirect", headers, fp)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


# ProxyHandler({}) keeps environment proxy settings from bypassing the pinned
# connection handlers. build_opener skips the default HTTP/HTTPS/redirect
# handlers when these subclasses are supplied.
OPENER = urllib.request.build_opener(
    urllib.request.ProxyHandler({}),
    SafeHTTPHandler,
    SafeHTTPSHandler,
    SafeRedirectHandler,
)


class Handler(BaseHTTPRequestHandler):
    server_version = "VestiProxy/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))
        sys.stderr.flush()

    def do_GET(self):
        self._proxy(head=False)

    def do_HEAD(self):
        self._proxy(head=True)

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "*")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _proxy(self, head: bool):
        parsed = urllib.parse.urlsplit(self.path)
        if parsed.path.rstrip("/") != "/proxy":
            self.send_error(404)
            return

        # Browser fetches from the app carry this; requiring it keeps casual
        # scripts from using the relay as an open fetcher. It is not a
        # security boundary against a determined client, which can send the
        # header itself, so the address pinning below is the real protection.
        if self.headers.get("Sec-Fetch-Site") not in ALLOWED_FETCH_SITES:
            self.send_error(403, "forbidden")
            return

        query = urllib.parse.parse_qs(parsed.query)
        target = (query.get("url") or [""])[0]
        if not target:
            self.send_error(400, "missing url")
            return

        try:
            parts = urllib.parse.urlsplit(target)
            host = parts.hostname
        except ValueError:
            self.send_error(400, "unsupported url")
            return
        if parts.scheme not in ("http", "https") or not host:
            self.send_error(400, "unsupported url")
            return
        if not is_public_host(host):
            self.send_error(403, "forbidden host")
            return

        try:
            request = urllib.request.Request(
                target,
                method="HEAD" if head else "GET",
                headers={"User-Agent": USER_AGENT, "Accept": "*/*"},
            )
        except ValueError:
            self.send_error(400, "unsupported url")
            return

        headers_sent = False
        try:
            with OPENER.open(request, timeout=TIMEOUT) as response:
                final = urllib.parse.urlsplit(response.geturl())
                if final.scheme not in ("http", "https") or not final.hostname:
                    self.send_error(403, "forbidden redirect")
                    return
                if not is_public_host(final.hostname):
                    self.send_error(403, "forbidden redirect")
                    return

                self.send_response(response.status)
                self.send_header(
                    "Content-Type", response.headers.get("Content-Type", "application/octet-stream")
                )
                encoding = response.headers.get("Content-Encoding")
                if encoding:
                    self.send_header("Content-Encoding", encoding)
                self.send_header("Access-Control-Allow-Origin", "*")
                self.send_header("X-Proxy-Final-Url", response.geturl())
                self.send_header("Cache-Control", "no-store")
                no_body = head or response.status in (204, 205, 304) or 100 <= response.status < 200
                if no_body:
                    self.send_header("Content-Length", "0")
                else:
                    self.send_header("Transfer-Encoding", "chunked")
                self.end_headers()
                headers_sent = True
                if no_body:
                    return

                total = 0
                while True:
                    chunk = response.read(CHUNK)
                    if not chunk:
                        break
                    if total + len(chunk) > MAX_BYTES:
                        # Headers are already out; closing without the final
                        # chunk lets the client detect the truncation instead
                        # of accepting a silently shortened 200 response.
                        self.close_connection = True
                        return
                    total += len(chunk)
                    self.wfile.write(b"%x\r\n%s\r\n" % (len(chunk), chunk))
                self.wfile.write(b"0\r\n\r\n")
        except urllib.error.HTTPError as error:
            if headers_sent:
                self.close_connection = True
                return
            # Forward the upstream status (e.g. 401/404) so callers can react.
            body = b""
            try:
                body = error.read(MAX_BYTES)
            except Exception:
                pass
            self.send_response(error.code)
            content_type = (
                error.headers.get("Content-Type", "text/plain") if error.headers else "text/plain"
            )
            self.send_header("Content-Type", content_type)
            encoding = error.headers.get("Content-Encoding") if error.headers else None
            if encoding:
                self.send_header("Content-Encoding", encoding)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            if not head and body:
                self.wfile.write(body)
        except Exception:  # noqa: BLE001
            if headers_sent:
                # The response has already started; a new status line would be
                # written into the body. Drop the connection so the client sees
                # an incomplete response.
                self.close_connection = True
                return
            self.send_error(502, "upstream error")


def main():
    server = ThreadingHTTPServer(BIND, Handler)
    server.daemon_threads = True
    server.serve_forever()


if __name__ == "__main__":
    main()
