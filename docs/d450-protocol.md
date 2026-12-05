# D450 printer language (for direct Bluetooth printing)

Captured 2026-12-05 by printing through the official Windows driver
(Quin "Label Printer" 2.16.0.0, `qy.inf`) into a file instead of the printer,
so no labels were used. A small encoder rebuilt the driver's output
**byte for byte** from the same image, for one-page and two-page jobs.

## Format: TSPL, uncompressed bitmap

Each label (page) is one block of plain-text TSPL commands, with CR LF line endings:

```
SIZE 102 mm,152 mm
REFERENCE 0,0
GAP 3.0 mm,0.0 mm
OFFSET 0 mm
DIRECTION 0,0
DENSITY 8
SPEED 4
SET TEAR ON
CLS
BITMAP 0,<y>,<width bytes>,<height>,1,<raw bitmap bytes>
PRINT 1,1
```

* **Resolution:** 203 dpi. A 4x6 label is 812 x 1218 dots, so the width is 102 bytes per row.
* **`BITMAP x,y,width_bytes,height,mode,data`:** `mode 1` = OR. The data is
  `width_bytes * height` raw bytes, row by row, most significant bit = leftmost dot.
  **1 = white, 0 = black** (inverted from what you might expect). There's no
  compression and no length prefix. The `\r\n` after the data ends it.
* **Blank rows are trimmed:** the driver sends only the rows from the first to the
  last row with any black (`y` = first inked row). An all-white page is sent in full.
* **Several labels:** the whole block, from `SIZE` to `PRINT 1,1`, is repeated per page.
* **Threshold:** the driver receives 1-bit-ready images from Label Bridge. On the
  phone, use the same black/white step as the PC (grey < 128 = black).

Reference encoder (Python, numpy):

```python
def tspl_page(img):
    ink = np.array(img.convert("L")) < 128
    h, w = ink.shape; wb = (w + 7) // 8
    padded = np.zeros((h, wb * 8), bool); padded[:, :w] = ink
    rows = np.where(padded.any(axis=1))[0]
    y0, y1 = (rows[0], rows[-1] + 1) if len(rows) else (0, h)
    bits = np.packbits(~padded[y0:y1], axis=1)
    return HEADER + f"BITMAP 0,{y0},{wb},{y1-y0},1,".encode() + bits.tobytes() + b"\r\nPRINT 1,1\r\n"
```

## Bluetooth (checked 2026-12-05 on a D450BT-Z)

* **Transport:** Classic Bluetooth serial (SPP). The printer pairs as `D450BT-Z` and offers
  `00001101-0000-1000-8000-00805F9B34FB` (plus a vendor UUID `fe010000-1234-5678-abcd-00805f9b34fb`).
  The phone app connects in about 0.4 s and a whole label goes through in well under a second;
  no chunking or waits are needed beyond 4 KB writes.
* **Replies:** the printer answers in plain text lines over the same connection.
  * Each label: `SSSGETPRINTING:DOING`, then `SSSGETPRINTING:DONE` when it has printed
    (about 2-4 s). The app waits for `DONE` and only then reports "printed".
  * A command it doesn't understand: `Cmd error:<the line>`. ESC/POS and the TSPL queries
    `~!T`, `~!I` and `ESC ! ?` all get `Cmd error`.
* **Don't send `ESC ! ?`.** It has no line ending, so the D450 glues it onto the next line
  (`SIZE ...`), rejects both, and the label never prints. This was the bug in the first
  phone builds: the phone reported success but nothing came out.
* **Margins:** labels sit to within about +-1.5 mm, so keep test patterns about 3 mm from the edge.
* **Phone implementation:** `android/app/src/main/java/com/labelbridge/app/Tspl.java` (encoder,
  byte-identical to the driver), `LabelRenderer.java` (crop/rotate/scale, a port of the PC's
  `find_label_box`/`render_label`) and `BluetoothPrinter.java` (connection).
