package com.labelbridge.app;

import android.content.Context;
import android.net.Uri;

/** Sends labels one of the two ways: straight to the Bluetooth printer, or through the paired PC. */
final class Printing {
    private Printing() { }

    static PrintClient.Result print(Context c, String route, Uri uri) {
        try {
            return Prefs.BLUETOOTH.equals(route) ? new BluetoothPrinter(c).print(uri) : new PrintClient(c).print(uri);
        } catch (SecurityException e) {  // the sharing app didn't let us read the file
            return new PrintClient.Result(false, "error", "Label Bridge wasn't allowed to open this file. "
                    + "Try sharing it again, or save it to Downloads first.");
        } catch (RuntimeException e) {   // a damaged PDF or a phone quirk must never crash the app
            return new PrintClient.Result(false, "error", "couldn't print this file (" + e + ")");
        }
    }

    static PrintClient.Result print(Context c, String route, byte[] pdf, String name) {
        try {
            return Prefs.BLUETOOTH.equals(route) ? new BluetoothPrinter(c).print(pdf) : new PrintClient(c).print(pdf, name);
        } catch (RuntimeException e) {
            return new PrintClient.Result(false, "error", "couldn't print this file (" + e + ")");
        }
    }

    static PrintClient.Result ping(Context c, String route) {
        return Prefs.BLUETOOTH.equals(route) ? new BluetoothPrinter(c).ping() : new PrintClient(c).ping();
    }

    /** What the Print menu calls each printer. */
    static String printerLabel(Context c, String route) {
        Prefs p = new Prefs(c);
        if (Prefs.BLUETOOTH.equals(route))
            return (p.btName().isEmpty() ? "Bluetooth label printer" : p.btName()) + " · Bluetooth (Label Bridge)";
        String printer = p.printerName();
        return (printer.isEmpty() || printer.startsWith("none") || printer.startsWith("PREVIEW")
                ? "Label printer" : printer) + " · via PC (Label Bridge)";
    }

    static String notReadyMessage(String route) {
        return Prefs.BLUETOOTH.equals(route) ? "Open Label Bridge and choose your Bluetooth printer first."
                : "Open Label Bridge and pair it with your PC first.";
    }
}
