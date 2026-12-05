package com.labelbridge.app;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * TSPL commands for a 4x6 label, the language of the D450 and most 4x6 thermal printers.
 * The output is byte-for-byte what the official Windows driver sends (see docs/d450-protocol.md).
 * No Android classes here, so it can be checked on a PC.
 */
final class Tspl {
    static final int DPI = 203;
    static final int WIDTH = 812;    // 4 in at 203 dpi
    static final int HEIGHT = 1218;  // 6 in at 203 dpi

    private static final String HEADER = "SIZE 102 mm,152 mm\r\nREFERENCE 0,0\r\nGAP 3.0 mm,0.0 mm\r\n"
            + "OFFSET 0 mm\r\nDIRECTION 0,0\r\nDENSITY 8\r\nSPEED 4\r\nSET TEAR ON\r\nCLS\r\n";

    private Tspl() { }

    /**
     * One label. {@code black[y * width + x]} is true for a black dot. Blank rows at the top
     * and bottom are left out, as the driver does; an all-white label is sent in full.
     */
    static byte[] page(boolean[] black, int width, int height) {
        int wb = (width + 7) / 8;
        int y0 = 0, y1 = height;
        int first = -1, last = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0, i = y * width; x < width; x++, i++) {
                if (black[i]) {
                    if (first < 0) first = y;
                    last = y;
                    break;
                }
            }
        }
        if (first >= 0) { y0 = first; y1 = last + 1; }

        ByteArrayOutputStream out = new ByteArrayOutputStream(HEADER.length() + wb * (y1 - y0) + 64);
        write(out, HEADER + "BITMAP 0," + y0 + "," + wb + "," + (y1 - y0) + ",1,");
        byte[] row = new byte[wb];
        for (int y = y0; y < y1; y++) {
            java.util.Arrays.fill(row, (byte) 0xFF);  // 1 = white
            for (int x = 0, i = y * width; x < width; x++, i++) {
                if (black[i]) row[x >> 3] &= (byte) ~(0x80 >> (x & 7));
            }
            out.write(row, 0, wb);
        }
        write(out, "\r\nPRINT 1,1\r\n");
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        out.write(b, 0, b.length);
    }
}
