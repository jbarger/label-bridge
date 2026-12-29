package com.labelbridge.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;

/**
 * Turns each page of a label PDF into a black-and-white 4x6 label, the same way the PC
 * program does: find the label on the page (it's usually a corner of a full sheet), crop it,
 * rotate it to portrait if needed and scale it to fill the label at the printer's 203 dpi.
 */
final class LabelRenderer {
    static final int MAX_PAGES = 50;             // a runaway PDF shouldn't empty the roll
    private static final float MAX_PAGE_PT = 50 * 72f;
    private static final float MARGIN_IN = 0.08f; // white border kept around the label
    private static final int BW_THRESHOLD = 170;  // grey darker than this prints black
    private static final int ANALYSIS_DPI = 150;
    private static final int MAX_ANALYSIS_PX = 3000;

    /** Receives each finished label as TSPL bytes, so only one page is in memory at a time. */
    interface PageSink { void page(byte[] tspl) throws IOException; }

    private LabelRenderer() { }

    /** Returns how many labels were made. Blank pages are skipped: web pages printed to PDF often end with one. */
    static int render(File pdf, PageSink sink) throws IOException {
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer r = new PdfRenderer(fd)) {
            int n = r.getPageCount();
            if (n == 0) throw new IOException("the PDF has no pages");
            if (n > MAX_PAGES) throw new IOException("the PDF has " + n + " pages; at most " + MAX_PAGES + " labels at once");
            int made = 0;
            for (int i = 0; i < n; i++) {
                boolean[] black;
                try (PdfRenderer.Page p = r.openPage(i)) {
                    if (Math.max(p.getWidth(), p.getHeight()) > MAX_PAGE_PT)
                        throw new IOException("page " + (i + 1) + " is too large to be a shipping label");
                    black = label(p);
                }
                if (black == null) continue;
                sink.page(Tspl.page(black, Tspl.WIDTH, Tspl.HEIGHT));
                made++;
            }
            if (made == 0) throw new IOException("the PDF is blank");
            return made;
        } catch (SecurityException e) {
            throw new IOException("the PDF is password-protected");
        }
    }

    /** One page as label dots (true = black), Tspl.WIDTH x Tspl.HEIGHT. Null if the page is blank. */
    static boolean[] label(PdfRenderer.Page page) {
        float[] box = findLabelBox(page);           // x0, y0, x1, y1 in page points
        if (box == null) return null;
        float bw = box[2] - box[0], bh = box[3] - box[1];
        int tw = Tspl.WIDTH, th = Tspl.HEIGHT;
        boolean rotate = (bw > bh) != (tw > th);
        float cw = rotate ? bh : bw, ch = rotate ? bw : bh;
        float zoom = Math.min(tw / cw, th / ch);

        // Render only the label's area, at exactly the printer's resolution so barcode bars land on whole dots.
        int w = Math.max(1, Math.round(bw * zoom)), h = Math.max(1, Math.round(bh * zoom));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        Matrix m = new Matrix();
        m.setScale(zoom, zoom);
        m.postTranslate(-Math.round(box[0] * zoom), -Math.round(box[1] * zoom));
        page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
        if (rotate) {
            Matrix rot = new Matrix();
            rot.setRotate(90);                      // clockwise, like the PC's default
            Bitmap turned = Bitmap.createBitmap(bmp, 0, 0, w, h, rot, false);
            bmp.recycle();
            bmp = turned;
        }
        if (bmp.getWidth() > tw || bmp.getHeight() > th) {  // rounding guard
            float k = Math.min((float) tw / bmp.getWidth(), (float) th / bmp.getHeight());
            Bitmap smaller = Bitmap.createScaledBitmap(bmp, Math.min(tw, Math.round(bmp.getWidth() * k)),
                    Math.min(th, Math.round(bmp.getHeight() * k)), true);
            bmp.recycle();
            bmp = smaller;
        }

        int iw = bmp.getWidth(), ih = bmp.getHeight();
        int[] px = new int[iw * ih];
        bmp.getPixels(px, 0, iw, 0, 0, iw, ih);
        bmp.recycle();
        boolean[] black = new boolean[tw * th];
        int ox = (tw - iw) / 2, oy = (th - ih) / 2;
        for (int y = 0; y < ih; y++) {
            for (int x = 0; x < iw; x++) {
                if (gray(px[y * iw + x]) < BW_THRESHOLD) black[(oy + y) * tw + ox + x] = true;
            }
        }
        return black;
    }

    /** The label's bounding box in page points: see LabelFinder. Null if the page is blank. */
    private static float[] findLabelBox(PdfRenderer.Page page) {
        float pw = page.getWidth(), ph = page.getHeight();
        float dpi = Math.min(ANALYSIS_DPI, MAX_ANALYSIS_PX * 72f / Math.max(pw, ph));
        float k = dpi / 72f;
        int w = Math.max(1, Math.round(pw * k)), h = Math.max(1, Math.round(ph * k));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        Matrix m = new Matrix();
        m.setScale(k, k);
        page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        bmp.recycle();

        boolean[] ink = new boolean[w * h];
        for (int i = 0; i < px.length; i++) ink[i] = gray(px[i]) < 240;  // low bar so faint border lines still join the label
        int[] best = LabelFinder.find(ink, w, h, dpi);
        if (best == null) return null;

        float margin = MARGIN_IN * 72f;
        return new float[]{
                Math.max(0, best[0] / k - margin), Math.max(0, best[1] / k - margin),
                Math.min(pw, best[2] / k + margin), Math.min(ph, best[3] / k + margin)};
    }

    private static int gray(int argb) {
        return (((argb >> 16) & 0xFF) * 299 + ((argb >> 8) & 0xFF) * 587 + (argb & 0xFF) * 114) / 1000;
    }
}
