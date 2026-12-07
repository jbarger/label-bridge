---
title: Label Bridge privacy policy
---

# Label Bridge privacy policy

*Last updated: December 6, 2026*

Label Bridge is made up of an Android app and a Windows program. Together they let
you print shipping labels from your phone on a label printer connected to your own PC,
or straight to a label printer paired with your phone over Bluetooth.

## Your labels and files

- The PDFs you print are sent **directly from your phone to your own PC over your
  home Wi-Fi**, encrypted (HTTPS). They are never sent to us or to any server we
  run. We have no servers.
- If you print over Bluetooth, the phone turns each PDF into a label image itself and
  sends it **only to the Bluetooth printer you chose**. Nothing is uploaded. The app
  uses Android's "Nearby devices" permission only to connect to that printer; it
  doesn't scan for or track other devices.
- The Windows program saves the PDFs and preview images only on your PC, in
  `Documents\Label Bridge`. You can delete them at any time.
- So you can print a label again (after a jam, say), the app keeps a copy of the
  **last 10 labels** you printed in its private storage on your phone. Copies older
  than 30 days are deleted automatically, they are left out of Android backups, and
  **Recent labels → Clear list** deletes them at any time. Uninstalling the app
  deletes them too.
- **Shipments** (off unless you turn it on)**:** to show your list of shipments, the app reads each label **on your
  phone** (using Google's on-device ML Kit, so the label isn't uploaded anywhere):
  the marketplace, order number, the buyer's name and username, their city and state,
  and the tracking number. It keeps that summary, plus any note and "dropped off" status
  you add, in its private storage on your phone, left out of Android backups. It does
  not keep the buyer's street address once the label copy is deleted. You can delete
  one shipment or all of them on the Shipments screen, and uninstalling the app deletes
  them. **Export spreadsheet** saves a CSV file only where you choose.
- The app stores your PC's local network address, the pairing code and key, the
  PC's certificate fingerprint, the printer's name and the chosen Bluetooth
  printer's name and address on your phone so it can
  reconnect. These stay on the device and are left out of Android backups.

## Advertising

The Android app shows a small banner ad provided by **Google AdMob**. To show ads,
the Google Mobile Ads SDK may collect and process:

- your device's advertising ID,
- approximate location derived from your IP address,
- app interaction and diagnostic data (for example, ad impressions and taps,
  crash and performance data).

This data is collected by Google, not by us, and is handled under
[Google's Privacy Policy](https://policies.google.com/privacy) and
[how Google uses information from apps that use its services](https://policies.google.com/technologies/partner-sites).

If you are in the European Economic Area, the UK or Switzerland, the app asks for
your consent before personalized ads are shown. You can change your choice at any
time with **Ad privacy choices** on the app's main screen. On any Android device you
can reset or delete your advertising ID in **Settings → Privacy → Ads**.

## Children

Label Bridge is not directed at children under 13.

## Contact

Questions or requests: open an issue at
<https://github.com/jbarger/label-bridge/issues>.
