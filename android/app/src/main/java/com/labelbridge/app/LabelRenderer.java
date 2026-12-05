package com.labelbridge.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns each page of a label PDF into a black-and-white 4x6 label, the same way the PC
 * program does: find the label on the page (it's usually a corner of a full sheet), crop it,
 * rotate it to portrait if needed and scale it to fill the label at the printer's 203 dpi.
 */
final class LabelRenderer {
    static final int MAX_PAGES = 50;             // a runaway PDF shouldn't empty the roll
    private static final float MAX_PAGE_PT = 50 * 72f;
    private static final float MIN_GAP_IN = 0.2f; // blank gap that separates the label from other content
    private static final float MARGIN_IN = 0.08f; // white border kept around the label
    private static final int BW_THRESHOLD = 170;  // grey darker than this prints black
    private static final int ANALYSIS_DPI = 150;
    private static final int MAX_ANALYSIS_PX = 3000;

    /** Receives each finished label as TSPL bytes, so only one page is in memory at a time. */
    interface PageSink { void page(int index, int count, byte[] tspl) throws IOException; }

    private LabelRenderer() { }

    static int render(File pdf, PageSink sink) throws IOException {
        try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer r = new PdfRenderer(fd)) {
            int n = r.getPageCount();
            if (n == 0) throw new IOException("the PDF has no pages");
            if (n > MAX_PAGES) throw new IOException("the PDF has " + n + " pages; at most " + MAX_PAGES + " labels at once");
            for (int i = 0; i < n; i++) {
                boolean[] black;
                try (PdfRenderer.Page p = r.openPage(i)) {
                    if (Math.max(p.getWidth(), p.getHeight()) > MAX_PAGE_PT)
                        throw new IOException("page " + (i + 1) + " is too large to be a shipping label");
                    black = label(p);
                }
                sink.page(i, n, Tspl.page(black, Tspl.WIDTH, Tspl.HEIGHT));
            }
            return n;
        } catch (SecurityException e) {
            throw new IOException("the PDF is password-protected");
        }
    }

    /** One page as label dots (true = black), Tspl.WIDTH x Tspl.HEIGHT. */
    static boolean[] label(PdfRenderer.Page page) throws IOException {
        float[] box = findLabelBox(page);           // x0, y0, x1, y1 in page points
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

    /** The label's bounding box in page points: the largest block of content (recursive XY-cut). */
    private static float[] findLabelBox(PdfRenderer.Page page) throws IOException {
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
        boolean any = false;
        for (int i = 0; i < px.length; i++) {
            if (gray(px[i]) < 240) { ink[i] = true; any = true; }  // low bar so faint border lines still join the label
        }
        if (!any) throw new IOException("the page is blank");

        List<int[]> blocks = new ArrayList<>();
        xyCut(ink, w, 0, 0, w, h, Math.max(2, Math.round(MIN_GAP_IN * dpi)), blocks);
        int[] best = blocks.get(0);
        for (int[] b : blocks) if (area(b) > area(best)) best = b;

        float margin = MARGIN_IN * 72f;
        return new float[]{
                Math.max(0, best[0] / k - margin), Math.max(0, best[1] / k - margin),
                Math.min(pw, best[2] / k + margin), Math.min(ph, best[3] / k + margin)};
    }

    private static long area(int[] b) { return (long) (b[2] - b[0]) * (b[3] - b[1]); }

    /** Split the region [x0,x1) x [y0,y1) along blank bands at least `gap` px wide; collect the leaf blocks. */
    private static void xyCut(boolean[] ink, int stride, int x0, int y0, int x1, int y1, int gap, List<int[]> out) {
        boolean[] rows = new boolean[y1 - y0];
        boolean[] cols = new boolean[x1 - x0];
        boolean any = false;
        for (int y = y0; y < y1; y++) {
            for (int x = x0, i = y * stride + x0; x < x1; x++, i++) {
                if (ink[i]) { rows[y - y0] = true; cols[x - x0] = true; any = true; }
            }
        }
        if (!any) return;
        int r0 = 0, r1 = rows.length, c0 = 0, c1 = cols.length;
        while (!rows[r0]) r0++;
        while (!rows[r1 - 1]) r1--;
        while (!cols[c0]) c0++;
        while (!cols[c1 - 1]) c1--;
        int nx0 = x0 + c0, ny0 = y0 + r0, nx1 = x0 + c1, ny1 = y0 + r1;

        // Horizontal bands first, then vertical, like the PC.
        for (int axis = 0; axis < 2; axis++) {
            boolean[] has = axis == 0 ? java.util.Arrays.copyOfRange(rows, r0, r1)
                                      : java.util.Arrays.copyOfRange(cols, c0, c1);
            List<int[]> segments = new ArrayList<>();
            int segStart = 0, i = 0;
            while (i < has.length) {
                if (has[i]) { i++; continue; }
                int s = i;
                while (i < has.length && !has[i]) i++;
                if (i - s >= gap) { segments.add(new int[]{segStart, s}); segStart = i; }
            }
            if (!segments.isEmpty()) {
                segments.add(new int[]{segStart, has.length});
                for (int[] seg : segments) {
                    if (axis == 0) xyCut(ink, stride, nx0, ny0 + seg[0], nx1, ny0 + seg[1], gap, out);
                    else xyCut(ink, stride, nx0 + seg[0], ny0, nx0 + seg[1], ny1, gap, out);
                }
                return;
            }
        }
        out.add(new int[]{nx0, ny0, nx1, ny1});
    }

    private static int gray(int argb) {
        return (((argb >> 16) & 0xFF) * 299 + ((argb >> 8) & 0xFF) * 587 + (argb & 0xFF) * 114) / 1000;
    }
}
