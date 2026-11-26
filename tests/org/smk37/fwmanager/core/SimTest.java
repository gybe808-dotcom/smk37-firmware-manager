// A simulated SMK-37 that speaks the update protocol, to test Updater's state machine end to end.
package org.smk37.fwmanager.core;
import java.nio.file.*; import java.util.*; import java.util.concurrent.*;

public class SimTest {
  static class Keyboard implements MidiBus {
    String identity, loaderId; byte[] image; byte[] flash; int inc = 0; long downUntil = 0;
    boolean inLoader = false, step1 = false, writing = false; int next = 0; int failAfter = -1; int writes = 0;
    String afterId; boolean refuseOpen = false;
    final List<long[]> step1Reqs = new ArrayList<>();
    Keyboard(String id, String loader, byte[] img, String after) { identity = id; loaderId = loader; image = img; flash = new byte[img.length]; afterId = after; }
    boolean present() { return System.currentTimeMillis() >= downUntil; }
    void reboot(boolean toLoader) { inc++; downUntil = System.currentTimeMillis() + 300; inLoader = toLoader; step1 = writing = false;
      if (!toLoader) identity = afterId; }
    class L implements Link {
      final int myInc = inc; final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>(); boolean closed;
      public boolean lost() { return myInc != inc || !present(); }
      public int dropped() { return 0; }
      public void drain() { q.clear(); }
      public void close() { closed = true; }
      public byte[] read(long ms) throws InterruptedException { return lost() ? null : q.poll(ms, TimeUnit.MILLISECONDS); }
      void req(long addr, int len) { q.add(Proto.requestPacket(addr, len, 0)); }
      public boolean send(byte[] b) {
        if (lost()) return false;
        if (Arrays.equals(b, Proto.HS_QUERY)) { q.add(Proto.identityPacket(inLoader ? loaderId : identity)); return true; }
        if (Arrays.equals(b, Proto.UPGRADE)) {
          if (!inLoader) { step1 = true; step1Reqs.clear(); step1Reqs.add(new long[]{0,64}); step1Reqs.add(new long[]{64,0x50}); step1Reqs.add(new long[]{image.length-512,512}); step1Reqs.add(new long[]{Proto.ADDR_STEP1_DONE,8}); next = 0; }
          else { writing = true; next = 0; }
          sendNext(); return true;
        }
        byte[] u = Proto.unpack7(b, 1, b.length - 2);
        int len = (u[11] & 0xFF) | ((u[12] & 0xFF) << 8);
        long addr = (u[7] & 0xFFL) | ((u[8] & 0xFFL) << 8) | ((u[9] & 0xFFL) << 16) | ((u[10] & 0xFFL) << 24);
        int s = 0; for (int i = 6; i < 14 + len; i++) s += u[i] & 0xFF;
        if ((~s & 0xFF) != (u[14 + len] & 0xFF)) throw new AssertionError("bad checksum");
        if (addr == Proto.ADDR_STEP1_DONE) { reboot(true); return true; }
        if (addr == Proto.ADDR_STEP2_DONE) { reboot(false); return true; }
        for (int i = 0; i < len; i++) if (u[14 + i] != image[(int) addr + i]) throw new AssertionError("wrong data at " + addr);
        if (writing) { System.arraycopy(u, 14, flash, (int) addr, len); writes++; if (writes == failAfter) { inc++; downUntil = System.currentTimeMillis() + 300; return true; } }
        sendNext(); return true;
      }
      void sendNext() {
        if (step1) { long[] r = step1Reqs.get(next++); req(r[0], (int) r[1]); }
        else if (writing) { int off = next * 512; if (off >= image.length) req(Proto.ADDR_STEP2_DONE, 8); else req(off, Math.min(512, image.length - off)); next++; }
      }
    }
    public List<Candidate> candidates() {
      if (!present()) return Collections.emptyList();
      return Collections.singletonList(new Candidate() {
        public String name() { return "SMK-37 Elite (sim)"; }
        public Link open(long ms) { return refuseOpen ? null : new L(); }
      });
    }
  }

  static Updater.Options fast(boolean allow) {
    Updater.Options o = new Updater.Options(); o.allowOtherLoader = allow; Updater.Timing t = o.timing;
    t.settle = 50; t.reboot = 100; t.gone = 2000; t.loader = 3000; t.jumped = 2000; t.back = 3000; t.idle = 2000;
    t.step1Idle = 1000; t.firstReq = 2000; t.resend = new long[]{500}; return o;
  }
  static final Updater.Listener QUIET = new Updater.Listener() { public void step(String s, long n, String d) {} public void log(String l) {} };
  static int fails = 0;
  static void check(String name, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + name); if (!ok) fails++; }
  static String code(ThrowingRun r) { try { r.run(); return "ok"; } catch (InstallException e) { return e.code; } catch (Exception e) { return e.toString(); } }
  interface ThrowingRun { void run() throws Exception; }

  public static void main(String[] a) throws Exception {
    Fwsc.Package elite = Fwsc.parse(Files.readAllBytes(Paths.get(a[0], "makkuro37-0.3-elite.fwsc")));
    Fwsc.Package fm1 = Fwsc.parse(Files.readAllBytes(Paths.get(a[0], "fm1-felucca-1.8.1.fwsc")));

    Keyboard k = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_703", elite.image, elite.product);
    String r = new Updater(k, QUIET).install(elite, fast(false));
    check("install genkigenki-style package: reports " + r, r.equals(elite.product) && Arrays.equals(k.flash, elite.image));

    k = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_703", elite.image, elite.product);
    Keyboard k1 = k; check("FM-1 package refused on SMK, nothing sent", code(() -> new Updater(k1, QUIET).install(fm1, fast(false))).equals("model") && k1.inc == 0);

    Keyboard k2 = new Keyboard("SMK-37 Elite_015", "ota-SMK-37 Elite_703", elite.image, elite.product);
    check("old stock V015 refused", code(() -> new Updater(k2, QUIET).install(elite, fast(false))).equals("oldstock") && k2.inc == 0);

    // a package bringing an unknown loader (e.g. another developer's firmware)
    Keyboard k3 = new Keyboard("SMK-37 Elite_016", "ota-SMK-37+VA_102", elite.image, "SMK-37+VA_102");
    check("unknown loader stops before writing", code(() -> new Updater(k3, QUIET).install(elite, fast(false))).equals("foreign") && k3.writes == 0 && k3.inLoader);
    Thread.sleep(400);
    String r3 = new Updater(k3, QUIET).resume(elite, fast(true));
    check("resume with 'allow other update modes' writes it: reports " + r3, Arrays.equals(k3.flash, elite.image) && r3.equals("SMK-37+VA_102"));

    Keyboard k4 = new Keyboard("SMK-37 Elite_016", "ota-SMK-37+VA_102", elite.image, "SMK-37+VA_102");
    String r4 = new Updater(k4, QUIET).install(elite, fast(true));
    check("install with option on goes straight through", Arrays.equals(k4.flash, elite.image) && r4.equals("SMK-37+VA_102"));

    Keyboard k5 = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_703", elite.image, elite.product); k5.failAfter = 300;
    String c5 = code(() -> new Updater(k5, QUIET).install(elite, fast(false)));
    k5.inc++; k5.inLoader = true; k5.writing = false; Thread.sleep(400); k5.writes = 0; k5.failAfter = -1;  // replugged, still in update mode
    String r5 = new Updater(k5, QUIET).resume(elite, fast(false));
    check("unplugged mid-write (" + c5 + "), Resume finishes it", c5.equals("lost") && Arrays.equals(k5.flash, elite.image) && r5.equals(elite.product));

    Keyboard k6 = new Keyboard("SMK-37 Elite_016", "x", elite.image, elite.product); k6.refuseOpen = true;
    check("port in use -> not found", code(() -> new Updater(k6, QUIET).install(elite, fast(false))).equals("notfound"));

    byte[] bad = Files.readAllBytes(Paths.get(a[0], "makkuro37-0.3-elite.fwsc")); bad[bad.length - 100] ^= 1;
    Fwsc.Package badp = Fwsc.parse(bad);
    Keyboard k7 = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_703", elite.image, elite.product);
    check("damaged package refused before sending", !badp.filesOk && code(() -> new Updater(k7, QUIET).install(badp, fast(false))).equals("damaged") && k7.inc == 0);

    // Baud Girl's SMK-37+VA 102 (real file): M-Vave-style package with its own loader
    if (a.length > 1) {
      Fwsc.Package bg = Fwsc.parse(Files.readAllBytes(Paths.get(a[1])));
      check("SMK-37+VA package parsed: " + bg.product + ", " + bg.fileCount + " files, M-Vave-style " + bg.mvaveStyleCustom(), bg.filesOk && bg.mvaveStyleCustom() && bg.product.equals("SMK-37+VA_102"));
      Keyboard kb = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_016", bg.image, "SMK-37+VA_102");
      check("SMK-37+VA: stops at M-Vave-style update mode when not allowed", code(() -> new Updater(kb, QUIET).install(bg, fast(false))).equals("foreign") && kb.writes == 0);
      Keyboard kb2 = new Keyboard("SMK-37 Elite_016", "ota-SMK-37 Elite_016", bg.image, "SMK-37+VA_102");
      String rb = new Updater(kb2, QUIET).install(bg, fast(true));
      check("SMK-37+VA on an Elite V016 with option on: reports " + rb, Arrays.equals(kb2.flash, bg.image) && rb.equals("SMK-37+VA_102"));
      Keyboard kb3 = new Keyboard("SMK-37+VA_102", "ota-SMK-37 Elite_703", elite.image, elite.product);  // step 1 boots the loader the new package brings
      String r8 = new Updater(kb3, QUIET).install(elite, fast(false));
      check("from SMK-37+VA back to a genkigenki firmware: reports " + r8, Arrays.equals(kb3.flash, elite.image));
      Fwsc.Package g = elite; check("genkigenki packages are not flagged M-Vave-style", !g.mvaveStyleCustom() && g.fileCount == 2);
    }

    // fragmented SysEx reassembly
    List<byte[]> got = new ArrayList<>(); SysexAssembler as = new SysexAssembler(got::add);
    byte[] pkt = Proto.response(0, elite.image, 0, 512, 0);
    for (int i = 0; i < pkt.length; i += 7) { as.feed(pkt, i, Math.min(7, pkt.length - i)); if (i == 70) as.feed(new byte[]{(byte)0xF8}, 0, 1); }
    check("SysEx reassembled from 7-byte pieces with a clock byte inside", got.size() == 1 && Arrays.equals(got.get(0), pkt));
    System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILED");
    System.exit(fails);
  }
}
