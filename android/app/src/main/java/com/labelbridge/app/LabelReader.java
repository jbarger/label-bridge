package com.labelbridge.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what's printed on a shipping label. Marketplace labels (Vinted, Poshmark, …) are one
 * picture with no text inside the PDF, so the first page is drawn and looked at on the phone
 * itself with ML Kit: the tracking barcode, then the words. Nothing leaves the phone.
 */
final class LabelReader {
    static final class Info {
        String market = "", order = "", buyer = "", handle = "", place = "", tracking = "", carrier = "";
        boolean failed;  // couldn't look at it (e.g. Google's reader still downloading): worth trying again
    }

    private static final int WIDTH_PX = 2200;  // enough for small print on a full Letter page

    private LabelReader() { }

    /** Never throws; returns what it could find (maybe nothing). Call off the main thread. */
    static Info read(Context c, byte[] pdf, String fileName) {
        Info info = new Info();
        Bitmap page = null;
        File tmp = new File(c.getCacheDir(), "read-" + Thread.currentThread().getId() + ".pdf");
        try {
            try (FileOutputStream f = new FileOutputStream(tmp)) { f.write(pdf); }
            page = firstPage(tmp);
            if (page != null) {
                InputImage img = InputImage.fromBitmap(page, 0);
                try { barcodes(img, info); } catch (Throwable t) { info.failed = true; }
                try { text(img, info); } catch (Throwable t) { info.failed = true; }
            }
        } catch (Throwable ignored) {
            // A damaged PDF or out of memory: nothing to read, and no point trying again.
        } finally {
            if (page != null) page.recycle();
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        fromFileName(fileName, info);
        if (info.carrier.isEmpty() && !info.tracking.isEmpty()) info.carrier = carrierOf(info.tracking);
        return info;
    }

    private static Bitmap firstPage(File pdf) throws Exception {
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer r = new PdfRenderer(fd)) {
            if (r.getPageCount() == 0) return null;
            try (PdfRenderer.Page p = r.openPage(0)) {
                float scale = WIDTH_PX / (float) Math.max(p.getWidth(), p.getHeight());
                int w = Math.max(1, Math.round(p.getWidth() * scale)), h = Math.max(1, Math.round(p.getHeight() * scale));
                Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                b.eraseColor(Color.WHITE);
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                return b;
            }
        }
    }

    // ------------------------------------------------------------------ barcode

    private static void barcodes(InputImage img, Info info) throws Exception {
        BarcodeScanner s = BarcodeScanning.getClient(new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39).build());
        try {
            for (Barcode b : Tasks.await(s.process(img), 20, TimeUnit.SECONDS)) {
                String t = tracking(b.getRawValue());
                if (!t.isEmpty()) { info.tracking = t; return; }
            }
        } finally {
            s.close();
        }
    }

    private static final Pattern USPS = Pattern.compile("(9[1-5]\\d{20}|9[1-5]\\d{24}|82\\d{8})");
    private static final Pattern UPS = Pattern.compile("(1Z[0-9A-Z]{16})");

    /** USPS barcodes carry "420" + ZIP before the 22-digit number; keep only the number. */
    static String tracking(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[^0-9A-Za-z]", "").toUpperCase(Locale.US);
        Matcher m = UPS.matcher(s);
        if (m.find()) return m.group(1);
        if (s.startsWith("420")) {
            if (s.length() >= 8 + 22 && s.substring(8).matches("9[1-5]\\d+")) return s.substring(8);
            if (s.length() >= 12 + 22 && s.substring(12).matches("9[1-5]\\d+")) return s.substring(12);
        }
        m = USPS.matcher(s);
        if (m.find() && m.start() == 0 && m.end() == s.length()) return m.group(1);
        if (s.matches("\\d{12}|\\d{15}|\\d{20}")) return s;  // FedEx
        return "";
    }

    static String carrierOf(String tracking) {
        if (tracking.startsWith("1Z")) return "UPS";
        if (tracking.matches("9[1-5]\\d{20,24}|82\\d{8}")) return "USPS";
        if (tracking.matches("\\d{12}|\\d{15}|\\d{20}")) return "FedEx";
        return "";
    }

    // ------------------------------------------------------------------ words

    private static final Pattern PLACE = Pattern.compile(
            "^(.*?[A-Za-z].*?)[ ,]+([A-Z]{2})[ ,]+(\\d{5})(-\\d{4})?$");
    private static final Pattern PRINTED_TRACKING = Pattern.compile(
            "\\b(9[1-5]\\d{2}(?: ?\\d{4}){4} ?\\d{2}(?: ?\\d{4})?)\\b");

    private static void text(InputImage img, Info info) throws Exception {
        TextRecognizer r = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        Text result;
        try {
            result = Tasks.await(r.process(img), 30, TimeUnit.SECONDS);
        } finally {
            r.close();
        }
        List<Text.Line> lines = new ArrayList<>();
        for (Text.TextBlock b : result.getTextBlocks()) lines.addAll(b.getLines());
        String all = result.getText();
        String lower = all.toLowerCase(Locale.US);

        if (lower.contains("vinted")) info.market = "Vinted";
        else if (lower.contains("poshmark")) info.market = "Poshmark";
        else if (lower.contains("mercari")) info.market = "Mercari";
        else if (lower.contains("depop")) info.market = "Depop";
        else if (lower.contains("ebay")) info.market = "eBay";
        else if (lower.contains("etsy")) info.market = "Etsy";

        Matcher m = Pattern.compile("(?i)order\\s*#?:?\\s*([0-9a-fo]{8,}|[0-9A-Z-]{6,})").matcher(all);
        if (m.find()) info.order = hexFix(m.group(1));
        m = Pattern.compile("(?i)\\bID:?\\s*#\\s*([0-9a-fo-]{8,})").matcher(all);
        if (info.order.isEmpty() && m.find()) info.order = hexFix(m.group(1));
        m = Pattern.compile("(?i)buyer:?\\s*(@[A-Za-z0-9_.]+)").matcher(all);
        if (m.find()) info.handle = m.group(1);

        if (info.tracking.isEmpty()) {
            m = PRINTED_TRACKING.matcher(all);
            if (m.find()) info.tracking = m.group(1).replace(" ", "");
        }
        recipient(lines, info);
    }

    /** Order numbers are hex: text recognition sometimes reads a 0 as the letter O. */
    private static String hexFix(String s) {
        return s.matches("(?i)[0-9a-fo-]+") ? s.replace('O', '0').replace('o', '0').toLowerCase(Locale.US) : s;
    }

    private static final Pattern SHIP_NAME = Pattern.compile("(?i)^SHIP(?:\\s*TO)?\\s*:?\\s+(.+)$");

    /** The name right after "SHIP TO:" (beside or below it), then the first "City ST 12345" line under it. */
    private static void recipient(List<Text.Line> lines, Info info) {
        // Often read as one line with the name: "SHIP Olga K…" (Poshmark) or "SHIP TO: Ann Carter".
        for (Text.Line l : lines) {
            Matcher m = SHIP_NAME.matcher(l.getText().trim());
            if (m.find() && l.getBoundingBox() != null && nameLike(m.group(1))
                    && !m.group(1).trim().toUpperCase(Locale.US).startsWith("TO")) {
                info.buyer = tidy(m.group(1));
                place(lines, info, l.getBoundingBox().top, l.getBoundingBox().height());
                return;
            }
        }
        Text.Line to = null;
        for (Text.Line l : lines) {
            String t = l.getText().toUpperCase(Locale.US);
            if (t.contains("SHIP TO") || t.equals("TO:") || t.startsWith("TO:") || t.startsWith("TO ")) { to = l; break; }
        }
        if (to == null) {  // a printed "SHIP" and "TO:" can be read as two lines
            for (Text.Line l : lines) if (l.getText().trim().equalsIgnoreCase("SHIP")) { to = l; break; }
        }
        if (to == null || to.getBoundingBox() == null) return;
        Rect tb = new Rect(to.getBoundingBox());
        // Poshmark prints "SHIP" over "TO:", with the name beside "SHIP": treat both as one anchor.
        for (Text.Line l : lines) {
            Rect b = l.getBoundingBox();
            String t = l.getText().trim().toUpperCase(Locale.US);
            if (b != null && l != to && (t.equals("SHIP") || t.equals("TO:") || t.equals("TO"))
                    && Math.abs(b.left - tb.left) < tb.height() * 3 && Math.abs(b.centerY() - tb.centerY()) < tb.height() * 2.5)
                tb.union(b);
        }
        String rest = to.getText().replaceFirst("(?i)^.*?\\bTO\\b:?", "").trim();
        Text.Line name = null;
        if (rest.length() >= 3) {
            info.buyer = tidy(rest);
        } else {
            // The top line to the right of the anchor (a name never starts with a house number),
            // or else the first one just below it.
            int h = Math.max(1, to.getBoundingBox().height());
            for (Text.Line l : lines) {
                Rect b = l.getBoundingBox();
                if (b == null || l == to || !nameLike(l.getText())) continue;
                boolean right = b.left > tb.left + tb.width() / 2 && b.left - tb.right < tb.width() * 3
                        && b.centerY() > tb.top - h && b.centerY() < tb.bottom + h;
                if (right && (name == null || b.top < name.getBoundingBox().top)) name = l;
            }
            if (name == null) {
                for (Text.Line l : lines) {
                    Rect b = l.getBoundingBox();
                    if (b == null || l == to || b.top < tb.top || !nameLike(l.getText())) continue;
                    if (name == null || b.top < name.getBoundingBox().top) name = l;
                }
            }
            if (name != null && !name.getText().trim().matches("(?i)TO:?")) info.buyer = tidy(name.getText());
        }
        place(lines, info, (name != null ? name.getBoundingBox() : tb).top, to.getBoundingBox().height());
    }

    /** "Johnson City, TN" from the first "CITY ST 12345" line a little below the name. */
    private static void place(List<Text.Line> lines, Info info, int from, int lineHeight) {
        Text.Line place = null;
        for (Text.Line l : lines) {
            Rect b = l.getBoundingBox();
            if (b == null || b.top <= from || b.top > from + Math.max(lineHeight, 20) * 12) continue;
            Matcher m = PLACE.matcher(l.getText().trim());
            if (m.find() && (place == null || b.top < place.getBoundingBox().top)) place = l;
        }
        if (place != null) {
            Matcher m = PLACE.matcher(place.getText().trim());
            if (m.find()) {
                info.place = titleCase(m.group(1).trim()) + ", " + m.group(2);
            }
        }
    }

    private static boolean nameLike(String s) {
        String t = s.trim();
        return t.length() >= 3 && !Character.isDigit(t.charAt(0)) && !t.matches("(?i)(SHIP|TO:?|SHIP TO:?)");
    }

    private static String tidy(String s) {
        s = s.replaceAll("[^\\p{L}\\p{M} .'-]", "").trim().replaceAll("\\s+", " ");
        return s.length() > 40 ? s.substring(0, 40) : titleCase(s);
    }

    /** "ANN CARTER" → "Ann Carter", but leaves "McDonald" alone. */
    static String titleCase(String s) {
        if (!s.equals(s.toUpperCase(Locale.US))) return s;
        StringBuilder out = new StringBuilder();
        for (String w : s.toLowerCase(Locale.US).split(" ")) {
            if (w.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ file name

    /** Vinted names the file after the order's UUID, Poshmark after its 24-hex order number. */
    private static void fromFileName(String name, Info info) {
        if (name == null) return;
        String stem = name.replaceAll("(?i)\\s*\\(\\d+\\)", "").replaceAll("(?i)\\.pdf$", "").trim();
        if (stem.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            if (info.order.isEmpty() || stem.startsWith(info.order.substring(0, Math.min(8, info.order.length()))))
                info.order = stem;
        } else if (stem.matches("[0-9a-f]{24}")) {
            if (info.order.isEmpty() || stem.startsWith(info.order.substring(0, Math.min(8, info.order.length()))))
                info.order = stem;
            if (info.market.isEmpty()) info.market = "Poshmark";
        }
    }
}
