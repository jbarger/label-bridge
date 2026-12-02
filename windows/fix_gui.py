"""'Label stuck at the printer' help window: a short checklist plus Print again / Cancel."""
from __future__ import annotations

import logging
import threading
import tkinter as tk
from tkinter import ttk

import labelprinter as lp

log = logging.getLogger("labelprinter.fix")
MUTEX_NAME = "Local\\LabelBridgeFixWindow"


def _waiting_labels(cfg: dict) -> list[str]:
    """Distinct label names still in the queue or remembered as stuck."""
    names = list(lp.remembered_stuck())
    try:
        names += [j["pDocument"] for j in lp.queue_jobs(lp.find_printer(cfg))]
    except Exception:
        pass
    return list(dict.fromkeys(lp.label_name(n) for n in names))


class FixWindow:
    def __init__(self, root: tk.Tk):
        self.root = root
        self.cfg = lp.load_config()
        root.title(f"{lp.APP_NAME}: label stuck at the printer")
        root.resizable(False, False)
        ico = lp.RESOURCE_DIR / "labelbridge.ico"
        if ico.exists():
            try:
                root.iconbitmap(str(ico))
            except tk.TclError:
                pass

        f = ttk.Frame(root, padding=18)
        f.grid()
        try:
            printer = lp.find_printer(self.cfg)
        except Exception:
            printer = "The label printer"
        ttk.Label(f, text=f"{printer} has stopped printing", font=("Segoe UI", 12, "bold")).grid(
            row=0, column=0, columnspan=3, sticky="w")
        labels = _waiting_labels(self.cfg)
        waiting = ("Waiting: " + ", ".join(labels)) if labels else "No labels are waiting right now."
        ttk.Label(f, text="A label went to the printer but never came out (or came out blank). "
                          "New labels are held back so they don't all print at once later.\n\n" + waiting,
                  wraplength=470, justify="left").grid(row=1, column=0, columnspan=3, sticky="w", pady=(6, 10))

        ttk.Label(f, text="Try these, in order:", font=("Segoe UI", 10, "bold")).grid(
            row=2, column=0, columnspan=3, sticky="w")
        for i, step in enumerate(lp.FIX_STEPS, 1):
            ttk.Label(f, text=f"{i}.  {step}", wraplength=470, justify="left").grid(
                row=2 + i, column=0, columnspan=3, sticky="w", pady=2)
        r = 3 + len(lp.FIX_STEPS)

        self.result = ttk.Label(f, wraplength=470, justify="left", foreground="#1a5d1a")
        self.result.grid(row=r, column=0, columnspan=3, sticky="w", pady=(12, 6))
        r += 1
        self.again = ttk.Button(f, text="Fixed it: print the label again", command=lambda: self.run(True))
        self.again.grid(row=r, column=0, sticky="w")
        self.cancel = ttk.Button(f, text="Cancel the label", command=lambda: self.run(False))
        self.cancel.grid(row=r, column=1, sticky="w", padx=8)
        ttk.Button(f, text="Close", command=root.destroy).grid(row=r, column=2, sticky="e")
        root.attributes("-topmost", True)
        root.after(1500, lambda: root.attributes("-topmost", False))

    def run(self, reprint: bool) -> None:
        self.again.state(["disabled"])
        self.cancel.state(["disabled"])
        self.result.configure(text="Clearing the print queue…", foreground="#555")

        def work():
            try:
                res = lp.fix_stuck(self.cfg, reprint)
                text, color = res["detail"], ("#b00020" if res["left"] else "#1a5d1a")
            except Exception as e:
                log.exception("fix failed")
                text, color = f"Couldn't clear the queue: {e}", "#b00020"
            self.root.after(0, lambda: self.done(text, color))

        threading.Thread(target=work, daemon=True).start()

    def done(self, text: str, color: str) -> None:
        self.result.configure(text=text, foreground=color)
        self.again.state(["!disabled"])
        self.cancel.state(["!disabled"])


def run() -> None:
    import win32api
    import win32event
    import winerror
    mutex = win32event.CreateMutex(None, False, MUTEX_NAME)  # noqa: F841  one window at a time
    if win32api.GetLastError() == winerror.ERROR_ALREADY_EXISTS:
        return
    root = tk.Tk()
    FixWindow(root)
    root.mainloop()
