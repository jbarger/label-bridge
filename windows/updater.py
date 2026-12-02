"""Updates from the project's GitHub releases.

The tray checks once a day (when "auto_update" is on in config.json). A newer
installer is downloaded in the background into %LOCALAPPDATA%\\Label Bridge\\updates
and checked against the SHA-256 digest GitHub publishes for it; anything that
doesn't match is deleted. Installing is one click ("Install update…" in the tray
or the settings window): the installer needs admin rights, so Windows shows its
usual permission prompt, then the installer replaces the files, keeps settings
and labels, and starts Label Bridge again.
"""
from __future__ import annotations

import ctypes
import hashlib
import json
import logging
import re
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path

import labelprinter as lp

log = logging.getLogger("labelprinter.update")

REPO = "jbarger/label-bridge"
API_LATEST = f"https://api.github.com/repos/{REPO}/releases/latest"
ASSET_RE = re.compile(r"^LabelBridge-Setup-(\d+(?:\.\d+)*)\.exe$")
# Downloads must come from GitHub over HTTPS (release files redirect to these hosts).
ALLOWED_HOSTS = ("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")
UPDATES_DIR = lp.DATA_DIR / "updates"
CHECK_EVERY_S = 24 * 3600
FIRST_CHECK_AFTER_S = 120

# Installer flags: no wizard pages, no message boxes; Label Bridge restarts afterwards.
INSTALL_ARGS = "/SILENT /SUPPRESSMSGBOXES /NORESTART /SP-"


def parse_version(v: str) -> tuple[int, ...]:
    return tuple(int(x) for x in re.findall(r"\d+", v)[:4])


def _get(url: str, timeout: float = 20):
    if not url.startswith("https://") or urllib.parse.urlsplit(url).hostname not in ALLOWED_HOSTS + ("api.github.com",):
        raise ValueError(f"refusing to download from {url}")
    req = urllib.request.Request(url, headers={"User-Agent": f"LabelBridge/{lp.VERSION}",
                                               "Accept": "application/vnd.github+json"})
    return urllib.request.urlopen(req, timeout=timeout)


def latest_release() -> dict | None:
    """{"version", "url", "sha256", "size", "name", "notes"} for the newest installer, or None."""
    with _get(API_LATEST) as r:
        rel = json.loads(r.read())
    if rel.get("draft") or rel.get("prerelease"):
        return None
    for a in rel.get("assets", []):
        m = ASSET_RE.match(a.get("name", ""))
        digest = a.get("digest") or ""
        if m and digest.startswith("sha256:"):
            return {"version": m.group(1), "url": a["browser_download_url"], "sha256": digest[7:].lower(),
                    "size": int(a.get("size") or 0), "name": a["name"], "notes": rel.get("body") or ""}
    return None


def newer_release() -> dict | None:
    rel = latest_release()
    if rel and parse_version(rel["version"]) > parse_version(lp.VERSION):
        return rel
    return None


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def downloaded(rel: dict) -> Path | None:
    """The verified installer for `rel` if it's already been downloaded."""
    p = UPDATES_DIR / rel["name"]
    if p.exists() and _sha256(p) == rel["sha256"]:
        return p
    return None


def download(rel: dict) -> Path:
    """Download and verify the installer; returns its path. Raises if the digest doesn't match."""
    done = downloaded(rel)
    if done:
        return done
    UPDATES_DIR.mkdir(parents=True, exist_ok=True)
    for old in UPDATES_DIR.glob("*"):  # keep only the one being fetched
        old.unlink(missing_ok=True)
    part = UPDATES_DIR / (rel["name"] + ".part")
    h = hashlib.sha256()
    with _get(rel["url"], timeout=60) as r, open(part, "wb") as f:
        final = urllib.parse.urlsplit(r.geturl()).hostname
        if final not in ALLOWED_HOSTS:
            raise ValueError(f"download was redirected to {final}")
        for chunk in iter(lambda: r.read(1 << 20), b""):
            h.update(chunk)
            f.write(chunk)
    if h.hexdigest() != rel["sha256"]:
        part.unlink(missing_ok=True)
        raise ValueError("the downloaded installer doesn't match GitHub's checksum; it was deleted")
    dest = UPDATES_DIR / rel["name"]
    part.replace(dest)
    log.info("downloaded update %s (%d bytes, sha256 ok)", rel["version"], dest.stat().st_size)
    return dest


def install(path: Path, sha256: str) -> bool:
    """Run the installer (Windows asks for permission). False if the user said no."""
    # Check it again right before running it: the updates folder is writable by any program
    # running as this user, and the file may have sat there since it was downloaded.
    if _sha256(path) != sha256:
        path.unlink(missing_ok=True)
        raise ValueError("the downloaded installer changed since it was checked; it was deleted")
    # ShellExecute so the installer's own "needs admin" manifest brings up the UAC prompt.
    rc = ctypes.windll.shell32.ShellExecuteW(None, "open", str(path), INSTALL_ARGS, str(path.parent), 1)
    if rc <= 32:
        log.warning("installer did not start (ShellExecute %s)", rc)
        return False
    log.info("started installer %s", path.name)
    return True


# ---------------------------------------------------------------- background check (tray)

READY: dict = {}  # the release whose installer is downloaded and verified, once there is one


def run_background(on_ready, stop: threading.Event) -> None:
    """Check now and then daily; call on_ready(rel) once a newer installer is downloaded."""
    def loop():
        if stop.wait(FIRST_CHECK_AFTER_S):
            return
        while not stop.is_set():
            try:
                if lp.load_raw_config().get("auto_update", True):
                    rel = newer_release()
                    if rel and READY.get("version") != rel["version"]:
                        download(rel)
                        READY.clear()
                        READY.update(rel)
                        on_ready(rel)
            except Exception as e:  # offline, rate-limited, etc.: try again tomorrow
                log.info("update check failed: %s", e)
            stop.wait(CHECK_EVERY_S)
    threading.Thread(target=loop, name="update-check", daemon=True).start()


# ---------------------------------------------------------------- "update" command (a small window)

def run_gui() -> None:
    """Check, download if needed, ask, install. Used by the tray item and the settings button."""
    import tkinter as tk
    from tkinter import messagebox
    root = tk.Tk()
    root.withdraw()
    try:
        rel = newer_release()
    except Exception as e:
        messagebox.showerror(lp.APP_NAME, f"Couldn't check for updates:\n\n{e}")
        return
    if not rel:
        messagebox.showinfo(lp.APP_NAME, f"You have the latest version ({lp.VERSION}).")
        return
    if not messagebox.askyesno(
            lp.APP_NAME,
            f"Label Bridge {rel['version']} is available (you have {lp.VERSION}).\n\n"
            "Install it now? Windows will ask for permission, then Label Bridge restarts by itself. "
            "Your settings, pairing and labels are kept."):
        return
    try:
        path = downloaded(rel) or _download_with_progress(root, rel)
    except Exception as e:
        messagebox.showerror(lp.APP_NAME, f"The update couldn't be downloaded:\n\n{e}")
        return
    try:
        started = bool(path) and install(path, rel["sha256"])
    except Exception as e:
        messagebox.showerror(lp.APP_NAME, str(e))
        return
    if path and not started:
        messagebox.showwarning(lp.APP_NAME, "The update wasn't installed. You can try again from the tray menu.")


def _download_with_progress(root, rel: dict) -> Path | None:
    import tkinter as tk
    from tkinter import ttk
    win = tk.Toplevel(root)
    win.title(lp.APP_NAME)
    win.resizable(False, False)
    ttk.Label(win, text=f"Downloading Label Bridge {rel['version']}…", padding=16).pack()
    bar = ttk.Progressbar(win, mode="indeterminate", length=280)
    bar.pack(padx=16, pady=(0, 16))
    bar.start(12)
    out: dict = {}
    t = threading.Thread(target=lambda: out.update(path=_try(download, rel, out)), daemon=True)
    t.start()
    while t.is_alive():
        root.update()
        time.sleep(0.05)
    win.destroy()
    if "error" in out:
        raise out["error"]
    return out.get("path")


def _try(fn, arg, out: dict):
    try:
        return fn(arg)
    except Exception as e:
        out["error"] = e
        return None

