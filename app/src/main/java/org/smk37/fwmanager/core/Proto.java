// SPDX-License-Identifier: GPL-3.0-only
// Port to Java of fm1ota.js (Felucca / SLOOP installer, Copyright (C) 2026 Leo Kuroshita (@kurogedelic),
// Hügelton Instruments), as shipped in genkigenki's SMK37 installer page.
//
// The FM-1 / SMK-37 USB-MIDI update protocol (M-UPGRADE compatible): SysEx framing and the device identities.
package org.smk37.fwmanager.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Proto {
    private Proto() {}

    public static final byte[] HS_QUERY = bytes(0xF0, 0x00, 0x32, 0x45, 0x00, 0x00, 0x00, 0x40, 0x7F, 0xF7);
    public static final byte[] UPGRADE = bytes(0xF0, 0x22, 0x24, 0x35, 0x7F, 0xF7);
    public static final int MAXDATA = 512;
    public static final long ADDR_STEP1_DONE = 0xE0000000L, ADDR_STEP2_DONE = 0xF0000000L;

    static byte[] bytes(int... v) { byte[] b = new byte[v.length]; for (int i = 0; i < v.length; i++) b[i] = (byte) v[i]; return b; }

    // ---- device identities ------------------------------------------------------------------------------------

    public static final class Identity {
        public final String text, model; public final int version;
        Identity(String text, String model, int version) { this.text = text; this.model = model; this.version = version; }
        public boolean isLoader() { return model.toLowerCase().startsWith("ota-"); }
        public String bareModel() { return model.replaceFirst("(?i)^ota-", ""); }
        @Override public String toString() { return text; }
    }

    /** Felucca / SLOOP-style update loaders (the loader genkigenki's packages bring). */
    public static boolean ourLoader(Identity id) {
        return id.text.matches("(?i)^ota-(FM-1|SMK-37 Pro|SMK-37 Elite|MKE-P37)_[3-9]\\d\\d$");
    }
    /** ChanceTheMaker's SMK firmwares ("SMK-37_9NN"): their own updater and package format. */
    public static boolean otherSmk(Identity id) { return id.text.matches("(?i)^(ota-)?SMK-37_9\\d\\d$"); }

    private static final Pattern SMK_FAMILY = Pattern.compile("(?i)^(ota-)?(SMK-37([ +].*)?|MKE-P37|STARRYKEY-37.*)$");
    public static boolean smkFamily(String model) { return SMK_FAMILY.matcher(model).matches(); }
    public static boolean isFm1(String model) { return model.replaceFirst("(?i)^ota-", "").matches("(?i)^FM-1$"); }
    /** One keyboard under several model names: a package for one runs on all of them; an FM-1 is another device. */
    public static boolean sameKeyboard(String a, String b) {
        a = a.replaceFirst("(?i)^ota-", ""); b = b.replaceFirst("(?i)^ota-", "");
        return a.equalsIgnoreCase(b) || (smkFamily(a) && smkFamily(b));
    }
    /** M-Vave SMK firmwares before V016: their update mode was not built for this protocol. */
    public static boolean oldStock(Identity id) { return smkFamily(id.model) && !id.isLoader() && !otherSmk(id) && id.version < 16; }

    // ---- 7-bit packing ----------------------------------------------------------------------------------------

    static byte[] pack7(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int acc = 0, nb = 0;
        for (byte x : data) {
            acc |= (x & 0xFF) << nb; nb += 8;
            while (nb >= 7) { out.write(acc & 0x7F); acc >>>= 7; nb -= 7; }
        }
        if (nb > 0) out.write(acc & 0x7F);
        return out.toByteArray();
    }

    static byte[] unpack7(byte[] s, int off, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int acc = 0, nb = 0;
        for (int i = off; i < off + len; i++) {
            acc |= (s[i] & 0x7F) << nb; nb += 7;
            while (nb >= 8) { out.write(acc & 0xFF); acc >>>= 8; nb -= 8; }
        }
        return out.toByteArray();
    }

    private static byte[] frame(byte[] body) {
        byte[] p = pack7(body);
        byte[] out = new byte[p.length + 2];
        out[0] = (byte) 0xF0; System.arraycopy(p, 0, out, 1, p.length); out[out.length - 1] = (byte) 0xF7;
        return out;
    }

    /** The answer to a read request: data at addr (fl echoed). */
    public static byte[] response(long addr, byte[] data, int dataOff, int len, int fl) {
        byte[] body = new byte[14 + len + 1];
        int[] head = { 0x00, 0x59, 0x30, (len + 8) & 0xFF, ((len + 8) >> 8) & 0xFF, 0, fl & 0xFF,
                (int) (addr & 0xFF), (int) ((addr >>> 8) & 0xFF), (int) ((addr >>> 16) & 0xFF), (int) ((addr >>> 24) & 0xFF),
                len & 0xFF, (len >> 8) & 0xFF, 0 };
        for (int i = 0; i < 14; i++) body[i] = (byte) head[i];
        System.arraycopy(data, dataOff, body, 14, len);
        int s = 0;
        for (int i = 6; i < 14 + len; i++) s += body[i] & 0xFF;
        body[14 + len] = (byte) (~s & 0xFF);
        return frame(body);
    }

    public static byte[] successResponse(long addr) {
        byte[] t = "success".getBytes(StandardCharsets.US_ASCII);
        byte[] d = new byte[t.length + 1];
        System.arraycopy(t, 0, d, 0, t.length);
        return response(addr, d, 0, d.length, 0);
    }

    public static final class Request {
        public final int fl; public final long addr; public final int len;
        Request(int fl, long addr, int len) { this.fl = fl; this.addr = addr; this.len = len; }
    }

    public static Request parseRequest(byte[] pkt) {
        if (pkt.length < 2 || (pkt[0] & 0xFF) != 0xF0 || (pkt[pkt.length - 1] & 0xFF) != 0xF7) return null;
        byte[] u = unpack7(pkt, 1, pkt.length - 2);
        if (u.length != 15 || u[0] != 0 || (u[1] & 0xFF) != 0x59 || (u[2] & 0xFF) != 0x30) return null;
        int s = 0;
        for (int i = 6; i < 14; i++) s += u[i] & 0xFF;
        if ((~s & 0xFF) != (u[14] & 0xFF)) return null;
        long addr = ((u[7] & 0xFFL) | ((u[8] & 0xFFL) << 8) | ((u[9] & 0xFFL) << 16) | ((u[10] & 0xFFL) << 24));
        int len = (u[11] & 0xFF) | ((u[12] & 0xFF) << 8) | ((u[13] & 0xFF) << 16);
        return new Request(u[6] & 0xFF, addr, len);
    }

    public static Identity parseIdentity(byte[] pkt) {
        if (pkt.length < 2 || (pkt[0] & 0xFF) != 0xF0 || (pkt[pkt.length - 1] & 0xFF) != 0xF7) return null;
        byte[] d = unpack7(pkt, 1, pkt.length - 2);
        if (d.length != 34 || d[0] != 0 || (d[1] & 0xFF) != 0x59 || (d[2] & 0xFF) != 0x11) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 6; i < 33; i++) { if (d[i] == 0) break; sb.append((char) (d[i] & 0xFF)); }
        Matcher m = Pattern.compile("^([^_]+)_(\\d+)$").matcher(sb.toString());
        if (!m.matches()) return null;
        int v;
        try { v = Integer.parseInt(m.group(2).length() > 9 ? m.group(2).substring(0, 9) : m.group(2)); } catch (NumberFormatException e) { v = 0; }
        return new Identity(sb.toString(), m.group(1), v);
    }

    /** Builds the identity answer a device sends (used by the simulator in tests). */
    public static byte[] identityPacket(String text) {
        byte[] d = new byte[34];
        d[0] = 0; d[1] = 0x59; d[2] = 0x11;
        byte[] t = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(t, 0, d, 6, Math.min(t.length, 27));
        return frame(d);
    }

    /** Builds a read request a device sends (used by the simulator in tests). */
    public static byte[] requestPacket(long addr, int len, int fl) {
        byte[] u = new byte[15];
        int[] h = { 0x00, 0x59, 0x30, 0, 0, 0, fl, (int) (addr & 0xFF), (int) ((addr >>> 8) & 0xFF), (int) ((addr >>> 16) & 0xFF),
                (int) ((addr >>> 24) & 0xFF), len & 0xFF, (len >> 8) & 0xFF, (len >> 16) & 0xFF };
        int s = 0;
        for (int i = 0; i < 14; i++) { u[i] = (byte) h[i]; if (i >= 6) s += h[i] & 0xFF; }
        u[14] = (byte) (~s & 0xFF);
        return frame(u);
    }
}
