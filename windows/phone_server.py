"""Small HTTPS endpoint so the Label Bridge Android app can send PDFs over home Wi-Fi.

Runs inside the watcher process (`labelprinter.py watch`). An uploaded PDF is
written into the Inbox, so it goes through exactly the same crop/print/move path
as a dropped file. The request then waits briefly so the phone can show
"Printed" or the error.

Security
--------
* HTTPS on `tls_port` (8766) with a self-signed certificate made on first run.
  The phone pins its SHA-256 fingerprint, which it gets from the QR code (or
  from the pairing handshake below), so another device on the Wi-Fi can't pose
  as the PC or read the traffic.
* Phones authenticate with a long random pairing key (`server_key`, ~130 bits).
* Typing the short pairing code instead (no camera) uses a handshake that never
  reveals the code to an impostor: the phone sends a random nonce and the PC must
  answer HMAC(code, nonce + its certificate fingerprint) before the phone sends
  the code. That proof could be brute-forced offline, so it's only given while
  the PC's settings window is open (pairing window). The phone then receives the
  long key and the short code is no longer needed.
* Repeated wrong codes from one address lock it out for a while (and the tray
  says so). Sockets time out and concurrent connections are capped.
* Phone apps 2.1 and older only speak plain HTTP on `server_port` (8765) with the
  short code. That stays available only while "allow_legacy_phones" is on.

Endpoints (HTTPS; X-Token: <server_key>):
    GET  /ping                      -> {"ok": true, "printer": ..., "host": ..., "app": ..., "version": ...}
    POST /print   body = PDF bytes  -> {"status": "printed"|"stuck"|"blocked"|"failed"|"queued", "detail": ...}
         header X-Filename: <url-encoded original name>
    POST /fix     {"action": "retry"|"clear"} -> clears a stuck print queue; "retry" prints each
                  stuck label again once -> {"status": "ok"|"stuck"|"failed"|"error", "detail": ...}
    POST /pair         {"nonce": ...}  (no token) -> {"proof": hex HMAC} or 403 pairing_closed
    POST /pair/finish  X-Token: <short code>    -> {"key": ..., "fp": ..., "tls_port": ...}

Replies about a stuck printer carry "fixable": true and "fix_steps" (a checklist) so
the app can offer the same help as the PC's fix window.

The service is advertised over mDNS/DNS-SD as _labelprinter._tcp (TXT: tls=<port>),
so the app can find the PC without anyone typing its IP address.
"""
from __future__ import annotations

import collections
import datetime as _dt
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import socket
import ssl
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

log = logging.getLogger("labelprinter.server")

MAX_BYTES = 30 * 1024 * 1024
MAX_JSON_BYTES = 4096
WAIT_FOR_RESULT_S = 45
SOCKET_TIMEOUT_S = 30
MAX_CONNECTIONS = 32
PAIR_PROOF_LABEL = "labelbridge-pair"


# ---------------------------------------------------------------- helpers

def _safe_name(raw: str) -> str:
    name = Path(urllib.parse.unquote(raw or "")).name
    name = re.sub(r"[^\w .()-]", "_", name).strip(" .") or "label"
    if not name.lower().endswith(".pdf"):
        name += ".pdf"
    return name[-90:]


def _local_ip() -> str:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.connect(("10.255.255.255", 1))  # no packets are sent; just picks the LAN interface
            return s.getsockname()[0]
        except OSError:
            return "127.0.0.1"


def _fix_info(message: str) -> dict:
    """Extra reply fields that let the phone show the 'label stuck' checklist and fix buttons."""
    from labelprinter import FIX_STEPS, is_stuck_message
    if not message or not is_stuck_message(message):
        return {"fixable": False}
    return {"fixable": True, "fix_steps": list(FIX_STEPS)}


def pair_proof(code: str, nonce: str, fp: str) -> str:
    """What the PC answers to /pair: proves it knows the code, bound to its own certificate."""
    msg = f"{PAIR_PROOF_LABEL}|{nonce}|{fp.lower()}".encode()
    return hmac.new(code.strip().upper().encode(), msg, hashlib.sha256).hexdigest()


# ---------------------------------------------------------------- TLS certificate

def tls_path() -> Path:
    """Private key and certificate in one PEM file (so they can never get out of step)."""
    from labelprinter import DATA_DIR
    return DATA_DIR / "tls" / "labelbridge.pem"


def ensure_certificate() -> str:
    """Create the self-signed certificate once; return its SHA-256 fingerprint (hex)."""
    path = tls_path()
    if not path.exists():
        from cryptography import x509
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import ec
        from cryptography.x509.oid import NameOID
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Label Bridge")])
        now = _dt.datetime.now(_dt.timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now - _dt.timedelta(days=1))
                .not_valid_after(now + _dt.timedelta(days=365 * 30))
                .sign(key, hashes.SHA256()))
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_name(f"{path.name}.{secrets.token_hex(4)}.tmp")
        tmp.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption())
                        + cert.public_bytes(serialization.Encoding.PEM))
        try:
            os.rename(tmp, path)  # fails if another process made one first: then use theirs
            log.info("created TLS certificate %s", path)
        except FileExistsError:
            tmp.unlink(missing_ok=True)
    return cert_fingerprint()


def cert_fingerprint() -> str:
    pem = tls_path().read_text(encoding="ascii")
    cert = pem[pem.index("-----BEGIN CERTIFICATE-----"):]
    return hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()


# ---------------------------------------------------------------- pairing window

def pairing_file() -> Path:
    from labelprinter import DATA_DIR
    return DATA_DIR / "pairing_open"


def open_pairing_window(seconds: int = 600) -> None:
    """Called by the settings window (it re-arms this every minute while it's open)."""
    pairing_file().write_text(str(time.time() + seconds), encoding="ascii")


def close_pairing_window() -> None:
    pairing_file().unlink(missing_ok=True)


def pairing_open() -> bool:
    try:
        return float(pairing_file().read_text(encoding="ascii")) > time.time()
    except (OSError, ValueError):
        return False


# ---------------------------------------------------------------- brute-force guard

class Guard:
    """Locks an address out after too many wrong codes."""
    MAX_FAILURES = 5
    WINDOW_S = 600
    LOCKOUT_S = 900
    MAX_PROOFS_PER_MIN = 10  # /pair answers, per address

    def __init__(self):
        self.lock = threading.Lock()
        self.failures: dict[str, collections.deque] = collections.defaultdict(collections.deque)
        self.proofs: dict[str, collections.deque] = collections.defaultdict(collections.deque)
        self.blocked: dict[str, float] = {}

    def is_blocked(self, ip: str) -> bool:
        with self.lock:
            until = self.blocked.get(ip, 0)
            if until and until < time.monotonic():
                del self.blocked[ip]
                return False
            return bool(until)

    def fail(self, ip: str) -> None:
        now = time.monotonic()
        with self.lock:
            q = self.failures[ip]
            q.append(now)
            while q and now - q[0] > self.WINDOW_S:
                q.popleft()
            if len(q) < self.MAX_FAILURES:
                return
            q.clear()
            self.blocked[ip] = now + self.LOCKOUT_S
        log.warning("blocked %s for %d min after repeated wrong pairing codes", ip, self.LOCKOUT_S // 60)
        try:
            from labelprinter import on_event
            on_event("warning", f"Blocked {ip} for {self.LOCKOUT_S // 60} minutes: it kept trying wrong "
                                "pairing codes. If that wasn't your phone, make a new code in Settings.")
        except Exception:
            pass

    def succeed(self, ip: str) -> None:
        with self.lock:
            self.failures.pop(ip, None)

    def allow_proof(self, ip: str) -> bool:
        now = time.monotonic()
        with self.lock:
            q = self.proofs[ip]
            while q and now - q[0] > 60:
                q.popleft()
            if len(q) >= self.MAX_PROOFS_PER_MIN:
                return False
            q.append(now)
            return True


GUARD = Guard()


# ---------------------------------------------------------------- HTTP handler

def _make_handler(cfg: dict, results: dict, secure: bool, fingerprint: str | None):
    # cfg is the live settings dict (updated in place when config.json changes),
    # so a new pairing code or turning phone printing off takes effect immediately.

    class Handler(BaseHTTPRequestHandler):
        server_version = "LabelBridge/2"
        timeout = SOCKET_TIMEOUT_S  # slow or silent clients can't hold a thread forever

        def log_message(self, fmt, *args):  # route http.server logging into our log
            log.info("%s %s%s", self.client_address[0], "" if secure else "[http] ", fmt % args)

        def _send(self, code: int, payload: dict) -> None:
            body = json.dumps(payload).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def _ip(self) -> str:
            return self.client_address[0]

        def _length(self, limit: int) -> int | None:
            try:
                n = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                return None
            return n if 0 <= n <= limit else None

        def _read_json(self) -> dict | None:
            n = self._length(MAX_JSON_BYTES)
            if n is None:
                self._send(413, {"status": "error", "detail": "request too large"})
                return None
            try:
                body = json.loads(self.rfile.read(n) or b"{}")
                return body if isinstance(body, dict) else {}
            except ValueError:
                self._send(400, {"status": "error", "detail": "bad request"})
                return None

        def _check_token(self, expected: str) -> bool:
            """Constant-time token check with lockout. Sends the error reply itself."""
            if GUARD.is_blocked(self._ip()):
                self._send(429, {"status": "error", "detail": "too many wrong pairing codes; try again later"})
                return False
            given = self.headers.get("X-Token", "").strip().upper().encode()
            if expected and hmac.compare_digest(given, expected.strip().upper().encode()):
                GUARD.succeed(self._ip())
                return True
            GUARD.fail(self._ip())
            self._send(401, {"status": "error", "detail": "wrong pairing code"})
            return False

        def _authorized(self) -> bool:
            if not cfg.get("server_enabled", True):
                self._send(403, {"status": "error", "detail": "phone printing is turned off on the PC"})
                return False
            if secure:
                return self._check_token(str(cfg.get("server_key") or ""))
            if not cfg.get("allow_legacy_phones", False):
                self._send(403, {"status": "error", "detail": "update the Label Bridge app on this phone "
                                                              "(the PC now needs version 2.2 or newer)"})
                return False
            return self._check_token(str(cfg.get("server_token") or ""))

        def _pairing_allowed(self) -> bool:
            # With old phones allowed the short code is a permanent credential anyway.
            return pairing_open() or bool(cfg.get("allow_legacy_phones", False))

        # ---- GET
        def do_GET(self):
            if self.path != "/ping":
                return self._send(404, {"status": "error", "detail": "not found"})
            if self._authorized():
                from labelprinter import APP_NAME, VERSION, describe_printer, printer_health
                ready, message = printer_health(cfg)
                self._send(200, {"ok": True, "printer": describe_printer(cfg), "host": socket.gethostname(),
                                 "printer_ready": ready, "printer_problem": "" if ready else message,
                                 "app": APP_NAME, "version": VERSION, **_fix_info("" if ready else message)})

        # ---- pairing (HTTPS only)
        def _pair(self):
            if GUARD.is_blocked(self._ip()):
                return self._send(429, {"status": "error", "detail": "too many attempts; try again later"})
            body = self._read_json()
            if body is None:
                return
            nonce = str(body.get("nonce", ""))
            if not re.fullmatch(r"[A-Za-z0-9_-]{16,128}", nonce):
                return self._send(400, {"status": "error", "detail": "bad nonce"})
            if not self._pairing_allowed():
                return self._send(403, {"status": "pairing_closed",
                                        "detail": "Open Label Bridge settings on the PC, then try again."})
            if not GUARD.allow_proof(self._ip()):
                return self._send(429, {"status": "error", "detail": "too many attempts; wait a minute"})
            self._send(200, {"proof": pair_proof(str(cfg.get("server_token") or ""), nonce, fingerprint or "")})

        def _pair_finish(self):
            if not self._pairing_allowed():
                return self._send(403, {"status": "pairing_closed",
                                        "detail": "Open Label Bridge settings on the PC, then try again."})
            if self._check_token(str(cfg.get("server_token") or "")):
                log.info("paired a phone at %s with the short code", self._ip())
                self._send(200, {"key": cfg.get("server_key"), "fp": fingerprint,
                                 "tls_port": int(cfg.get("tls_port", 8766))})

        # ---- /fix
        def _fix(self):
            """POST /fix {"action": "retry"|"clear"}: clear a stuck print queue, optionally print again."""
            from labelprinter import fix_stuck
            body = self._read_json()
            if body is None:
                return
            try:
                res = fix_stuck(cfg, reprint=body.get("action") == "retry")
            except Exception as e:
                log.exception("fix from phone failed")
                return self._send(500, {"status": "error", "detail": f"couldn't clear the print queue: {e}"})
            # Wait for the reprints like /print does, so the phone can say whether they came out.
            outcomes, deadline = [], time.monotonic() + WAIT_FOR_RESULT_S
            pending = list(res["queued"])
            while pending and time.monotonic() < deadline:
                for name in [n for n in pending if n in results]:
                    outcomes.append(results.pop(name)[0])
                    pending.remove(name)
                time.sleep(0.25)
            outcomes += ["queued"] * len(pending)
            status = ("error" if res["left"] else
                      "stuck" if any(o in ("stuck", "blocked") for o in outcomes) else
                      "failed" if any(o == "failed" for o in outcomes) else "ok")
            detail = res["detail"]
            if status == "stuck":
                detail += " It's still not printing: work through the checklist and try again."
            elif outcomes and status == "ok":
                detail += " ✓ Printed."
            self._send(200, {"status": status, "detail": detail, "fixable": status == "stuck",
                             "reprinted": res["reprinted"], "missing": res["missing"]})

        # ---- POST
        def do_POST(self):
            if secure and self.path == "/pair":
                return self._pair()
            if secure and self.path == "/pair/finish":
                return self._pair_finish()
            if self.path == "/fix":
                if self._authorized():
                    self._fix()
                return
            if self.path != "/print":
                return self._send(404, {"status": "error", "detail": "not found"})
            if not self._authorized():
                return
            length = self._length(MAX_BYTES)
            if not length:
                return self._send(413, {"status": "error", "detail": f"file must be 1 byte to {MAX_BYTES // 2**20} MB"})
            data = self.rfile.read(length)
            if not data.startswith(b"%PDF"):
                return self._send(415, {"status": "error", "detail": "that file isn't a PDF"})

            stamp = _dt.datetime.now().strftime("%Y%m%d-%H%M%S-%f")[:-3]
            name = f"phone_{stamp}_{_safe_name(self.headers.get('X-Filename', ''))}"
            inbox: Path = cfg["inbox"]
            part = inbox / (name + ".part")  # not *.pdf, so the watcher ignores it until renamed
            part.write_bytes(data)
            part.rename(inbox / name)
            log.info("received %s (%d bytes) from %s", name, len(data), self._ip())

            deadline = time.monotonic() + WAIT_FOR_RESULT_S
            while time.monotonic() < deadline:
                if name in results:
                    status, detail = results.pop(name)
                    return self._send(200, {"status": status, "detail": detail, **_fix_info(detail)})
                time.sleep(0.25)
            self._send(202, {"status": "queued", "detail": "received; still waiting for the printer"})

    return Handler


class _Server(ThreadingHTTPServer):
    """Caps concurrent connections; optionally wraps each connection in TLS (handshake in its own thread)."""
    daemon_threads = True

    def __init__(self, addr, handler, tls: ssl.SSLContext | None = None):
        self.tls = tls
        self.slots = threading.BoundedSemaphore(MAX_CONNECTIONS)
        super().__init__(addr, handler)

    def get_request(self):
        sock, addr = self.socket.accept()
        sock.settimeout(SOCKET_TIMEOUT_S)
        if self.tls is not None:
            sock = self.tls.wrap_socket(sock, server_side=True, do_handshake_on_connect=False)
        return sock, addr

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)  # too many open connections: drop this one
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            if self.tls is not None:
                try:
                    request.do_handshake()
                except (OSError, ssl.SSLError):
                    self.shutdown_request(request)
                    return
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()

    def handle_error(self, request, client_address):
        log.debug("connection error from %s", client_address[0], exc_info=True)


def _advertise(port: int, tls_port: int | None):
    try:
        from zeroconf import ServiceInfo, Zeroconf
    except ImportError:
        log.warning("zeroconf not installed; the phone app will need the PC's IP typed in")
        return None
    ip = _local_ip()
    host = socket.gethostname()
    props = {"v": "3", "app": "Label Bridge"}
    if tls_port:
        props["tls"] = str(tls_port)
    info = ServiceInfo(
        "_labelprinter._tcp.local.",
        f"{host}._labelprinter._tcp.local.",
        addresses=[socket.inet_aton(ip)],
        port=port,
        properties=props,
        server=f"{host.lower()}.local.",
    )
    zc = Zeroconf()
    zc.register_service(info)
    log.info("advertising _labelprinter._tcp on %s:%d (tls %s)", ip, port, tls_port)
    return zc


_servers: list[ThreadingHTTPServer] = []


def start(cfg: dict, results: dict) -> list[ThreadingHTTPServer]:
    """Start the phone endpoints once (later calls do nothing). Port changes need a restart."""
    if _servers or not cfg.get("server_enabled", True):
        return _servers
    if not cfg.get("server_token") or not cfg.get("server_key"):
        log.warning("pairing code/key missing from config.json; phone printing disabled")
        return _servers
    port, tls_port = int(cfg["server_port"]), int(cfg.get("tls_port", 8766))
    try:
        fp = ensure_certificate()
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(str(tls_path()))
        httpsd = _Server(("0.0.0.0", tls_port), _make_handler(cfg, results, True, fp), tls=ctx)
        threading.Thread(target=httpsd.serve_forever, name="phone-server-tls", daemon=True).start()
        _servers.append(httpsd)
        log.info("phone server listening on https://%s:%d (certificate %s…)", _local_ip(), tls_port, fp[:16])
    except Exception:
        log.exception("HTTPS phone server could not start on port %d", tls_port)
        tls_port = None
    try:  # plain HTTP for phone apps 2.1 and older (refused unless allow_legacy_phones is on)
        httpd = _Server(("0.0.0.0", port), _make_handler(cfg, results, False, None))
        threading.Thread(target=httpd.serve_forever, name="phone-server", daemon=True).start()
        _servers.append(httpd)
    except OSError as e:
        log.error("phone server could not use port %d (%s); is another copy running?", port, e)
    if _servers:
        try:
            _servers[0].zeroconf = _advertise(port, tls_port)  # keep a reference so it isn't garbage-collected
        except Exception:
            log.exception("mDNS advertisement failed; manual IP entry still works")
    return _servers


def local_ip() -> str:
    return _local_ip()


def pairing_link(cfg_or_token, port: int | None = None) -> str:
    """What the settings window's QR code holds. The phone app scans it (or the phone's
    camera opens it) and saves the PC's address, pairing key and certificate fingerprint.
    `code` and `port` keep phone apps 2.1 and older working (plain HTTP)."""
    from urllib.parse import urlencode
    if isinstance(cfg_or_token, dict):
        cfg = cfg_or_token
        q = {"code": cfg.get("server_token", ""), "host": _local_ip(), "port": int(cfg.get("server_port", 8765)),
             "tls": int(cfg.get("tls_port", 8766)), "key": cfg.get("server_key", ""), "fp": ensure_certificate()}
    else:
        q = {"code": cfg_or_token, "host": _local_ip(), "port": int(port or 8765)}
    return "labelbridge://pair?" + urlencode(q)
