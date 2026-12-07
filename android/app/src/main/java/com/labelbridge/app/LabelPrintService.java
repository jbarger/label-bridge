package com.labelbridge.app;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PrintAttributes;
import android.print.PrinterCapabilitiesInfo;
import android.print.PrinterId;
import android.print.PrinterInfo;
import android.printservice.PrintJob;
import android.printservice.PrintService;
import android.printservice.PrinterDiscoverySession;

import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Adds Label Bridge's printers to Android's ⋮ → Print menu: one for the Bluetooth printer
 * and one for printing through the PC, for whichever are set up. Android renders whatever is
 * being printed to a PDF; we print that PDF exactly like the matching Share entry.
 */
public class LabelPrintService extends PrintService {
    private static final String PC_ID = "pc-label-printer";  // unchanged since 2.0, so saved choices still work
    private static final String BT_ID = "bt-label-printer";

    private static String route(PrinterId id) {
        return BT_ID.equals(id.getLocalId()) ? Prefs.BLUETOOTH : Prefs.PC;
    }
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected PrinterDiscoverySession onCreatePrinterDiscoverySession() {
        return new Session();
    }

    @Override
    protected void onRequestCancelPrintJob(PrintJob job) {
        job.cancel();
    }

    @Override
    protected void onPrintJobQueued(final PrintJob job) {
        final String route = route(job.getInfo().getPrinterId());
        if (!new Prefs(this).ready(route)) {
            job.fail(Printing.notReadyMessage(route));
            return;
        }
        job.start();
        final String name = job.getDocument().getInfo().getName();
        final ParcelFileDescriptor pfd = job.getDocument().getData();
        new Thread(() -> {
            PrintClient.Result r;
            try (ParcelFileDescriptor fd = pfd;
                 FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
                byte[] pdf = PrintClient.readFully(in);
                String file = name.toLowerCase().endsWith(".pdf") ? name : name + ".pdf";
                r = Printing.print(getApplicationContext(), route, pdf, file);
                History.add(getApplicationContext(), pdf, file, route, r.ok);
                Shipments.record(getApplicationContext(), pdf, file, route, r.ok);
            } catch (Exception e) {
                r = new PrintClient.Result(false, "error", "couldn't read the print job: " + e.getMessage());
            }
            final PrintClient.Result res = r;
            main.post(() -> {
                if (job.isCancelled() || job.isCompleted() || job.isFailed()) return;
                if (res.ok) job.complete();
                else if (res.fixable) job.fail("The label is stuck at the printer. Open Label Bridge to fix it.");
                else job.fail(res.detail);
            });
        }, "print-job").start();
    }

    private final class Session extends PrinterDiscoverySession {
        private PrinterInfo build(String route, int status, String description) {
            PrinterId id = generatePrinterId(Prefs.BLUETOOTH.equals(route) ? BT_ID : PC_ID);
            PrinterCapabilitiesInfo caps = new PrinterCapabilitiesInfo.Builder(id)
                    // Letter first: apps pass full pages through untouched and Label Bridge finds the label.
                    .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, true)
                    .addMediaSize(new PrintAttributes.MediaSize("LABEL_4X6", "4 x 6 in label", 4000, 6000), false)
                    .addResolution(new PrintAttributes.Resolution("r203", "203 dpi", 203, 203), true)
                    .setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME | PrintAttributes.COLOR_MODE_COLOR,
                            PrintAttributes.COLOR_MODE_MONOCHROME)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build();
            PrinterInfo.Builder b = new PrinterInfo.Builder(id, Printing.printerLabel(LabelPrintService.this, route), status)
                    .setCapabilities(caps);
            if (description != null) b.setDescription(description);
            return b.build();
        }

        private String where(String route) {
            return Prefs.BLUETOOTH.equals(route) ? "over Bluetooth, no PC needed" : "via the home PC";
        }

        @Override
        public void onStartPrinterDiscovery(List<PrinterId> priorityList) {
            Prefs p = new Prefs(LabelPrintService.this);
            List<PrinterInfo> list = new ArrayList<>();
            if (p.btReady()) list.add(build(Prefs.BLUETOOTH, PrinterInfo.STATUS_IDLE, where(Prefs.BLUETOOTH)));
            if (p.pcReady()) list.add(build(Prefs.PC, PrinterInfo.STATUS_IDLE, where(Prefs.PC)));
            if (list.isEmpty()) list.add(build(Prefs.PC, PrinterInfo.STATUS_UNAVAILABLE,
                    "Open Label Bridge to set up your printer"));
            addPrinters(list);
        }

        /** When a printer is selected, check it's reachable so the dialog can say so. */
        @Override
        public void onStartPrinterStateTracking(PrinterId printerId) {
            final String route = route(printerId);
            if (!new Prefs(LabelPrintService.this).ready(route)) return;
            new Thread(() -> {
                PrintClient.Result r = Printing.ping(getApplicationContext(), route);
                main.post(() -> {
                    if (isDestroyed()) return;
                    PrinterInfo info;
                    if ("not_ready".equals(r.status)) info = build(route, PrinterInfo.STATUS_UNAVAILABLE, r.detail);
                    else if (!r.ok) info = build(route, PrinterInfo.STATUS_UNAVAILABLE,
                            (Prefs.BLUETOOTH.equals(route) ? "" : "PC not reachable: ") + r.detail);
                    else if (r.fixable) info = build(route, PrinterInfo.STATUS_UNAVAILABLE,
                            "Label stuck at the printer. Open Label Bridge to fix it.");
                    else info = build(route, PrinterInfo.STATUS_IDLE, where(route));
                    addPrinters(Collections.singletonList(info));
                });
            }, "printer-check").start();
        }

        @Override public void onStopPrinterDiscovery() { }
        @Override public void onValidatePrinters(List<PrinterId> printerIds) { }
        @Override public void onStopPrinterStateTracking(PrinterId printerId) { }
        @Override public void onDestroy() { }
    }
}
