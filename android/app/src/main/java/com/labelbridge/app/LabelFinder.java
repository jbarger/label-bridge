package com.labelbridge.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds the label among the ink on a page. Mirrors the cropping in windows/labelprinter.py;
 * keep the two in step. Boxes are {x0, y0, x1, y1} in pixels.
 */
final class LabelFinder {
    private static final float MIN_GAP_IN = 0.2f; // blank gap that separates the label from other content

    // What a 4x6 shipping label looks like on the page, in inches. The long side goes past 6 because
    // some stores add their own return barcodes to the end of the label.
    private static final float SHORT_MIN_IN = 3.3f, SHORT_MAX_IN = 4.75f, LONG_MIN_IN = 5f, LONG_MAX_IN = 8.6f;
    private static final float TALL_BAR_IN = 0.6f; // tracking barcodes are at least this tall; those on packing slips aren't
    private static final int MIN_TALL_BARS = 20;

    private final boolean[] ink;
    private final int stride;
    private final float dpi;

    private LabelFinder(boolean[] ink, int stride, float dpi) {
        this.ink = ink;
        this.stride = stride;
        this.dpi = dpi;
    }

    /** The label's box, or null if the page is blank. */
    static int[] find(boolean[] ink, int w, int h, float dpi) {
        List<int[]> blocks = new ArrayList<>();
        LabelFinder f = new LabelFinder(ink, w, dpi);
        f.xyCut(0, 0, w, h, Math.max(2, Math.round(MIN_GAP_IN * dpi)), blocks);
        return blocks.isEmpty() ? null : f.choose(blocks);
    }

    /**
     * Normally the largest block. Return pages often put a packing slip or instructions on the same
     * sheet, separated from the label only by a line. If the largest block isn't a label by itself,
     * look for one among the other blocks and on either side of such lines.
     */
    private int[] choose(List<int[]> blocks) {
        int[] best = blocks.get(0);
        for (int[] b : blocks) if (area(b) > area(best)) best = b;
        if (looksLikeLabel(best)) return best;
        List<int[]> parts = new ArrayList<>(blocks);
        for (int[] b : blocks) {
            splitAtRules(b, true, parts);
            splitAtRules(b, false, parts);
        }
        int[] label = null;
        for (int[] p : parts) {
            if ((label == null || area(p) > area(label)) && looksLikeLabel(p)) label = p;
        }
        return label != null ? label : best;
    }

    /** Label-sized, with a tall barcode whose bars run along the long side. */
    private boolean looksLikeLabel(int[] b) {
        float w = (b[2] - b[0]) / dpi, h = (b[3] - b[1]) / dpi;
        float shorter = Math.min(w, h), longer = Math.max(w, h);
        return shorter >= SHORT_MIN_IN && shorter <= SHORT_MAX_IN && longer >= LONG_MIN_IN && longer <= LONG_MAX_IN
                && tallBars(b, w <= h, Math.round(TALL_BAR_IN * dpi)) >= MIN_TALL_BARS;
    }

    /** Ink at `line` lines down and `i` along: lines are rows, or columns if !rows. */
    private boolean at(int[] b, boolean rows, int line, int i) {
        return rows ? ink[(b[1] + line) * stride + b[0] + i] : ink[(b[1] + i) * stride + b[0] + line];
    }

    /** Most bars, each at least `length` px long, crossed by any one line at right angles to them. */
    private int tallBars(int[] b, boolean vertical, int length) {
        int lines = vertical ? b[3] - b[1] : b[2] - b[0];
        int n = vertical ? b[2] - b[0] : b[3] - b[1];
        int[] run = new int[n];  // how far the ink at each position goes back without a break
        int most = 0;
        for (int line = 0; line < lines; line++) {
            int bars = 0;
            boolean inBar = false;
            for (int i = 0; i < n; i++) {
                run[i] = at(b, vertical, line, i) ? run[i] + 1 : 0;
                boolean solid = run[i] >= length;
                if (solid && !inBar) bars++;
                inBar = solid;
            }
            most = Math.max(most, bars);
        }
        return most;
    }

    /** Adds the parts of a block on either side of thin lines (solid or dashed) that run right across it. */
    private void splitAtRules(int[] b, boolean rows, List<int[]> out) {
        int lines = rows ? b[3] - b[1] : b[2] - b[0];
        int n = rows ? b[2] - b[0] : b[3] - b[1];
        int dash = Math.round(0.15f * dpi), thin = Math.round(0.05f * dpi);
        List<int[]> rules = new ArrayList<>();
        int start = -1;
        for (int line = 0; line <= lines; line++) {
            boolean across = line < lines && runsAcross(b, rows, line, n, dash);
            if (across && start < 0) start = line;
            if (!across && start >= 0) {
                if (line - start <= thin) rules.add(new int[]{start, line});
                start = -1;
            }
        }
        if (rules.isEmpty()) return;
        rules.add(new int[]{lines, lines});
        int from = 0;
        for (int[] rule : rules) {
            int[] part = rows ? inkBounds(b[0], b[1] + from, b[2], b[1] + rule[0])
                              : inkBounds(b[0] + from, b[1], b[0] + rule[0], b[3]);
            if (part != null) out.add(part);
            from = rule[1];
        }
    }

    /** True if ink, ignoring dash-sized gaps, covers most of the line. */
    private boolean runsAcross(int[] b, boolean rows, int line, int n, int dash) {
        int blank = 0, gap = 0;
        for (int i = 0; i <= n; i++) {
            if (i < n && !at(b, rows, line, i)) { gap++; continue; }
            if (gap > dash) blank += gap;
            gap = 0;
        }
        return n - blank >= 0.85 * n;
    }

    private int[] inkBounds(int x0, int y0, int x1, int y1) {
        int nx0 = x1, ny0 = y1, nx1 = x0, ny1 = y0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                if (!ink[y * stride + x]) continue;
                nx0 = Math.min(nx0, x);
                nx1 = Math.max(nx1, x + 1);
                ny0 = Math.min(ny0, y);
                ny1 = y + 1;
            }
        }
        return nx1 > nx0 ? new int[]{nx0, ny0, nx1, ny1} : null;
    }

    private static long area(int[] b) { return (long) (b[2] - b[0]) * (b[3] - b[1]); }

    /** Split the region [x0,x1) x [y0,y1) along blank bands at least `gap` px wide; collect the leaf blocks. */
    private void xyCut(int x0, int y0, int x1, int y1, int gap, List<int[]> out) {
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
            boolean[] has = axis == 0 ? Arrays.copyOfRange(rows, r0, r1)
                                      : Arrays.copyOfRange(cols, c0, c1);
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
                    if (axis == 0) xyCut(nx0, ny0 + seg[0], nx1, ny0 + seg[1], gap, out);
                    else xyCut(nx0 + seg[0], ny0, nx0 + seg[1], ny1, gap, out);
                }
                return;
            }
        }
        out.add(new int[]{nx0, ny0, nx1, ny1});
    }
}
