// A simulated keyboard with m-bootloader's stage, to test Backup end to end:
// firmware -> takes the helper through its update route -> restarts into the stage -> answers reads -> back.
package org.smk37.fwmanager.core;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public class BackupSimTest {
    enum Mode { FIRMWARE, STAGE, MIDIMODE }

    static class Keyboard implements MidiBus {
        String firmware; Mode mode; byte[] flash = new byte[Backup.FLASH_SIZE];
        int inc = 0; long downUntil = 0;
        boolean refuseBlank = false, refuseListed = false, everythingRefused = false;
        byte[] serving; int next; boolean updating;
        int corruptReadAt = -1, reads = 0, restarts = 0, helperServed = 0;
        final List<String> commandsSeen = new ArrayList<>();

        Keyboard(String firmware, Mode mode) {
            this.firmware = firmware; this.mode = mode;
            Random r = new Random(42); r.nextBytes(flash);
        }
        boolean present() { return System.currentTimeMillis() >= downUntil; }
        void reboot(Mode to) { inc++; downUntil = System.currentTimeMillis() + 300; mode = to; updating = false; }

        class L implements Link {
            final int myInc = inc; final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
            public boolean lost() { return myInc != inc || !present(); }
            public int dropped() { return 0; }
            public void drain() { q.clear(); }
            public void close() {}
            public byte[] read(long ms) throws InterruptedException { return lost() ? null : q.poll(ms, TimeUnit.MILLISECONDS); }

            public boolean send(byte[] b) {
                if (lost()) return false;
                if (Arrays.equals(b, Proto.UPGRADE)) {
                    if (mode != Mode.FIRMWARE) return true;
                    updating = true; next = 0;
                    q.add(Proto.requestPacket(0, 64, 0));   // the firmware reads the package head first
                    return true;
                }
                if (Arrays.equals(b, Backup.SOFT_RESTART)) {
                    if (mode == Mode.STAGE) { restarts++; reboot(Mode.FIRMWARE); }
                    return true;
                }
                Backup.Message m = Backup.parse(b);
                if (m != null && m.command != 0x30) { reply(m); return true; }   // (0x30: the host's package data, below)
                // a package response from the host: the firmware decides from the head whether to take it
                byte[] u = Proto.unpack7(b, 1, b.length - 2);
                if (u.length < 15 || (u[2] & 0xFF) != 0x30 || !updating) return true;
                long addr = (u[7] & 0xFFL) | ((u[8] & 0xFFL) << 8) | ((u[9] & 0xFFL) << 16) | ((u[10] & 0xFFL) << 24);
                if (addr == Proto.ADDR_STEP1_DONE) { reboot(Mode.STAGE); return true; }
                int len = (u[11] & 0xFF) | ((u[12] & 0xFF) << 8);
                helperServed += len;
                if (addr == 0) {
                    byte[] head = Arrays.copyOfRange(u, 14, 14 + len);
                    int files = (int) (Fwsc.jlDec(head, 0, 0x40)[8] & 0xFF);
                    boolean listed = files == 2;
                    if (everythingRefused || (listed && refuseListed) || (!listed && refuseBlank)) { updating = false; return true; }   // stops asking
                    q.add(Proto.requestPacket(0x40, 0x50 * files, 0));
                    return true;
                }
                q.add(Proto.requestPacket(Proto.ADDR_STEP1_DONE, 8, 0));
                return true;
            }

            void reply(Backup.Message m) {
                commandsSeen.add(Integer.toHexString(m.command));
                switch (m.command) {
                    case Backup.CMD_IDENTITY: {
                        String id = mode == Mode.FIRMWARE ? firmware : "ota-SMK-37 Elite_099";
                        q.add(Backup.frame(0x11, Arrays.copyOf(id.getBytes(), 27)));
                        break;
                    }
                    case Backup.CMD_INFO: {
                        if (mode == Mode.FIRMWARE) return;   // firmware doesn't know it
                        byte[] b = new byte[40];
                        System.arraycopy("MBOOT".getBytes(), 0, b, 0, 5);
                        b[5] = 1; b[6] = (byte) (mode == Mode.STAGE ? 2 : 1); b[8] = 0x0F; b[9] = (byte) 0x98;
                        b[10] = 0; b[11] = 0; b[12] = 0x10; b[13] = 0;            // 1 MiB
                        b[14] = 0x14; b[15] = 0x60; b[16] = (byte) 0xEB; b[17] = 0;
                        for (int i = 0; i < 8; i++) b[18 + i] = (byte) (0xA0 + i);
                        System.arraycopy("2.4-395e6cc".getBytes(), 0, b, 28, 11);
                        q.add(Backup.frame(0x12, b));
                        break;
                    }
                    case Backup.CMD_READ: {
                        if (mode == Mode.FIRMWARE) return;
                        long a = (m.body[1] & 0xFFL) | ((m.body[2] & 0xFFL) << 8) | ((m.body[3] & 0xFFL) << 16) | ((m.body[4] & 0xFFL) << 24);
                        int c = (m.body[5] & 0xFF) | ((m.body[6] & 0xFF) << 8);
                        byte[] body = new byte[8 + c];
                        System.arraycopy(m.body, 0, body, 0, 8);
                        System.arraycopy(flash, (int) a, body, 8, c);
                        if (reads++ == corruptReadAt) body[8] ^= 1;   // a bad read the CRC must catch
                        q.add(Backup.frame(0x23, body));
                        break;
                    }
                    case Backup.CMD_CHECK: {
                        if (mode == Mode.FIRMWARE) return;
                        long crc = Backup.crc32(flash);
                        byte[] body = new byte[12];
                        System.arraycopy(m.body, 0, body, 0, 8);
                        for (int i = 0; i < 4; i++) body[8 + i] = (byte) (crc >>> (8 * i));
                        q.add(Backup.frame(0x24, body));
                        break;
                    }
                }
            }
        }

        public List<Candidate> candidates() {
            if (!present()) return Collections.emptyList();
            return Collections.singletonList(new Candidate() {
                public String name() { return "SMK-37 Elite (sim)"; }
                public Link open(long ms) { return new L(); }
            });
        }
    }

    static Backup.Options fast() {
        Backup.Options o = new Backup.Options();
        o.helperIdle = 1500; o.stageWait = 4000; o.back = 4000; o.reboot = 100; o.readMs = 300; o.checkMs = 1000;
        return o;
    }

    static int fails = 0;
    static void check(String name, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + name); if (!ok) fails++; }

    public static void main(String[] a) throws Exception {
        Path assets = Paths.get(a[0]);
        Backup.Packages pk = (kind, variant) -> Files.readAllBytes(assets.resolve(
                (kind.equals("stageListed") ? "stage-" + variant + "-listed" : "stage-" + variant) + ".fwsc"));
        List<String> steps = new ArrayList<>();
        Backup.Listener quiet = new Backup.Listener() {
            public void step(String s, long n, long t) { if (steps.isEmpty() || !steps.get(steps.size() - 1).equals(s)) steps.add(s); }
            public void log(String l) {}
        };

        Keyboard k = new Keyboard("SMK-37 Elite_016", Mode.FIRMWARE);
        Backup.Result r = new Backup(k, quiet, pk).run(fast());
        check("Elite V016: full 1 MiB read through the helper, byte for byte", Arrays.equals(r.flash, k.flash));
        check("  CRC checked against the chip's: " + Backup.hex(r.crc, 8), r.crc == Backup.crc32(k.flash));
        check("  the keyboard was sent back to its firmware", k.restarts == 1 && k.mode == Mode.FIRMWARE);
        check("  steps in order: " + steps, steps.indexOf("helper") < steps.indexOf("read") && steps.indexOf("read") < steps.indexOf("check") && steps.contains("done"));
        check("  only identity / info / read / check were ever sent: " + new TreeSet<>(k.commandsSeen), new TreeSet<>(Arrays.asList("11", "12", "23", "24")).containsAll(k.commandsSeen));
        check("  name: " + r.baseName(), r.baseName().matches("smk37-\\d{8}-\\d{6} SMK-37 Elite_016"));
        check("  json has the unit, loader and hashes", r.json("0.3.0").contains("\"unit id\": \"a0a1a2a3a4a5a6a7\"") && r.json("0.3.0").contains("\"sha256\": \"" + Fwsc.sha256(k.flash) + "\"")
                && r.json("0.3.0").contains("\"loader\": \"web stage 2.4-395e6cc\""));

        Keyboard k2 = new Keyboard("SMK-37 Elite_016", Mode.FIRMWARE); k2.refuseBlank = true;
        Backup.Result r2 = new Backup(k2, quiet, pk).run(fast());
        check("firmware refusing the first helper package: the listed one follows", Arrays.equals(r2.flash, k2.flash));

        Keyboard k3 = new Keyboard("SMK-37 Elite_016", Mode.FIRMWARE); k3.everythingRefused = true;
        String c3 = code(() -> new Backup(k3, quiet, pk).run(fast()));
        check("firmware refusing both: stops, nothing changed (" + c3 + ")", c3.equals("refusedhelper") && k3.mode == Mode.FIRMWARE && k3.inc == 0);

        Keyboard k4 = new Keyboard("SMK-37 Elite_016", Mode.MIDIMODE);
        Backup.Result r4 = new Backup(k4, quiet, pk).run(fast());
        check("m-bootloader MIDI mode: read directly, no helper, no restart", Arrays.equals(r4.flash, k4.flash) && k4.helperServed == 0 && k4.restarts == 0
                && r4.json("x").contains("MIDI mode"));

        Keyboard k5 = new Keyboard("SMK-37 Elite_016", Mode.FIRMWARE); k5.corruptReadAt = 700;
        String c5 = code(() -> new Backup(k5, quiet, pk).run(fast()));
        check("a corrupted read is caught by the CRC (" + c5 + "), and the keyboard still goes back", c5.equals("crc") && k5.restarts == 1);

        Keyboard k6 = new Keyboard("SMK-37_930", Mode.FIRMWARE);
        String c6 = code(() -> new Backup(k6, quiet, pk).run(fast()));
        check("ChanceTheMaker's SMK-37_930: refused before sending anything", c6.equals("cannot") && k6.helperServed == 0);

        Keyboard k7 = new Keyboard("ota-SMK-37 Elite_703", Mode.FIRMWARE);
        String c7 = code(() -> new Backup(k7, quiet, pk).run(fast()));
        check("a keyboard in update mode: refused", c7.equals("cannot"));

        check("variants: Elite/Pro/+VA/FM-1", "smk37-elite".equals(Backup.variantOf("SMK-37 Elite_703")) && "smk37-pro".equals(Backup.variantOf("SMK-37+VA_102"))
                && "smk37-pro".equals(Backup.variantOf("SMK-37 Pro_016")) && "fm1".equals(Backup.variantOf("FM-1_016")) && Backup.variantOf("Mystery_1") == null);

        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
        System.exit(fails);
    }

    interface Run { void run() throws Exception; }
    static String code(Run r) { try { r.run(); return "ok"; } catch (InstallException e) { return e.code; } catch (Exception e) { return e.toString(); } }
}
