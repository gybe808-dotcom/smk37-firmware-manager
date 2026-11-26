// SPDX-License-Identifier: GPL-3.0-only
// Port to Java of fm1pkg.js (Felucca / SLOOP installer, Copyright (C) 2026 Leo Kuroshita (@kurogedelic),
// Hügelton Instruments), as shipped in genkigenki's SMK37 installer page.
//
// .fwsc packages (M-Vave / JieLi): the package identity and the logical image the keyboard reads during an update.
package org.smk37.fwmanager.core;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Fwsc {
    static final int BLOCKS = 20, BLK = 0x30, KEEP = 0x2F, MAX_BLOCKS = 64;

    /** A parsed package. */
    public static final class Package {
        public final String product;      // identity the keyboard reports once it runs this package, e.g. "SMK-37 Elite_703"
        public final String model;        // "SMK-37 Elite" (product without "_version"), or the whole product if no '_'
        public final String version;      // "703", or "" if the identity has no version
        public final int blocks;          // interleave blocks
        public final byte[] image;        // logical image served to the keyboard
        public final boolean filesOk;     // flash.bin / ota.bin CRCs agree
        public final String sha256;
        public final int size;
        public final int fileCount;       // files in the package (genkigenki's: 2, M-Vave's official layout: more)

        Package(String product, int blocks, byte[] image, boolean filesOk, String sha256, int size) {
            this.product = product; this.blocks = blocks; this.image = image; this.filesOk = filesOk;
            this.sha256 = sha256; this.size = size; this.fileCount = Fwsc.fileCount(image);
            Matcher m = Pattern.compile("^(.+)_(\\d+)$").matcher(product);
            if (m.matches()) { model = m.group(1); version = m.group(2); } else { model = product; version = ""; }
        }

        /** An M-Vave official identity (_000.._099): the way back to stock. */
        public boolean isOfficial() { return product.matches("^.+_0\\d\\d$"); }
        public boolean isFm1() { return Proto.isFm1(model); }
        /** Built in M-Vave's own layout (resource files, 36 interleave blocks) but not official: such a package
         *  (e.g. Baud Girl's SMK-37+VA) brings an M-Vave-style update loader, which genkigenki's rules don't accept. */
        public boolean mvaveStyleCustom() { return !isOfficial() && (fileCount > 2 || blocks > BLOCKS); }
    }

    private Fwsc() {}

    private static int u(byte[] a, int i) { return a[i] & 0xFF; }

    private static boolean printable(int m, int i) { int c = (m - i - 1) & 0xFF; return c >= 0x20 && c < 0x7F; }

    static int identityBlocks(byte[] f) {
        int n = BLOCKS;
        while (n < MAX_BLOCKS && (n + 1) * BLK <= f.length && u(f, n * BLK + KEEP) != 0x7D && printable(u(f, n * BLK + KEEP), n)) n++;
        return n > BLOCKS && (n + 1) * BLK <= f.length && u(f, n * BLK + KEEP) == 0x7D ? n : BLOCKS;
    }

    static int blockCount(byte[] f) {
        int n = identityBlocks(f);
        while (n < MAX_BLOCKS && (n + 1) * BLK <= f.length && u(f, n * BLK + KEEP) == 0x7D) n++;
        return n;
    }

    static byte[] deinterleave(byte[] f, int blocks) {
        byte[] out = new byte[f.length - blocks];
        for (int i = 0; i < blocks; i++) System.arraycopy(f, i * BLK, out, i * KEEP, KEEP);
        System.arraycopy(f, blocks * BLK, out, blocks * KEEP, f.length - blocks * BLK);
        return out;
    }

    /** CRC-16/XMODEM, as the package and the device use. */
    static int crc16(byte[] d, int off, int len) {
        int c = 0;
        for (int i = off; i < off + len; i++) {
            c ^= (d[i] & 0xFF) << 8;
            for (int k = 0; k < 8; k++) c = (c & 0x8000) != 0 ? ((c << 1) ^ 0x1021) & 0xFFFF : (c << 1) & 0xFFFF;
        }
        return c;
    }

    /** JieLi ENC stream cipher (its own inverse). */
    static byte[] jlDec(byte[] b, int off, int len) {
        byte[] out = Arrays.copyOfRange(b, off, off + len);
        int key = 0xFFFF;
        for (int i = 0; i < out.length; i++) {
            out[i] ^= (byte) (key & 0xFF);
            key = ((key << 1) ^ ((key & 0x8000) != 0 ? 0x1021 : 0)) & 0xFFFF;
        }
        return out;
    }

    private static long rd(byte[] a, int o, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v |= (long) (a[o + i] & 0xFF) << (8 * i);
        return v;
    }

    /** The logical image's flash.bin (type 0) and ota.bin (type 100) match their CRCs. */
    static boolean filesOk(byte[] img) {
        if (img.length < 0x40) return false;
        byte[] h = jlDec(img, 0, 0x40);
        if (crc16(h, 2, 0x3E) != rd(h, 0, 2)) return false;
        long count = rd(h, 8, 2);
        if (count < 1 || count > 8 || img.length < 0x40 + 0x50 * count) return false;
        for (int i = 0; i < count; i++) {
            byte[] e = jlDec(img, 0x40 + i * 0x50, 0x50);
            long typ = rd(e, 0, 2), off = rd(e, 8, 4), size = rd(e, 12, 4);
            if (off + size > img.length) return false;
            if ((typ == 0 || typ == 100) && crc16(img, (int) off, (int) size) != rd(e, 4, 2)) return false;
        }
        return true;
    }

    static int fileCount(byte[] img) {
        if (img.length < 0x40) return 0;
        return (int) rd(jlDec(img, 0, 0x40), 8, 2);
    }

    private static final class Layout { final int blocks; final byte[] image; Layout(int b, byte[] i) { blocks = b; image = i; } }

    private static Layout layout(byte[] f) {
        int n = blockCount(f);
        if (n != BLOCKS) {
            byte[] img = deinterleave(f, n);
            if (filesOk(img) || !filesOk(deinterleave(f, BLOCKS))) return new Layout(n, img);
        }
        return new Layout(BLOCKS, deinterleave(f, BLOCKS));
    }

    static String productOf(byte[] f, Layout lay) {
        int ib = identityBlocks(f), n = ib == BLOCKS ? BLOCKS : Math.min(ib, lay.blocks);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int m = u(f, i * BLK + KEEP);
            if (m != 0x7D) s.append((char) ((m - i - 1) & 0xFF));
        }
        return s.toString();
    }

    public static Package parse(byte[] fwsc) throws InstallException {
        if (fwsc.length < BLOCKS * BLK) throw new InstallException("format", "not a firmware package (too short)");
        Layout lay = layout(fwsc);
        String product = productOf(fwsc, lay);
        if (!product.matches("^[\\x20-\\x7E]+$")) throw new InstallException("format", "not a firmware package (no readable identity)");
        return new Package(product, lay.blocks, lay.image, filesOk(lay.image), sha256(fwsc), fwsc.length);
    }

    public static String sha256(byte[] b) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder s = new StringBuilder();
            for (byte x : d) s.append(String.format("%02x", x & 0xFF));
            return s.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
