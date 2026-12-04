// SPDX-License-Identifier: GPL-3.0-only
// Full flash backups over USB MIDI, as M-Flasher for the web does them (MIT License, Copyright (c) 2026
// Julius Vitkauskas, https://github.com/jvitkauskas/m-flasher): its web/lib/protocol.js and app.js, in Java.
//
// Firmware can't read its own flash over MIDI, so a small helper does it. On a keyboard running firmware,
// the firmware stores m-bootloader's "stage" (about 8 KiB) through its own update route and restarts into it;
// the stage runs from RAM and answers: 0x12 what's answering, 0x23 read raw flash, 0x24 the chip's CRC-32 of
// a range. m-bootloader's MIDI mode answers the same, with no firmware at all. The stage goes back to the
// firmware when it's told to restart (or after 5 minutes on its own).
//
// Only those three questions are ever sent: the same frame family carries firmware's service commands that
// erase flash, so this class has no way to build anything else.
package org.smk37.fwmanager.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.Function;
import java.util.zip.CRC32;

public final class Backup {

    public static final int CMD_IDENTITY = 0x11, CMD_INFO = 0x12, CMD_READ = 0x23, CMD_CHECK = 0x24;
    public static final int READ_CHUNK = 512;
    public static final int FLASH_SIZE = 0x100000;    // 1 MiB on the SMK-37 and the FM-1
    static final byte[] SOFT_RESTART = Proto.bytes(0xF0, 0x22, 0x24, 0x35, 0x7E, 0xF7);
    public static final String TOOL = "SMK-37 Firmware Manager";

    /** Firmware whose update route has run the stage on real hardware (M-Flasher's own list). */
    static final java.util.Set<String> ROUTE_TESTED = new java.util.HashSet<>(java.util.Arrays.asList(
            "FM-1_015", "FM-1_016", "FM-1_102", "FM-1_918", "FM-1_900", "FM-1_920", "FM-1_91061",
            "SMK-37 Pro_016", "SMK-37+VA_102", "SMK-37 Pro_920", "SMK-37 Elite_016"));

    public interface Listener {
        /** step: helper (n bytes of total), restart, wait (n s), read (n bytes of total), check, back (n s), done. */
        void step(String step, long n, long total);
        void log(String line);
    }

    /** Where the helper packages come from (Android: the app's assets). kind: "stage" or "stageListed". */
    public interface Packages { byte[] load(String kind, String variant) throws Exception; }

    /** What MIDI mode or the stage says about itself. */
    public static final class Info {
        public final int protocol, key; public final boolean stage;
        public final long capacity, jedec; public final String unitId, version;
        Info(int protocol, boolean stage, int key, long capacity, long jedec, String unitId, String version) {
            this.protocol = protocol; this.stage = stage; this.key = key; this.capacity = capacity; this.jedec = jedec;
            this.unitId = unitId; this.version = version;
        }
        public String loaderText() { return (stage ? "web stage " : "MIDI mode ") + version; }
    }

    public static final class Result {
        public final byte[] flash; public final Info info; public final String firmware, sha256; public final long crc, millis;
        public final String savedStamp;
        Result(byte[] flash, Info info, String firmware, long crc, long millis) {
            this.flash = flash; this.info = info; this.firmware = firmware; this.crc = crc; this.millis = millis;
            this.sha256 = Fwsc.sha256(flash);
            this.savedStamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        }
        /** "smk37-20261204-001500 SMK-37 Elite_016": M-Flasher's name, with the firmware it held. */
        public String baseName() {
            String board = firmware != null && Proto.isFm1(modelOf(firmware)) ? "fm1" : "smk37";
            String fw = firmware == null ? "" : " " + firmware.replaceAll("[^A-Za-z0-9 ._+-]", "_");
            return board + "-" + savedStamp + fw;
        }
        /** The .json M-Flasher writes beside a backup (informational: restoring needs only the .bin). */
        public String json(String toolVersion) {
            StringBuilder b = new StringBuilder("{\n");
            field(b, "model", firmware == null ? "unknown" : modelOf(firmware));
            field(b, "firmware", firmware == null ? "unknown" : firmware);
            field(b, "chip key", hex(info.key, 4));
            field(b, "flash", hex(info.jedec, 6));
            field(b, "unit id", info.unitId);
            field(b, "loader", info.loaderText());
            field(b, "crc32", hex(crc, 8));
            field(b, "sha256", sha256);
            field(b, "saved", savedStamp);
            b.append("  \"tool\": \"").append(esc(TOOL + " " + toolVersion)).append("\"\n}\n");
            return b.toString();
        }
        private static void field(StringBuilder b, String k, String v) { b.append("  \"").append(esc(k)).append("\": \"").append(esc(v)).append("\",\n"); }
        private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }
    }

    public static final class Options {
        public long open = 3000, helperIdle = 15000, stageWait = 45000, back = 40000, readMs = 1500, checkMs = 15000, reboot = 2000;
    }

    private final MidiBus bus;
    private final Listener ls;
    private final Packages packages;

    public Backup(MidiBus bus, Listener listener, Packages packages) { this.bus = bus; this.ls = listener; this.packages = packages; }

    // ---- frames ------------------------------------------------------------------------------------------

    static String hex(long v, int digits) { return String.format("0x%0" + digits + "X", v); }
    static String modelOf(String identity) { return identity.replaceFirst("(?i)^ota-", "").replaceFirst("_\\d+$", ""); }

    /** [0, 0x59, command, n (3 bytes), body, ~sum(body)], packed 7-bit, in F0 ... F7. */
    static byte[] frame(int command, byte[] body) {
        if (command != CMD_IDENTITY && command != CMD_INFO && command != CMD_READ && command != CMD_CHECK)
            throw new IllegalArgumentException("refusing to send command " + command);
        int n = body.length, sum = 0;
        byte[] d = new byte[7 + n];
        d[0] = 0; d[1] = 0x59; d[2] = (byte) command; d[3] = (byte) n; d[4] = (byte) (n >>> 8); d[5] = (byte) (n >>> 16);
        System.arraycopy(body, 0, d, 6, n);
        for (byte x : body) sum += x & 0xFF;
        d[6 + n] = (byte) (~sum & 0xFF);
        byte[] p = Proto.pack7(d);
        byte[] out = new byte[p.length + 2];
        out[0] = (byte) 0xF0; System.arraycopy(p, 0, out, 1, p.length); out[out.length - 1] = (byte) 0xF7;
        return out;
    }

    static final class Message { final int command; final byte[] body; Message(int c, byte[] b) { command = c; body = b; } }

    /** A decoded message, or null if it isn't one, or fails its length or checksum. */
    static Message parse(byte[] s) {
        if (s.length < 2 || (s[0] & 0xFF) != 0xF0 || (s[s.length - 1] & 0xFF) != 0xF7) return null;
        byte[] d = Proto.unpack7(s, 1, s.length - 2);
        if (d.length < 7 || d[0] != 0 || (d[1] & 0xFF) != 0x59) return null;
        int n = (d[3] & 0xFF) | ((d[4] & 0xFF) << 8) | ((d[5] & 0xFF) << 16);
        if (d.length != n + 7) return null;
        int sum = 0;
        for (int i = 6; i < 6 + n; i++) sum += d[i] & 0xFF;
        if ((~sum & 0xFF) != (d[6 + n] & 0xFF)) return null;
        byte[] body = new byte[n];
        System.arraycopy(d, 6, body, 0, n);
        return new Message(d[2] & 0xFF, body);
    }

    static byte[] metadata(long address, int count) {
        return new byte[]{ 0, (byte) address, (byte) (address >>> 8), (byte) (address >>> 16), (byte) (address >>> 24),
                (byte) count, (byte) (count >>> 8), (byte) (count >>> 16) };
    }

    private static long u32(byte[] b, int at) {
        return (b[at] & 0xFFL) | ((b[at + 1] & 0xFFL) << 8) | ((b[at + 2] & 0xFFL) << 16) | ((b[at + 3] & 0xFFL) << 24);
    }

    private static boolean startsWith(byte[] body, byte[] head) {
        if (body.length < head.length) return false;
        for (int i = 0; i < head.length; i++) if (body[i] != head[i]) return false;
        return true;
    }

    private static Message ask(Link link, int command, byte[] body, long ms) throws InterruptedException {
        link.drain();
        if (!link.send(frame(command, body))) return null;
        long end = System.currentTimeMillis() + ms;
        for (;;) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            byte[] raw = link.read(left);
            if (raw == null) return null;
            Message m = parse(raw);
            if (m != null && (m.command == command || m.command == 0)) return m;
        }
    }

    /** "SMK-37 Elite_016", or "ota-..." from an update loader or MIDI mode; null without an answer. */
    static String identity(Link link, long ms, int tries) throws InterruptedException {
        for (int t = 0; t < tries; t++) {
            Message m = ask(link, CMD_IDENTITY, new byte[0], ms);
            if (m != null && m.command == CMD_IDENTITY && m.body.length >= 1) {
                StringBuilder s = new StringBuilder();
                for (byte b : m.body) { if (b == 0) break; s.append((char) (b & 0xFF)); }
                return s.toString();
            }
        }
        return null;
    }

    /** What's answering, if it's MIDI mode with host reads or the stage; null for anything else. */
    static Info info(Link link, long ms) throws InterruptedException {
        Message m = ask(link, CMD_INFO, new byte[0], ms);
        if (m == null || m.command != CMD_INFO || m.body.length < 29) return null;
        byte[] b = m.body;
        if (!new String(b, 0, 5, StandardCharsets.US_ASCII).equals("MBOOT")) return null;
        StringBuilder v = new StringBuilder();
        for (int i = 28; i < b.length && b[i] != 0; i++) v.append((char) (b[i] & 0xFF));
        StringBuilder id = new StringBuilder();
        for (int i = 18; i < 26; i++) id.append(String.format("%02x", b[i] & 0xFF));
        return new Info(b[5] & 0xFF, b[6] == 2, (b[8] & 0xFF) | ((b[9] & 0xFF) << 8), u32(b, 10), u32(b, 14), id.toString(), v.toString());
    }

    static byte[] read(Link link, long address, int count, long ms) throws InterruptedException, InstallException {
        byte[] meta = metadata(address, count);
        for (int t = 0; t < 4; t++) {
            Message r = ask(link, CMD_READ, meta, ms);
            if (r == null) {
                if (link.lost()) throw new InstallException("lost", "the keyboard went away while reading");
                continue;
            }
            if (r.command != CMD_READ) throw new InstallException("refused", "the keyboard refused a read at " + hex(address, 5));
            if (r.body.length == 8 + count && startsWith(r.body, meta)) {
                byte[] out = new byte[count];
                System.arraycopy(r.body, 8, out, 0, count);
                return out;
            }
        }
        throw new InstallException("noanswer", "no answer to a read at " + hex(address, 5));
    }

    static long check(Link link, long address, long count, long ms) throws InterruptedException, InstallException {
        byte[] meta = metadata(address, (int) count);
        Message r = ask(link, CMD_CHECK, meta, ms);
        if (r == null) throw new InstallException("noanswer", "no answer to the flash check");
        if (r.command != CMD_CHECK || r.body.length != 12 || !startsWith(r.body, meta)) throw new InstallException("refused", "the keyboard refused the flash check");
        return u32(r.body, 8);
    }

    public static long crc32(byte[] b) { CRC32 c = new CRC32(); c.update(b, 0, b.length); return c.getValue(); }

    // ---- which helper a firmware takes ---------------------------------------------------------------------

    /** The stage build for what a keyboard reports, or null when the app doesn't know it. */
    public static String variantOf(String identity) {
        if (identity == null) return null;
        String m = modelOf(identity);
        switch (m) {
            case "FM-1": case "MiniFM": return "fm1";
            case "SMK-37 Pro": case "SMK-37+VA": return "smk37-pro";
            case "SMK-37 Elite": return "smk37-elite";
            default: return null;
        }
    }

    /** Can a backup start from what the keyboard reports? null: yes; otherwise why not. */
    public static String cannotStart(String identity) {
        if (identity == null) return "keyboard not found";
        if (identity.toLowerCase(Locale.ROOT).startsWith("ota-")) return "the keyboard is in update mode: finish or cancel the update first (switch it off and on to cancel)";
        if (identity.matches("^SMK-37_9\\d\\d$")) return "this firmware (" + identity + ") has its own updater, which refuses the backup helper. Use m-bootloader's MIDI mode (hold SEQ PLAY at power-on) or M-Flasher on a computer.";
        if (variantOf(identity) == null) return "the app doesn't know the firmware \"" + identity + "\", so it can't start the backup helper on it. Use m-bootloader's MIDI mode or M-Flasher on a computer.";
        return null;
    }

    public static boolean routeTested(String identity) { return ROUTE_TESTED.contains(identity); }

    // ---- the backup ----------------------------------------------------------------------------------------

    private static final class Found { final Link link; final String identity; final Info info; final String name;
        Found(Link l, String id, Info i, String n) { link = l; identity = id; info = i; name = n; } }

    /** The first device that answers, with what it says it is; its link stays open. */
    private Found find(Options o, Function<Found, Boolean> want) throws InterruptedException {
        for (MidiBus.Candidate c : bus.candidates()) {
            Link link = c.open(o.open);
            if (link == null) { ls.log("port \"" + c.name() + "\": cannot open (in use by another app?)"); continue; }
            String id = identity(link, 800, 2);
            Info inf = id == null ? null : info(link, 600);
            Found f = new Found(link, id, inf, c.name());
            if (id != null && (want == null || want.apply(f))) return f;
            link.close();
        }
        return null;
    }

    private Found waitFor(Options o, long ms, String tick, Function<Found, Boolean> want) throws InterruptedException {
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < ms) {
            Found f = find(o, want);
            if (f != null) return f;
            ls.step(tick, (System.currentTimeMillis() - t0) / 1000, ms / 1000);
            Thread.sleep(1000);
        }
        return null;
    }

    /** Serves the helper until the firmware asks for the finishing address. false: it stopped asking. */
    private boolean serveHelper(Link link, byte[] image, Options o) throws InterruptedException, InstallException {
        link.drain();
        link.send(Proto.UPGRADE);
        long last = System.currentTimeMillis();
        for (;;) {
            byte[] raw = link.read(1000);
            if (raw == null) {
                if (link.lost()) return false;
                if (System.currentTimeMillis() - last > o.helperIdle) return false;
                continue;
            }
            Proto.Request q = Proto.parseRequest(raw);
            if (q == null) continue;
            last = System.currentTimeMillis();
            if (q.addr == Proto.ADDR_STEP1_DONE || q.addr == Proto.ADDR_STEP2_DONE) {
                link.send(Proto.successResponse(q.addr));
                if (q.addr == Proto.ADDR_STEP1_DONE) return true;
                continue;
            }
            if (q.len > Proto.MAXDATA || q.addr + q.len > image.length)
                throw new InstallException("badreq", "the keyboard asked for data outside the helper (" + hex(q.addr, 8) + ")");
            if (!link.send(Proto.response(q.addr, image, (int) q.addr, q.len, q.fl))) return false;
            ls.step("helper", Math.min(q.addr + q.len, image.length), image.length);
        }
    }

    /**
     * Backs up the whole flash. On firmware this starts the helper (the firmware stores ~8 KiB in its update
     * area and restarts into it), reads, checks against the chip's own CRC-32, and sends the keyboard back to
     * its firmware. In m-bootloader's MIDI mode it only reads.
     */
    public Result run(Options o) throws InterruptedException, InstallException {
        long t0 = System.currentTimeMillis();
        Found f = find(o, null);
        if (f == null) throw new InstallException("notfound", "keyboard not found (USB cable, OTG adapter, and no other app using it?)");
        String firmware = null;
        boolean started = false;
        if (f.info == null) {
            String why = cannotStart(f.identity);
            if (why != null) { f.link.close(); throw new InstallException("cannot", why, f.identity, false); }
            firmware = f.identity;
            String variant = variantOf(f.identity);
            ls.log("backup: " + f.identity + " on \"" + f.name + "\": starting the helper (" + variant + ")");
            // Felucca-family firmware, numbered from 900, wants a flash.bin listed in the package. M-VAVE's and
            // Baud Girl's refuse a blank one. A refusal changes nothing, so the other package can follow.
            java.util.regex.Matcher num = java.util.regex.Pattern.compile("_(\\d+)$").matcher(f.identity);
            boolean family = num.find() && Long.parseLong(num.group(1).length() > 9 ? num.group(1).substring(0, 9) : num.group(1)) >= 900;
            boolean accepted = false;
            Link link = f.link;
            for (String kind : family ? new String[]{ "stageListed", "stage" } : new String[]{ "stage", "stageListed" }) {
                byte[] raw;
                try { raw = packages.load(kind, variant); }
                catch (Exception e) { link.close(); throw new InstallException("helper", "the backup helper is missing from the app (" + e.getMessage() + ")"); }
                Fwsc.Package pkg = Fwsc.parse(raw);
                ls.log("helper package " + kind + ": " + pkg.product + ", " + pkg.image.length + " bytes");
                if (serveHelper(link, pkg.image, o)) { accepted = true; break; }
                ls.log("helper " + kind + ": the firmware stopped asking");
                if (link.lost()) break;
            }
            link.close();
            if (!accepted)
                throw new InstallException("refusedhelper", "this firmware didn't take the backup helper, and it keeps running. Nothing was changed. "
                        + "With m-bootloader installed, hold SEQ PLAY at power-on and choose MIDI MODE, then back up from there; or use M-Flasher on a computer.", f.identity, false);
            started = true;
            ls.step("restart", 0, 0);
            Thread.sleep(o.reboot);
            f = waitFor(o, o.stageWait, "wait", x -> x.info != null && x.info.stage);
            if (f == null) throw new InstallException("nostage", "the helper didn't appear within " + o.stageWait / 1000
                    + " s. Switch the keyboard off and on: it goes back to its firmware.", "", false);
        } else {
            ls.log("backup: " + f.info.loaderText() + " already answering on \"" + f.name + "\"");
        }
        Info inf = f.info;
        Link link = f.link;
        try {
            long cap = inf.capacity;
            if (cap <= 0 || cap > 16L * 1024 * 1024) throw new InstallException("capacity", "the keyboard reports an odd flash size (" + cap + " bytes)");
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) cap);
            for (long at = 0; at < cap; at += READ_CHUNK) {
                int n = (int) Math.min(READ_CHUNK, cap - at);
                bo.write(read(link, at, n, o.readMs), 0, n);
                ls.step("read", at + n, cap);
            }
            byte[] flash = bo.toByteArray();
            ls.step("check", cap, cap);
            long theirs = check(link, 0, cap, o.checkMs), ours = crc32(flash);
            if (theirs != ours) throw new InstallException("crc", "what was read doesn't match the chip's own CRC (" + hex(theirs, 8) + ", read " + hex(ours, 8) + "). Try again.");
            ls.log("read " + flash.length + " bytes, CRC-32 " + hex(ours, 8) + " matches the chip's (" + inf.loaderText() + ", unit " + inf.unitId + ")");
            Result r = new Result(flash, inf, firmware, ours, System.currentTimeMillis() - t0);
            if (started) {
                link.send(SOFT_RESTART);   // the stage leaves to the firmware
                link.close();
                ls.step("back", 0, o.back / 1000);
                Thread.sleep(o.reboot);
                final String fw = firmware;
                Found back = waitFor(o, o.back, "back", x -> x.info == null && !x.identity.toLowerCase(Locale.ROOT).startsWith("ota-"));
                if (back != null) { back.link.close(); ls.log("the keyboard is back: " + back.identity); }
                else ls.log("the keyboard hasn't reappeared yet: if it doesn't start " + fw + ", switch it off and on");
            } else link.close();
            ls.step("done", cap, cap);
            return r;
        } catch (InstallException | InterruptedException | RuntimeException e) {
            if (started) { link.send(SOFT_RESTART); }
            link.close();
            throw e;
        }
    }
}
