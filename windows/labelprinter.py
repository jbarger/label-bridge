"""Label Bridge for Windows: a hot folder that prints shipping labels on any 4x6 printer.

Drop a PDF into the Inbox folder; each page is cropped to the actual label
content, rotated to portrait if needed, scaled to fill a 4x6 label and sent
straight to the printer. The PDF is then moved to Printed/ (or Failed/ with an
error log next to it). Phones running the Label Bridge Android app can send
labels too (see phone_server.py).

Usage (LabelBridge.exe takes the same commands):
    labelprinter.py watch               # hot folder + phone server + tray icon
    labelprinter.py watch --no-tray     # same, without the tray icon (Ctrl+C stops)
    labelprinter.py settings            # settings window
    labelprinter.py fix                 # "label stuck at the printer" help window
    labelprinter.py update              # check GitHub for a newer version and offer to install it
    labelprinter.py preview FILE.pdf    # write cropped preview PNGs only
    labelprinter.py print FILE.pdf      # crop + print one file now (doesn't move it)
    labelprinter.py test                # print the built-in test label
    labelprinter.py printers            # list installed printers
"""
from __future__ import annotations

import argparse
import contextlib
import datetime as _dt
import json
import logging
import logging.handlers
import os
import secrets
import shutil
import subprocess
import sys
import threading
import time
import traceback
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

import numpy as np
import pymupdf
from PIL import Image

APP_NAME = "Label Bridge"
VERSION = "2.3.0"

FROZEN = getattr(sys, "frozen", False)
APP_DIR = Path(sys.executable).parent if FROZEN else Path(__file__).resolve().parent
RESOURCE_DIR = Path(getattr(sys, "_MEIPASS", APP_DIR))


def _documents() -> Path:
    try:
        from win32com.shell import shell, shellcon
        return Path(shell.SHGetFolderPath(0, shellcon.CSIDL_PERSONAL, None, 0))
    except Exception:
        return Path.home() / "Documents"


# Where config.json and the log live. A source checkout that has its own
# config.json keeps everything next to the code (handy for development);
# an installed copy uses %LOCALAPPDATA%\Label Bridge, and puts the label
# folders in Documents\Label Bridge where people can find them.
if os.environ.get("LABELBRIDGE_HOME"):
    DATA_DIR = Path(os.environ["LABELBRIDGE_HOME"])
    FOLDERS_BASE = DATA_DIR
elif not FROZEN and (APP_DIR / "config.json").exists():
    DATA_DIR = FOLDERS_BASE = APP_DIR
else:
    DATA_DIR = Path(os.environ.get("LOCALAPPDATA", Path.home())) / APP_NAME
    FOLDERS_BASE = _documents() / APP_NAME
CONFIG_PATH = DATA_DIR / "config.json"
LOG_PATH = DATA_DIR / "labelbridge.log"

DEFAULT_CONFIG = {
    "printer": "auto",                 # exact Windows printer name, or "auto" = first one that looks like a label printer
    "paper": "auto",                   # exact driver paper name, or "auto" = the driver's 4x6 / 100x150 mm size
    "label_width_in": 4.0,
    "label_height_in": 6.0,
    "dpi": 203,                        # only used for previews when preview_only is on; printing uses the printer's own resolution
    "inbox": "Inbox",                  # relative paths are inside Documents\Label Bridge
    "extra_inboxes": [],               # more watched folders, e.g. a Google Drive folder synced to this PC
    "printed_dir": "Printed",
    "failed_dir": "Failed",
    "preview_dir": "Previews",
    "preview_only": False,             # true = make preview PNGs in Previews/ but never print
    "poll_seconds": 2.0,
    "min_gap_in": 0.2,                 # blank gap that separates the label from other page content
    "margin_in": 0.08,                 # white border kept around the detected content
    "shift_right_in": 0.0,             # moves the print sideways on the label; negative = left
    "rotate_landscape": "clockwise",   # "clockwise" or "counterclockwise"
    "bw_threshold": 170,               # 0-255; grey darker than this prints black
    "server_enabled": True,            # accept labels from the Label Bridge phone app over home Wi-Fi
    "server_port": 8765,
    "server_token": "",                # short pairing code (typed on the phone); generated on first run
    "server_key": "",                  # long pairing key the phone app sends over HTTPS; generated on first run
    "tls_port": 8766,                  # HTTPS port for the phone app (server_port is plain HTTP for apps 2.1 and older)
    "allow_legacy_phones": False,      # also accept phone apps 2.1 and older (unencrypted, short code)
    "max_pages": 50,                   # refuse PDFs with more pages than this (a runaway PDF would empty the roll)
    "auto_update": True,               # download new versions from GitHub in the background; installing is one click
}
PATH_KEYS = ("inbox", "printed_dir", "failed_dir", "preview_dir")
MAX_PAGE_SIDE_PT = 50 * 72  # pages bigger than 50 inches are refused

# Printer names that are almost certainly 4x6 label printers, for "auto".
LABEL_PRINTER_HINTS = (
    "d450", "d-450", "rollo", "zebra", "zp4", "zp5", "zd4", "zd6", "gk420", "gx420", "lp2844",
    "munbyn", "polono", "itari", "phomemo", "jadens", "idprt", "xprinter", "beeprt", "arkscan",
    "nelko", "hprt", "vretti", "omezizy", "4x6", "4 x 6", "label", "thermal",
)

log = logging.getLogger("labelprinter")

# Called with (kind, message) for things worth showing the user (the tray uses it).
on_event: Callable[[str, str], None] = lambda kind, msg: None


# --------------------------------------------------------------------------- config

def new_pairing_code() -> str:
    return "".join(secrets.choice("ABCDEFGHJKMNPQRSTUVWXYZ23456789") for _ in range(6))


def load_raw_config() -> dict:
    cfg = dict(DEFAULT_CONFIG)
    if CONFIG_PATH.exists():
        cfg.update(json.loads(CONFIG_PATH.read_text(encoding="utf-8-sig")))  # Notepad may add a BOM
    return cfg


def save_raw_config(raw: dict) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    tmp = CONFIG_PATH.with_suffix(".tmp")
    tmp.write_text(json.dumps(raw, indent=2) + "\n", encoding="utf-8")
    os.replace(tmp, CONFIG_PATH)


def new_pairing_key() -> str:
    """~130-bit key the phone app keeps after pairing (in the QR code, never typed)."""
    return "".join(secrets.choice("ABCDEFGHJKMNPQRSTUVWXYZ23456789") for _ in range(26))


def ensure_config() -> bool:
    """Create config.json with fresh pairing secrets if needed. True if it was created."""
    if CONFIG_PATH.exists():
        on_disk = json.loads(CONFIG_PATH.read_text(encoding="utf-8-sig"))
        raw = load_raw_config()
        changed = False
        if not raw.get("server_token"):
            raw["server_token"] = new_pairing_code()
            changed = True
        if not raw.get("server_key"):
            raw["server_key"] = new_pairing_key()
            changed = True
        if "allow_legacy_phones" not in on_disk:
            # Upgrading from 2.1 or older: phones already paired the old way keep working
            # until they update; the settings window explains how to turn this off.
            raw["allow_legacy_phones"] = bool(on_disk.get("server_token"))
            changed = True
        if changed:
            save_raw_config(raw)
        return False
    save_raw_config(dict(DEFAULT_CONFIG, server_token=new_pairing_code(), server_key=new_pairing_key()))
    return True


def resolve_path(p: str | Path) -> Path:
    p = Path(os.path.expandvars(str(p)))
    return p if p.is_absolute() else FOLDERS_BASE / p


def load_config() -> dict:
    cfg = load_raw_config()
    for key in PATH_KEYS:
        cfg[key] = resolve_path(cfg[key])
    cfg["extra_inboxes"] = [resolve_path(p) for p in cfg["extra_inboxes"]]
    return cfg


# (ready, message) from the last printer check, for the tray tooltip.
HEALTH: list = [True, ""]

# Outcome of each processed file, keyed by its file name, so the phone server can
# report "printed" / "failed" back to the app.
RESULTS: dict[str, tuple[str, str]] = {}


# --------------------------------------------------------------------------- cropping

@dataclass
class Box:
    x0: int
    y0: int
    x1: int
    y1: int

    @property
    def area(self) -> int:
        return (self.x1 - self.x0) * (self.y1 - self.y0)


def _runs(flags: np.ndarray, value: bool):
    """Yield (start, end) of runs where flags == value."""
    start = None
    for i, f in enumerate(flags):
        if f == value and start is None:
            start = i
        elif f != value and start is not None:
            yield start, i
            start = None
    if start is not None:
        yield start, len(flags)


def _xy_cut(ink: np.ndarray, ox: int, oy: int, gap: int, out: list[Box]) -> None:
    """Recursive XY-cut: split the region along blank bands at least `gap` px wide."""
    rows = ink.any(axis=1)
    cols = ink.any(axis=0)
    if not rows.any():
        return
    r0, r1 = np.argmax(rows), len(rows) - np.argmax(rows[::-1])
    c0, c1 = np.argmax(cols), len(cols) - np.argmax(cols[::-1])
    ink = ink[r0:r1, c0:c1]
    ox, oy = ox + c0, oy + r0

    for axis in (0, 1):  # try horizontal bands first, then vertical
        has_ink = ink.any(axis=1 - axis)
        segments, seg_start = [], 0
        for s, e in _runs(has_ink, False):
            if e - s >= gap:
                segments.append((seg_start, s))
                seg_start = e
        if segments:
            segments.append((seg_start, len(has_ink)))
            for s, e in segments:
                if axis == 0:
                    _xy_cut(ink[s:e, :], ox, oy + s, gap, out)
                else:
                    _xy_cut(ink[:, s:e], ox + s, oy, gap, out)
            return
    out.append(Box(ox, oy, ox + ink.shape[1], oy + ink.shape[0]))


# What a 4x6 shipping label looks like on the page, in inches. The long side goes past 6 because
# some stores add their own return barcodes to the end of the label.
LABEL_SHORT_IN = (3.3, 4.75)
LABEL_LONG_IN = (5.0, 8.6)
TALL_BAR_IN = 0.6   # tracking barcodes are at least this tall; order-number barcodes on packing slips aren't
MIN_TALL_BARS = 20


def _tall_bars(ink: np.ndarray, length: int) -> int:
    """Most vertical bars, each at least `length` px tall, crossed by any one row."""
    if ink.shape[0] < length:
        return 0
    total = np.cumsum(np.pad(ink.astype(np.int32), ((1, 0), (0, 0))), axis=0)
    solid = (total[length:] - total[:-length]) == length
    starts = solid & ~np.pad(solid, ((0, 0), (1, 0)))[:, :-1]
    return int(starts.sum(axis=1).max())


def _looks_like_label(ink: np.ndarray, b: Box, dpi: float) -> bool:
    """Label-sized, with a tall barcode whose bars run along the long side."""
    w, h = (b.x1 - b.x0) / dpi, (b.y1 - b.y0) / dpi
    if not (LABEL_SHORT_IN[0] <= min(w, h) <= LABEL_SHORT_IN[1] and LABEL_LONG_IN[0] <= max(w, h) <= LABEL_LONG_IN[1]):
        return False
    part = ink[b.y0:b.y1, b.x0:b.x1]
    return _tall_bars(part.T if w > h else part, round(TALL_BAR_IN * dpi)) >= MIN_TALL_BARS


def _split_at_rules(ink: np.ndarray, b: Box, dpi: float) -> list[Box]:
    """The parts of a block on either side of thin lines (solid or dashed) that run right across it."""
    parts: list[Box] = []
    dash, thin = round(0.15 * dpi), round(0.05 * dpi)
    for axis in (0, 1):
        block = ink[b.y0:b.y1, b.x0:b.x1]
        lines = block if axis == 0 else block.T
        # A row is part of a rule if ink, ignoring dash-sized gaps, covers most of its length.
        across = np.array([len(row) - sum(e - s for s, e in _runs(row, False) if e - s > dash)
                           >= 0.85 * len(row) for row in lines])
        rules = [(s, e) for s, e in _runs(across, True) if e - s <= thin]
        if not rules:
            continue
        for s, e in zip([0] + [r[1] for r in rules], [r[0] for r in rules] + [len(lines)]):
            seg = lines[s:e]
            if not seg.any():
                continue
            rows, cols = np.flatnonzero(seg.any(axis=1)), np.flatnonzero(seg.any(axis=0))
            r0, r1, c0, c1 = s + int(rows[0]), s + int(rows[-1]) + 1, int(cols[0]), int(cols[-1]) + 1
            parts.append(Box(b.x0 + c0, b.y0 + r0, b.x0 + c1, b.y0 + r1) if axis == 0
                         else Box(b.x0 + r0, b.y0 + c0, b.x0 + r1, b.y0 + c1))
    return parts


def _choose_block(ink: np.ndarray, blocks: list[Box], dpi: float) -> Box:
    """The label among the page's blocks: normally the largest one.

    Return pages often put a packing slip or instructions on the same sheet, separated from
    the label only by a line. If the largest block isn't a label by itself, look for one among
    the other blocks and on either side of such lines.
    """
    best = max(blocks, key=lambda b: b.area)
    if _looks_like_label(ink, best, dpi):
        return best
    parts = blocks + [p for b in blocks for p in _split_at_rules(ink, b, dpi)]
    return max((p for p in parts if _looks_like_label(ink, p, dpi)), key=lambda b: b.area, default=best)


class BlankPage(ValueError):
    pass


def find_label_box(page: pymupdf.Page, cfg: dict, analysis_dpi: int = 150) -> pymupdf.Rect:
    """Return the label's bounding box in page points (displayed orientation)."""
    pix = page.get_pixmap(dpi=analysis_dpi, colorspace=pymupdf.csGRAY, alpha=False)
    gray = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width)
    ink = gray < 240  # low bar so faint antialiased border lines still join the label
    if not ink.any():
        raise BlankPage("page is blank")
    blocks: list[Box] = []
    _xy_cut(ink, 0, 0, max(2, round(cfg["min_gap_in"] * analysis_dpi)), blocks)
    best = _choose_block(ink, blocks, analysis_dpi)
    k = 72.0 / analysis_dpi
    m = cfg["margin_in"] * 72.0
    r = pymupdf.Rect(best.x0 * k - m, best.y0 * k - m, best.x1 * k + m, best.y1 * k + m)
    page_rect = pymupdf.Rect(0, 0, pix.width * k, pix.height * k)
    return r & page_rect


def label_size_px(cfg: dict) -> tuple[int, int]:
    return round(cfg["label_width_in"] * cfg["dpi"]), round(cfg["label_height_in"] * cfg["dpi"])


def render_label(page: pymupdf.Page, cfg: dict, target: tuple[int, int] | None = None,
                 shift: int = 0) -> Image.Image:
    """Crop, rotate and scale one PDF page to a black-and-white label image of `target` px.

    `shift` px to the right makes up for a printer that prints off-centre. The printer can't
    reach that much of the far edge, so wide labels are scaled to what is left.
    """
    tw, th = target or label_size_px(cfg)
    usable = tw - abs(shift)
    box = find_label_box(page, cfg)
    rotate = (box.width > box.height) != (tw > th)
    cw, ch = (box.height, box.width) if rotate else (box.width, box.height)
    zoom = min(usable / cw, th / ch)

    # Render at exactly the printer's resolution so barcode bars land on whole dots.
    pix = page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), clip=None, colorspace=pymupdf.csGRAY, alpha=False)
    img = Image.frombytes("L", (pix.width, pix.height), pix.samples)
    img = img.crop((round(box.x0 * zoom), round(box.y0 * zoom), round(box.x1 * zoom), round(box.y1 * zoom)))
    if rotate:
        img = img.transpose(Image.Transpose.ROTATE_270 if cfg["rotate_landscape"] == "clockwise"
                            else Image.Transpose.ROTATE_90)
    if img.width > usable or img.height > th:  # rounding guard
        img.thumbnail((usable, th), Image.Resampling.LANCZOS)

    canvas = Image.new("L", (tw, th), 255)
    left = min(max((tw - img.width) // 2 + shift, 0), tw - img.width)
    canvas.paste(img, (left, (th - img.height) // 2))
    thr = cfg["bw_threshold"]
    return canvas.point(lambda v: 0 if v < thr else 255)


def render_pdf(src: Path | bytes, cfg: dict, target: tuple[int, int] | None = None, shift: int = 0) -> list[Image.Image]:
    # Open from memory: a PDF that fails to parse must not leave a handle on the file,
    # or it can't be moved to Failed/ afterwards.
    data = src if isinstance(src, (bytes, bytearray)) else Path(src).read_bytes()
    with pymupdf.open(stream=data, filetype="pdf") as doc:
        if doc.page_count == 0:
            raise ValueError("PDF has no pages")
        limit = int(cfg.get("max_pages", 50))
        if doc.page_count > limit:
            raise ValueError(f"PDF has {doc.page_count} pages; Label Bridge prints at most {limit} at once "
                             "(max_pages in config.json)")
        for p in doc:  # a giant page would need a huge bitmap just to find the label
            if max(p.rect.width, p.rect.height) > MAX_PAGE_SIDE_PT:
                raise ValueError(f"page {p.number + 1} is {p.rect.width / 72:.0f} x {p.rect.height / 72:.0f} "
                                 "inches; that isn't a shipping label")
        images = []
        for p in doc:
            try:
                images.append(render_label(p, cfg, target, shift))
            except BlankPage:  # web pages printed to PDF often end with an empty page
                log.info("skipped page %d: it is blank", p.number + 1)
        if not images:
            raise BlankPage("the PDF is blank")
        return images


# --------------------------------------------------------------------------- printing

def list_printers() -> list[str]:
    import win32print
    flags = win32print.PRINTER_ENUM_LOCAL | win32print.PRINTER_ENUM_CONNECTIONS
    return [p[2] for p in win32print.EnumPrinters(flags)]


# Official driver download pages, matched against the printer's brand or model (lower case).
# Label Bridge links to them rather than shipping drivers: they belong to the printer makers.
DRIVER_PAGES = (
    # Quin Technology's driver finder (labelife.net). Quin builds the D450 and many
    # white-label thermal printers sold under other names, including Phomemo models.
    (("d450", "d-450", "d520", "d530", "quin", "labelife", "phomemo", "pm-241", "pm241",
      "pm-246", "giraffe", "qy300"), "https://labelife.net/#/printers"),
)


def driver_page(brand: str) -> str:
    """Where to download the Windows driver for this brand/model: the maker's page, or a web search."""
    import urllib.parse
    b = brand.strip().lower()
    for keys, url in DRIVER_PAGES:
        if b and any(k in b for k in keys):
            return url
    query = f"{brand.strip() or '4x6 thermal'} label printer driver download Windows"
    return "https://www.google.com/search?q=" + urllib.parse.quote_plus(query)


def connected_usb_printers() -> list[str]:
    """Model names that USB printers report about themselves (e.g. "D450"), with or without a driver."""
    script = ("Get-PnpDevice -PresentOnly | Where-Object InstanceId -like 'USBPRINT\\*' | ForEach-Object { "
              "(Get-PnpDeviceProperty -InstanceId $_.InstanceId -KeyName DEVPKEY_Device_BusReportedDeviceDesc "
              "-ErrorAction SilentlyContinue).Data }")
    try:
        out = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", script],
                             capture_output=True, text=True, timeout=20,
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    return list(dict.fromkeys(line.strip() for line in out.splitlines() if line.strip()))


def find_printer(cfg: dict) -> str:
    names = list_printers()
    want = cfg.get("printer") or "auto"
    if want != "auto":
        if want in names:
            return want
        raise RuntimeError(f"printer {want!r} isn't installed; choose one in {APP_NAME} settings")
    for n in names:
        if any(h in n.lower() for h in LABEL_PRINTER_HINTS):
            return n
    raise RuntimeError("no label printer found. Install its driver, or pick your printer in Label Bridge settings")


class PrinterNotReady(RuntimeError):
    """The printer is installed but can't print right now (offline, paused, out of labels...)."""


# Windows PRINTER_STATUS_* / JOB_STATUS_* bits worth telling the user about, most useful first.
_PRINTER_PROBLEMS = (
    (0x00000080, "is offline. Check that it's turned on and plugged in"),          # OFFLINE
    (0x00001000, "is offline. Check that it's turned on and plugged in"),          # NOT_AVAILABLE
    (0x00000001, "has its print queue paused in Windows"),                          # PAUSED
    (0x00000010, "is out of labels"),                                               # PAPER_OUT
    (0x00000008, "has a label jam"),                                                # PAPER_JAM
    (0x00400000, "has its cover open"),                                             # DOOR_OPEN
    (0x00100000, "needs attention. Check the printer"),                             # USER_INTERVENTION
    (0x00000040, "has a paper problem"),                                            # PAPER_PROBLEM
    (0x00000002, "reports an error. Check the printer"),                            # ERROR
)
_JOB_PROBLEMS = (
    (0x0020, "is offline. Check that it's turned on and plugged in"),               # JOB_STATUS_OFFLINE
    (0x0040, "is out of labels"),                                                   # JOB_STATUS_PAPEROUT
    (0x0400, "needs attention. Check the printer"),                                 # JOB_STATUS_USER_INTERVENTION
    (0x0200, "is blocked by an earlier stuck job. Clear the Windows print queue"),  # JOB_STATUS_BLOCKED_DEVQ
    (0x0002, "reports an error. Check the printer"),                                # JOB_STATUS_ERROR
    (0x0001, "has its print queue paused in Windows"),                              # JOB_STATUS_PAUSED
)
WORK_OFFLINE = 0x00000400  # PRINTER_ATTRIBUTE_WORK_OFFLINE: unplugged USB or "Use printer offline"


def printer_problem(printer: str) -> str | None:
    """Why `printer` can't print right now, or None if Windows thinks it's ready."""
    import win32print
    h = win32print.OpenPrinter(printer)
    try:
        info = win32print.GetPrinter(h, 2)
    finally:
        win32print.ClosePrinter(h)
    if info["Attributes"] & WORK_OFFLINE:
        return f"{printer} is offline. Check that it's turned on and plugged in (USB cable / Bluetooth)"
    for bit, text in _PRINTER_PROBLEMS:
        if info["Status"] & bit:
            return f"{printer} {text}"
    if stuck_jobs(printer):
        return f"{printer} {STUCK_TEXT}"
    return None


def is_stuck_message(message: str) -> bool:
    return STUCK_TEXT in message


def _job_problem(printer: str, job_id: int, wait_s: float = 20.0) -> str | None:
    """Watch a just-sent job until it finishes. None = it printed.

    Some printers (the D450, for one) can hang mid-label without Windows flagging
    any error: the job just sits at "Printing". A label normally leaves the queue
    within a few seconds, so one still there after `wait_s` is treated as stuck.
    """
    import win32print
    deadline = time.monotonic() + wait_s
    h = win32print.OpenPrinter(printer)
    try:
        while time.monotonic() < deadline:
            try:
                job = win32print.GetJob(h, job_id, 1)
            except Exception:
                return None  # job left the queue: it was sent to the printer
            if job["Status"] & _JOB_DONE:
                return None
            for bit, text in _JOB_PROBLEMS:
                if job["Status"] & bit:
                    return f"{printer} {text}"
            time.sleep(0.5)
    finally:
        win32print.ClosePrinter(h)
    return printer_problem(printer) or f"{printer} {STUCK_TEXT}"


# ---- stuck labels ------------------------------------------------------------
# A job that stays in the Windows queue without finishing means the printer has
# hung (it happens with no error shown). Until it's cleared, every new label
# would queue up behind it and then come out all at once, so new labels are
# refused and the user gets a short checklist plus "print it again" / "cancel".

STUCK_AFTER_S = 45
STUCK_TEXT = "seems to be stuck: a label has been sitting in the print queue without printing"
_JOB_DONE = 0x0080 | 0x1000 | 0x0100 | 0x0004  # PRINTED | COMPLETE | DELETED | DELETING
JOB_CONTROL_DELETE = 5
STUCK_FILE = DATA_DIR / "stuck.json"  # labels to offer to reprint, shared with the fix window
_first_seen: dict[tuple[str, int], float] = {}
_seen_lock = threading.Lock()

# Checklist shown on the PC and sent to the phone; most likely fix first.
FIX_STEPS = (
    "Turn the printer off, unplug its USB cable for 10 seconds, plug it back in and turn it on.",
    "Check the label roll feeds straight. The printing side faces up: scratch a label with a fingernail, "
    "and the side that turns dark is the one that prints.",
    "Close the lid firmly until it clicks.",
    "Hold the printer's feed button for about 2 seconds so it feeds a label and finds the gaps again.",
)


def queue_jobs(printer: str) -> list[dict]:
    """Jobs in the Windows queue that haven't finished (printed / deleted jobs are left out)."""
    import win32print
    import win32timezone  # noqa: F401  EnumJobs returns submit times that need it; PyInstaller misses it otherwise
    h = win32print.OpenPrinter(printer)
    try:
        jobs = win32print.EnumJobs(h, 0, 999, 1)
    finally:
        win32print.ClosePrinter(h)
    return [j for j in jobs if not j["Status"] & _JOB_DONE]


def stuck_jobs(printer: str) -> list[dict]:
    """Unfinished jobs that have been in the queue for STUCK_AFTER_S or longer."""
    now = time.monotonic()
    jobs = queue_jobs(printer)
    with _seen_lock:
        live = {(printer, j["JobId"]) for j in jobs}
        for key in [k for k in _first_seen if k[0] == printer and k not in live]:
            del _first_seen[key]
        stuck = [j for j in jobs if now - _first_seen.setdefault((printer, j["JobId"]), now) >= STUCK_AFTER_S]
    if stuck:
        remember_stuck([j["pDocument"] for j in stuck])
    return stuck


def label_name(doc: str) -> str:
    """The original file name, without the phone_/reprint prefixes added on the PC."""
    import re
    return re.sub(r"^(phone_)?(reprint_)?(\d{8}-\d{6}(-\d{3})?_)?", "", doc) or doc


def remember_stuck(docs: list[str]) -> None:
    try:
        known = json.loads(STUCK_FILE.read_text(encoding="utf-8")) if STUCK_FILE.exists() else []
        merged = list(dict.fromkeys([*known, *docs]))
        if merged != known:
            STUCK_FILE.write_text(json.dumps(merged), encoding="utf-8")
    except Exception:
        log.exception("could not save the stuck label list")


def remembered_stuck() -> list[str]:
    try:
        return json.loads(STUCK_FILE.read_text(encoding="utf-8")) if STUCK_FILE.exists() else []
    except Exception:
        return []


def _inside(folder: Path, name: str) -> Path | None:
    """folder/name if `name` is a plain .pdf file name that stays inside `folder`, else None."""
    if (not name or name != Path(name).name or any(c in name for c in ':\\/') or name in (".", "..")
            or not name.lower().endswith(".pdf")):
        return None
    p = (folder / name).resolve()
    return p if p.parent == folder.resolve() else None


def fix_stuck(cfg: dict, reprint: bool) -> dict:
    """Cancel every unfinished job on the label printer; optionally print one fresh copy of each.

    Several copies of the same label (sent again while it was stuck) are reprinted
    once. Reprints go through the Inbox like any other label. Returns a summary
    for the fix window and the phone.
    """
    import win32print
    printer = find_printer(cfg)
    jobs = queue_jobs(printer)
    docs = list(dict.fromkeys([*remembered_stuck(), *(j["pDocument"] for j in jobs)]))
    h = win32print.OpenPrinter(printer)
    try:
        for j in jobs:
            try:
                win32print.SetJob(h, j["JobId"], 0, None, JOB_CONTROL_DELETE)
            except Exception as e:
                log.warning("could not cancel job %s: %s", j["JobId"], e)
    finally:
        win32print.ClosePrinter(h)
    deadline = time.monotonic() + 20
    while queue_jobs(printer) and time.monotonic() < deadline:  # a hung job can take a few seconds to go
        time.sleep(0.5)
    left = len(queue_jobs(printer))
    log.info("cleared %d stuck job(s) on %s%s", len(jobs) - left, printer, f" ({left} still there)" if left else "")
    STUCK_FILE.unlink(missing_ok=True)

    reprinted, missing, queued_names = [], [], []
    if reprint:
        seen: set[str] = set()
        for doc in docs:
            # Job names come from the Windows print queue, where any program (or a web page's
            # title) can set them: only plain file names inside Printed/ or Failed/ are used.
            printed, failed = _inside(cfg["printed_dir"], doc), _inside(cfg["failed_dir"], doc)
            original = label_name(doc)
            if printed is None or failed is None:
                log.warning("not reprinting %r: not a plain file name", doc)
                continue
            if original in seen:
                continue
            seen.add(original)
            if not printed.exists() and not failed.exists():
                missing.append(original)
                continue
            stamp = _dt.datetime.now().strftime("%Y%m%d-%H%M%S-%f")[:-3]
            name = f"phone_reprint_{stamp}_{original}"[:120]
            cfg["inbox"].mkdir(parents=True, exist_ok=True)
            part = cfg["inbox"] / (name + ".part")
            if printed.exists():
                shutil.copy2(printed, part)          # keep the Printed/ history
            else:                                    # never sent: take it back out of Failed/
                shutil.move(str(failed), str(part))
                failed.with_suffix(failed.suffix + ".error.txt").unlink(missing_ok=True)
            part.rename(cfg["inbox"] / name)
            reprinted.append(original)
            queued_names.append(name)
        log.info("reprinting %s", ", ".join(reprinted) or "nothing")
    detail = (f"Cleared {len(jobs) - left} stuck label(s)." if jobs else "Nothing was stuck in the print queue.")
    if left:
        detail += f" {left} wouldn't clear: turn the printer off and on, then try again."
    if reprinted:
        detail += f" Printing again: {', '.join(reprinted)}."
    if missing:
        detail += f" Couldn't find {', '.join(missing)} to print again; send it again."
    return {"cleared": len(jobs) - left, "left": left, "reprinted": reprinted,
            "queued": queued_names, "missing": missing, "detail": detail}


def printer_health(cfg: dict) -> tuple[bool, str]:
    """(ready, message) for the settings window, the tray and the phone app."""
    if cfg["preview_only"]:
        return True, "Preview only (not printing)"
    try:
        name = find_printer(cfg)
    except Exception as e:
        return False, str(e)
    try:
        problem = printer_problem(name)
    except Exception as e:
        return False, f"{name}: {e}"
    return (False, problem) if problem else (True, name)


def paper_sizes(printer: str) -> list[tuple[int, str, tuple[int, int]]]:
    """(paper id, name, (width, height) in 0.1 mm) for every paper the driver offers."""
    import win32con
    import win32print
    h = win32print.OpenPrinter(printer)
    try:
        port = win32print.GetPrinter(h, 2)["pPortName"]
    finally:
        win32print.ClosePrinter(h)
    names = [n.strip("\0") for n in win32print.DeviceCapabilities(printer, port, win32con.DC_PAPERNAMES)]
    ids = win32print.DeviceCapabilities(printer, port, win32con.DC_PAPERS)
    sizes = win32print.DeviceCapabilities(printer, port, win32con.DC_PAPERSIZE)
    sizes = [(s["x"], s["y"]) if isinstance(s, dict) else tuple(s) for s in sizes]
    return list(zip(ids, names, sizes))


def choose_paper(printer: str, cfg: dict) -> int | None:
    """Driver paper id to use, or None if the driver has no 4x6 size (then a custom size is set)."""
    papers = paper_sizes(printer)
    want = cfg.get("paper") or "auto"
    if want != "auto":
        for pid, name, _ in papers:
            if name == want:
                return pid
        log.warning("paper %r not offered by %s; picking the 4x6 size automatically", want, printer)
    legacy = cfg.get("paper_name_contains")  # older config files
    if legacy:
        for pid, name, _ in papers:
            if legacy in name:
                return pid
    tw, th = round(cfg["label_width_in"] * 254), round(cfg["label_height_in"] * 254)
    best, best_err = None, 80  # tolerate up to 8 mm total so 100x150 mm matches 4x6"
    for pid, _, (w, h) in papers:
        err = min(abs(w - tw) + abs(h - th), abs(w - th) + abs(h - tw))
        if err < best_err:
            best, best_err = pid, err
    return best


@contextlib.contextmanager
def printer_dc(cfg: dict):
    """Yield (win32ui DC, printer name, (width, height) printable px) set up for a 4x6 label."""
    import win32con
    import win32gui
    import win32print
    import win32ui

    printer = find_printer(cfg)
    paper = choose_paper(printer, cfg)
    h = win32print.OpenPrinter(printer)
    try:
        dm = win32print.GetPrinter(h, 2)["pDevMode"]
        dm.Orientation = win32con.DMORIENT_PORTRAIT
        dm.Copies = 1
        dm.Fields |= win32con.DM_ORIENTATION | win32con.DM_COPIES | win32con.DM_PAPERSIZE
        if paper is not None:
            dm.PaperSize = paper
            dm.Fields &= ~(win32con.DM_PAPERLENGTH | win32con.DM_PAPERWIDTH)
        else:
            dm.PaperSize = 256  # DMPAPER_USER
            dm.PaperWidth = round(cfg["label_width_in"] * 254)
            dm.PaperLength = round(cfg["label_height_in"] * 254)
            dm.Fields |= win32con.DM_PAPERLENGTH | win32con.DM_PAPERWIDTH
        win32print.DocumentProperties(0, h, printer, dm, dm, win32con.DM_IN_BUFFER | win32con.DM_OUT_BUFFER)
    finally:
        win32print.ClosePrinter(h)

    dc = win32ui.CreateDCFromHandle(win32gui.CreateDC("WINSPOOL", printer, dm))
    try:
        size = dc.GetDeviceCaps(win32con.HORZRES), dc.GetDeviceCaps(win32con.VERTRES)
        yield dc, printer, size
    finally:
        dc.DeleteDC()


def print_pdf(src: Path | bytes, cfg: dict, doc_name: str, report: dict | None = None) -> list[Image.Image]:
    """Render a PDF at the printer's own resolution and print one label per page.

    Raises PrinterNotReady (nothing is sent) if the printer is offline, paused or
    out of labels. If the job is accepted but then sits in the Windows queue,
    report["problem"] says why; it will print once the printer is fixed.
    """
    if cfg["preview_only"]:
        return render_pdf(src, cfg)
    from PIL import ImageWin
    problem = printer_problem(find_printer(cfg))
    if problem:  # don't queue a label that would print hours later, out of the blue
        raise PrinterNotReady(problem)
    with printer_dc(cfg) as (dc, printer, (pw, ph)):
        images = render_pdf(src, cfg, (pw, ph), round(cfg["shift_right_in"] * pw / cfg["label_width_in"]))
        job_id = dc.StartDoc(doc_name)
        for img in images:
            dc.StartPage()
            ImageWin.Dib(img).draw(dc.GetHandleOutput(), (0, 0, pw, ph))
            dc.EndPage()
        dc.EndDoc()
    log.info("sent %d label(s) from %s to %s", len(images), doc_name, printer)
    if job_id:
        stuck = _job_problem(printer, job_id, wait_s=20 + 3 * len(images))
        if stuck:
            log.warning("%s is waiting in the Windows print queue: %s", doc_name, stuck)
            if is_stuck_message(stuck):
                remember_stuck([doc_name])
            if report is not None:
                report["problem"] = stuck
    return images


def test_label_pdf() -> bytes:
    """A letter page with a 4x6 label in one corner plus 'instructions' text, like a carrier PDF."""
    doc = pymupdf.open()
    page = doc.new_page(width=612, height=792)
    x0, y0, x1, y1 = 36, 36, 36 + 288, 36 + 432
    page.draw_rect(pymupdf.Rect(x0, y0, x1, y1), color=(0, 0, 0), width=3)
    page.insert_text((x0 + 16, y0 + 40), APP_NAME, fontsize=26, fontname="helv")
    page.insert_text((x0 + 16, y0 + 66), "Test label", fontsize=16, fontname="helv")
    page.insert_text((x0 + 16, y0 + 92), _dt.datetime.now().strftime("%Y-%m-%d %H:%M"), fontsize=11)
    page.draw_line((x0, y0 + 110), (x1, y0 + 110), width=2)
    lines = ["If the border is just inside the", "edges of the label, you're all set.",
             "", "Edges cut off? Raise margin_in.", "Text too faint? Raise bw_threshold."]
    for i, s in enumerate(lines):
        page.insert_text((x0 + 16, y0 + 138 + i * 18), s, fontsize=12)
    bars = [3, 1, 2, 1, 1, 3, 1, 2, 2, 1, 3, 1, 1, 2, 2, 1, 1, 3, 2, 1, 1, 2, 3, 1, 2, 1, 1, 3, 1, 2]
    x, unit = x0 + 24.0, 240 / sum(bars)
    for i, b in enumerate(bars):
        if i % 2 == 0:
            page.draw_rect(pymupdf.Rect(x, y1 - 150, x + b * unit, y1 - 40), color=None, fill=(0, 0, 0))
        x += b * unit
    page.insert_text((x0 + 340, 120), "Instructions (should NOT print):", fontsize=10)
    page.insert_text((x0 + 340, 136), "Fold here and attach to package.", fontsize=10)
    data = doc.tobytes()
    doc.close()
    return data


# --------------------------------------------------------------------------- hot folder

def save_previews(images: list[Image.Image], src: Path, cfg: dict) -> list[Path]:
    cfg["preview_dir"].mkdir(parents=True, exist_ok=True)
    out = []
    for i, img in enumerate(images, 1):
        p = cfg["preview_dir"] / f"{src.stem}{'' if len(images) == 1 else f'_p{i}'}.png"
        img.save(p)
        out.append(p)
    return out


def _unique_dest(folder: Path, name: str) -> Path:
    folder.mkdir(parents=True, exist_ok=True)
    dest = folder / name
    if dest.exists():
        stamp = _dt.datetime.now().strftime("%Y%m%d-%H%M%S")
        dest = folder / f"{Path(name).stem}_{stamp}{Path(name).suffix}"
    return dest


def _move(src: Path, folder: Path) -> Path:
    """Rename into folder; only copy+delete across drives, and never leave a duplicate behind."""
    dest = _unique_dest(folder, src.name)
    try:
        os.rename(src, dest)
    except OSError as e:
        if getattr(e, "winerror", None) != 17:  # 17 = ERROR_NOT_SAME_DEVICE
            raise
        shutil.copy2(src, dest)
        try:
            os.remove(src)
        except OSError:
            dest.unlink(missing_ok=True)
            raise
    return dest


def _record(path: Path, status: str, detail: str) -> None:
    if path.name.startswith("phone_"):  # only the phone server waits on results
        RESULTS[path.name] = (status, detail)


def process_file(path: Path, cfg: dict) -> bool:
    log.info("processing %s", path.name)
    report: dict = {}
    try:
        images = print_pdf(path, cfg, path.name, report)
        save_previews(images, path, cfg)
        if cfg["preview_only"]:
            log.info("preview_only is on; previews written for %s", path.name)
    except Exception as e:
        err = traceback.format_exc()
        if isinstance(e, RuntimeError):  # printer missing / offline: a plain message is enough
            log.error("not printed %s: %s", path.name, e)
        else:
            log.error("failed on %s:\n%s", path.name, err)
        try:
            dest = _move(path, cfg["failed_dir"])
            dest.with_suffix(dest.suffix + ".error.txt").write_text(
                f"{_dt.datetime.now():%Y-%m-%d %H:%M:%S}  {path.name}\n\n{err}", encoding="utf-8")
        except Exception:
            log.exception("could not move %s to Failed/", path.name)
        detail = str(e) if isinstance(e, RuntimeError) else err.strip().splitlines()[-1]
        if is_stuck_message(detail):
            # Not sent (it's in Failed/): an earlier label is stuck. "Print it again" prints this one too.
            remember_stuck([path.name])
            _record(path, "blocked", detail)
            on_event("stuck", detail)
            return False
        _record(path, "failed", detail)
        on_event("error", f"Couldn't print {path.name}: {detail}")
        return False
    if report.get("problem"):
        problem = report["problem"]
        if is_stuck_message(problem):
            _record(path, "stuck", problem)
            on_event("stuck", problem)
        else:
            # Windows accepted it but it isn't coming out; it prints once the printer is fixed.
            _record(path, "stuck", f"waiting in the PC's print queue: {problem}")
            on_event("warning", f"{path.name} is waiting: {problem}")
    else:
        _record(path, "printed", f"{len(images)} label(s)")
        if not cfg["preview_only"]:
            STUCK_FILE.unlink(missing_ok=True)  # printing works again; don't offer old labels later
    try:
        _move(path, cfg["printed_dir"])
    except Exception:
        log.exception("printed %s but could not move it to Printed/", path.name)
    return True


def _is_ready(path: Path) -> bool:
    """True once nothing else has the file open for writing (e.g. a browser download)."""
    try:
        with open(path, "rb+"):
            return True
    except OSError:
        return False


def _list_pdfs(folder: Path) -> set[Path]:
    try:
        return {p for p in folder.iterdir() if p.is_file() and p.suffix.lower() == ".pdf"}
    except OSError:  # e.g. Google Drive not mounted yet right after login
        return set()


def _prepare_folders(cfg: dict) -> None:
    for key in PATH_KEYS:
        cfg[key].mkdir(parents=True, exist_ok=True)
    for extra in cfg["extra_inboxes"]:
        try:
            extra.mkdir(parents=True, exist_ok=True)
        except OSError:
            log.warning("extra inbox %s not available yet; will keep checking", extra)


def describe_printer(cfg: dict) -> str:
    if cfg["preview_only"]:
        return "PREVIEW ONLY"
    try:
        return find_printer(cfg)
    except Exception as e:
        return f"none ({e})"


def watch(cfg: dict, stop: threading.Event | None = None) -> None:
    """Poll the inboxes until `stop` is set. `cfg` is updated in place when config.json changes."""
    stop = stop or threading.Event()
    _prepare_folders(cfg)
    log.info("%s %s watching %s (printer: %s)", APP_NAME, VERSION,
             ", ".join(map(str, [cfg["inbox"], *cfg["extra_inboxes"]])), describe_printer(cfg))
    import phone_server
    phone_server.start(cfg, RESULTS)
    cfg_mtime = CONFIG_PATH.stat().st_mtime if CONFIG_PATH.exists() else 0
    last_size: dict[Path, int] = {}
    # Files already attempted but still in the Inbox (their move failed). Keyed by
    # (path, mtime, size) so a re-dropped file with the same name is picked up again,
    # but a stuck one is never printed twice.
    attempted: set[tuple[Path, float, int]] = set()
    last_health: tuple[bool, str] | None = None
    next_health_check = 0.0
    while not stop.is_set():
        try:
            if time.monotonic() >= next_health_check:  # warn when the printer goes missing/offline
                next_health_check = time.monotonic() + 10
                health = printer_health(cfg)
                HEALTH[:] = health
                if health != last_health:
                    if not health[0]:
                        log.warning("printer not ready: %s", health[1])
                        on_event("stuck" if is_stuck_message(health[1]) else "warning", health[1])
                    elif last_health is not None:
                        log.info("printer ready: %s", health[1])
                        on_event("info", f"{health[1]} is ready")
                    last_health = health

            mtime = CONFIG_PATH.stat().st_mtime if CONFIG_PATH.exists() else 0
            if mtime != cfg_mtime:
                cfg_mtime = mtime
                try:
                    new = load_config()
                except Exception:
                    log.exception("config.json is invalid; keeping the previous settings")
                else:
                    cfg.clear()
                    cfg.update(new)
                    _prepare_folders(cfg)
                    phone_server.start(cfg, RESULTS)  # no-op if already running
                    log.info("settings reloaded (printer: %s)", describe_printer(cfg))

            inboxes = [cfg["inbox"], *cfg["extra_inboxes"]]
            current = set().union(*(_list_pdfs(f) for f in inboxes))
            for p in sorted(current):
                st = p.stat()
                if (p, st.st_mtime, st.st_size) in attempted:
                    continue
                if st.st_size > 0 and last_size.get(p) == st.st_size and _is_ready(p):
                    last_size.pop(p, None)
                    attempted.add((p, st.st_mtime, st.st_size))
                    process_file(p, cfg)
                else:
                    last_size[p] = st.st_size
            for gone in set(last_size) - current:
                last_size.pop(gone, None)
            attempted = {a for a in attempted if a[0] in current}
        except Exception:
            log.exception("watch loop error")
        stop.wait(cfg["poll_seconds"])


MUTEX_NAME = "Local\\LabelPrinterHotFolder"


def is_running() -> bool:
    import win32api
    import win32event
    try:
        h = win32event.OpenMutex(0x00100000, False, MUTEX_NAME)  # SYNCHRONIZE
    except Exception:
        return False
    win32api.CloseHandle(h)
    return True


def _claim_single_instance():
    import win32api
    import win32event
    import winerror
    mutex = win32event.CreateMutex(None, False, MUTEX_NAME)
    if win32api.GetLastError() == winerror.ERROR_ALREADY_EXISTS:
        return None
    return mutex


def self_command(*args: str) -> list[str]:
    """Command line that runs this program again with `args` (works frozen or from source)."""
    if FROZEN:
        return [sys.executable, *args]
    exe = Path(sys.executable)
    pyw = exe.with_name(exe.name.replace("python", "pythonw", 1)) if "pythonw" not in exe.name else exe
    return [str(pyw if pyw.exists() else exe), str(Path(__file__).resolve()), *args]


def launch(*args: str) -> None:
    subprocess.Popen(self_command(*args), close_fds=True,
                     creationflags=getattr(subprocess, "DETACHED_PROCESS", 0))


def _setup_logging(console: bool) -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    handlers: list[logging.Handler] = [
        logging.handlers.RotatingFileHandler(LOG_PATH, maxBytes=1_000_000, backupCount=2, encoding="utf-8")]
    if console and sys.stdout is not None:  # windowed builds have no console
        handlers.append(logging.StreamHandler(sys.stdout))
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s", handlers=handlers)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd")
    w = sub.add_parser("watch")
    w.add_argument("--no-tray", action="store_true")
    sub.add_parser("settings")
    sub.add_parser("fix")
    sub.add_parser("update")
    sub.add_parser("printers")
    sub.add_parser("test")
    for name in ("preview", "print"):
        sp = sub.add_parser(name)
        sp.add_argument("files", nargs="+", type=Path)
    args = ap.parse_args(argv)
    cmd = args.cmd or "watch"  # double-clicking LabelBridge.exe
    no_tray = getattr(args, "no_tray", False)

    _setup_logging(console=cmd != "watch" or no_tray)
    created = ensure_config()
    cfg = load_config()

    if cmd == "settings":
        import settings_gui
        settings_gui.run()
    elif cmd == "fix":
        import fix_gui
        fix_gui.run()
    elif cmd == "update":
        import updater
        updater.run_gui()
    elif cmd == "printers":
        for p in list_printers():
            print(p)
        print("\nselected:", describe_printer(cfg))
    elif cmd == "preview":
        for f in args.files:
            for p in save_previews(render_pdf(f, cfg), f, cfg):
                print(p)
    elif cmd == "print":
        for f in args.files:
            print_pdf(f, cfg, f.name)
    elif cmd == "test":
        print_pdf(test_label_pdf(), cfg, f"{APP_NAME} test label")
    elif cmd == "watch":
        mutex = _claim_single_instance()  # noqa: F841  (held for the process lifetime)
        if mutex is None:
            log.info("already running; opening settings instead")
            launch("settings")
            return 0
        if created:
            launch("settings")  # first run: pick a printer and see the pairing code
        if no_tray:
            try:
                watch(cfg)
            except KeyboardInterrupt:
                log.info("stopped")
        else:
            import tray
            tray.run(cfg)
    return 0


if __name__ == "__main__":
    sys.exit(main())
