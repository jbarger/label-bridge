# Label Bridge

Print shipping labels on a 4x6 thermal label printer **without ever opening a print
dialog**. That works from your PC's folders and from your Android phone.

- **Windows:** drop a label PDF into the *Labels to Print* folder and it prints.
- **Android:** tap **Share → Label Bridge** on any label PDF, or use the normal
  **⋮ → Print** menu, and it prints on the label printer at your PC, or straight to a
  Bluetooth label printer such as the D450 with no PC at all (app 2.3+).

Carrier PDFs are usually a full letter page with the label in one corner plus
instructions. Label Bridge finds the label on the page, crops to it, rotates it to
portrait, and scales it to fill the 4x6 label. It renders in pure black and white
at the printer's own resolution, so barcodes stay sharp.

Works with any 4x6 printer that has a Windows driver, for example Rollo, Zebra,
MUNBYN, iDPRT, Polono, Phomemo, Jadens, Arkscan and D450.

## Install

### Windows (needed unless you print over Bluetooth)
1. Download **LabelBridge-Setup.exe** from the
   [latest release](https://github.com/jbarger/label-bridge/releases/latest) and run it.
2. Leave the three options ticked: start with Windows, allow phones on home Wi-Fi,
   and a desktop shortcut.
3. The settings window opens. Pick your printer (it usually picks itself), then
   click **Save and print a test label**.

Label Bridge then runs in the notification area (the orange label icon). Right-click
the icon for the labels folder, Settings, a test print, the log, or Quit.

Windows SmartScreen may warn that the installer is unrecognised, because it isn't
code-signed. Click **More info → Run anyway**.

### Android
1. Install **Label Bridge** from Google Play.
2. **Bluetooth printer (no PC):** pair the printer with the phone in Android's Bluetooth
   settings, then in Label Bridge tap **Choose Bluetooth printer…** and **Print a test
   label over Bluetooth**. The phone crops and sizes labels itself and sends them in the
   printer's TSPL language (see [docs/d450-protocol.md](docs/d450-protocol.md)). Tested
   with the D450; most 4x6 thermal printers with Bluetooth speak TSPL too.
3. **Through the PC instead:** open it, tap **Scan the PC's QR code** and point the camera at the square code
   in the PC's Label Bridge settings. (No camera? Type the **pairing code** shown
   there and tap **Find my PC on this Wi-Fi** while the settings window is open.)
Bluetooth and the PC can both be set up. Each one gets its own Share entry
(**Label Bridge · Bluetooth**, **Label Bridge · PC**) and its own printer in the
⋮ → Print menu, so you pick per label. If a Bluetooth printer won't print, **Not
printing? Run a printer check…** prints two small tests and builds a report to share.

4. To use the ⋮ → Print menu as well, tap **Turn on in the Print menu…** once.

For printing through the PC, the phone and PC must be on the same Wi-Fi, and Windows must treat that network as
**Private**. The settings window warns you if it is set to Public.

## Everyday use

| From | How |
|---|---|
| PC | Save or drag a PDF into **Documents\Label Bridge\Inbox** (desktop shortcut: *Labels to Print*) |
| Phone, Share | On a label PDF in Gmail, Drive, Files or Chrome, tap **Share → Label Bridge**. You can select several. |
| Phone, Print menu | In any app, tap **⋮ → Print**, choose the printer ending in **(Label Bridge)**, and print. Leave the paper size on Letter. |
| Anywhere | In settings, add a synced **Google Drive / OneDrive** folder under *Also watch*. Any PDF saved into it from anywhere prints. |

Before each label, Label Bridge checks that the printer is ready. If it is
unplugged, off, paused, out of labels or not installed at all, the label is **not**
queued (it would otherwise print hours later out of the blue). The PDF goes to
`Failed\` with the reason, and the tray icon and phone show what to fix. If the
printer stops partway, the phone shows ⚠ and the label prints once it's fixed.
The settings window shows a driver-install guide while no label printer is
installed. It reads the model a USB printer reports (such as "D450") and opens
that maker's driver download page (Quin's finder at labelife.net for D450 and
other Quin-built printers, a web search otherwise). Label Bridge doesn't ship
printer drivers: they belong to the printer makers. It spots the printer the
moment its driver is in place.

After printing, the PDF moves to `Printed\`. If something goes wrong it moves to
`Failed\`, with a `.error.txt` explaining why, and the tray icon pops up a
notification. `Previews\` keeps a PNG of exactly what was sent to the printer.

## Settings

The settings window covers the printer, label size, phone pairing, watched folders
and preview-only mode. **More settings…** opens `config.json`
(`%LOCALAPPDATA%\Label Bridge\config.json`) for the fine-tuning keys below.
Changes take effect within a couple of seconds.

| key | what it does |
|---|---|
| `margin_in` | white border around the label. Raise it if the edges get clipped |
| `min_gap_in` | how big a blank gap must be to separate the label from other page content. Lower it if instruction text is being included; raise it if part of the label is cut off |
| `shift_right_in` | moves the print sideways on the label, in inches, if the left and right margins are uneven. Use half the difference between the two margins; negative moves it left |
| `rotate_landscape` | `"clockwise"` or `"counterclockwise"` for landscape labels |
| `bw_threshold` | 0–255; raise it to print light-grey text darker |
| `label_width_in` / `label_height_in` | label size (default 4 × 6) |
| `tls_port` | HTTPS port the phone app connects to (default 8766; restart after changing) |
| `server_port` | plain-HTTP port for phone apps 2.1 and older (default 8765), used only while `allow_legacy_phones` is on |
| `allow_legacy_phones` | also accept phone apps 2.1 and older (unencrypted). Also a checkbox in settings |
| `max_pages` | refuse PDFs with more pages than this (default 50) |
| `auto_update` | download new versions from GitHub in the background; the tray asks before installing |

## How it works

```
Phone app ──HTTPS (LAN, pinned)───────▶ phone_server.py ─┐
Drive/OneDrive folder ─────────────────────────────────┼─▶ Inbox ─▶ crop ▶ rotate ▶ scale ▶ print (GDI)
Labels to Print folder ────────────────────────────────┘
```

- `windows/labelprinter.py` is the hot folder, the cropping (XY-cut on blank gaps,
  largest block wins) and the printing. It picks the driver's 4x6 / 100x150 mm
  paper size automatically.
- `windows/phone_server.py` is a small HTTPS endpoint on port 8766, advertised over
  mDNS as `_labelprinter._tcp`. The PC makes its own certificate; the phone pins its
  fingerprint (from the QR code), so another device on the Wi-Fi can neither read
  the labels nor pose as the PC. Phones use a long pairing key from the QR code.
  Typing the short code instead runs a handshake in which the PC proves it knows
  the code before the phone sends it, and it only works while the PC's settings
  window is open. Repeated wrong codes lock that address out for 15 minutes.
  The program's firewall rule only admits devices on the local network.
- `windows/updater.py` checks the GitHub releases once a day, downloads a newer
  installer and checks it against GitHub's SHA-256 digest; the tray offers to install it.
- `android/` is the Android app: share target, `PrintService` and a setup screen.
  It has one banner ad (AdMob) on the setup screen and on the print popup.

Nothing leaves your network except the phone app's ad requests. See the
[privacy policy](docs/privacy.md).

## Building from source

**Windows installer.** Needs Python 3.10+ and Inno Setup 6
(`winget install JRSoftware.InnoSetup`):
```powershell
powershell -ExecutionPolicy Bypass -File .\windows\build.ps1   # -> dist\LabelBridge-Setup-<version>.exe
```
To run from source instead: `pip install -r windows\requirements.txt`, then
`python windows\labelprinter.py watch`. Other commands: `settings`, `test`,
`printers`, `preview FILE.pdf`, `print FILE.pdf`.

**Android.** Needs JDK 17+ and the Android SDK (set `ANDROID_HOME`, or put
`sdk.dir=...` in `android/local.properties`):
```powershell
cd android
python make_icon.py
.\gradlew.bat assembleDebug      # or bundleRelease for Play
```
Release signing reads `android/keystore.properties`, and real ad IDs come from
`android/admob.properties`. Neither file is committed, and without them the build uses
Google's test ads. Debug builds always use the test ads. See [docs/play-store.md](docs/play-store.md) for the Play
release checklist. `android/publish.py` uploads releases and the store listing
through the Play Developer API.

## License

MIT
