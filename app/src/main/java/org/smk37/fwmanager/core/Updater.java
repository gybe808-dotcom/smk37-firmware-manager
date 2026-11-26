// SPDX-License-Identifier: GPL-3.0-only
// Port to Java of the Updater in fm1ota.js (Felucca / SLOOP installer, Copyright (C) 2026 Leo Kuroshita
// (@kurogedelic), Hügelton Instruments), as shipped in genkigenki's SMK37 installer page.
//
// Step 1: the running firmware reads parts of the package and stages the update loader. Step 2: the loader reads
// the whole image and writes it. In both steps the device sends read requests on the logical image and we answer.
//
// Differences from the original, for a general firmware manager:
//  - Options.allowOtherLoader: a package that is neither official nor of the Felucca / SLOOP family may bring its
//    own update loader. The original refuses any loader but its own; with this option a loader of the same
//    keyboard is written to as well. Off by default: the first try stops at the loader and names it.
//  - resume() waits for the keyboard to come back and checks what it reports, for every package.
package org.smk37.fwmanager.core;

import java.util.function.Predicate;

public final class Updater {

    public interface Listener {
        /** step: start, verify (n requests), loader, wait (n s), noreq (n s), write (n requests, detail: of total),
         *  written, reboot, back (n s), done (detail: identity). */
        void step(String step, long n, String detail);
        void log(String line);
    }

    public static final class Timing {
        public long open = 3000, step1Idle = 8000, step1Total = 60000, loader = 30000, jumped = 15000, firstReq = 30000,
                idle = 180000, back = 40000, settle = 2000, reboot = 3000, gone = 15000;
        public long[] resend = { 5000, 15000 };
    }

    public static final class Options {
        public boolean anyModel = true;          // another model name of the same keyboard (Elite package on a Pro)
        public boolean refuseOldStock = true;    // M-Vave firmware before V016: refused before anything is sent
        public boolean allowOtherLoader = false; // see the header
        public Timing timing = new Timing();
    }

    public static final class Dev {
        public final Link link; public final Proto.Identity id; public final String name;
        Dev(Link l, Proto.Identity i, String n) { link = l; id = i; name = n; }
    }

    private final MidiBus bus;
    private final Listener ls;

    public Updater(MidiBus bus, Listener listener) { this.bus = bus; this.ls = listener; }

    private void log(String s) { ls.log(s); }
    private static void sleep(long ms) throws InterruptedException { if (ms > 0) Thread.sleep(ms); }
    private static InstallException fail(String code, String msg) { return new InstallException(code, msg); }
    private static InstallException fail(String code, String msg, String detail, boolean written) { return new InstallException(code, msg, detail, written); }

    // ---- finding the keyboard ---------------------------------------------------------------------------------

    static Proto.Identity handshake(Link link, int tries) throws InterruptedException {
        link.drain();
        for (int t = 0; t < tries; t++) {
            if (!link.send(Proto.HS_QUERY)) return null;
            long end = System.currentTimeMillis() + 1000;
            while (System.currentTimeMillis() < end) {
                byte[] p = link.read(Math.max(1, end - System.currentTimeMillis()));
                if (p == null) break;
                Proto.Identity id = Proto.parseIdentity(p);
                if (id != null) return id;
            }
        }
        return null;
    }

    /** The first device that answers the handshake and passes filter; its link stays open. */
    public Dev find(Predicate<Proto.Identity> filter, long openMs) throws InterruptedException {
        for (MidiBus.Candidate c : bus.candidates()) {
            Link link = c.open(openMs);
            if (link == null) { log("port \"" + c.name() + "\": cannot open (in use by another app?)"); continue; }
            Proto.Identity id = handshake(link, 2);
            log("port \"" + c.name() + "\": " + (id != null ? id.text : "no answer"));
            if (id != null && (filter == null || filter.test(id))) return new Dev(link, id, c.name());
            link.close();
        }
        return null;
    }

    private Dev waitFor(Predicate<Proto.Identity> filter, long ms, long openMs, String tickStep, long tickOffset) throws InterruptedException {
        long t0 = System.currentTimeMillis(), end = t0 + ms;
        while (System.currentTimeMillis() < end) {
            Dev d = find(filter, openMs);
            if (d != null) return d;
            if (tickStep != null) ls.step(tickStep, (System.currentTimeMillis() - t0) / 1000 + tickOffset, "");
            sleep(Math.min(1000, Math.max(0, end - System.currentTimeMillis())));
        }
        return null;
    }

    private static boolean gone(Link link, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && !link.lost()) sleep(100);
        return link.lost();
    }

    /** What is connected (closes the link again), or null. */
    public Proto.Identity identify(Options o) throws InterruptedException {
        Dev d = find(null, o.timing.open);
        if (d == null) return null;
        d.link.close();
        return d.id;
    }

    // ---- serving read requests --------------------------------------------------------------------------------

    static final class Served {
        int served; boolean finished, lost, timeout, norequest, toomany;
        String outcome() {
            return finished ? "finished" : lost ? "port gone" : timeout ? "deadline" : norequest ? "no request" : toomany ? "too many requests" : "idle";
        }
    }

    interface Progress { void on(int served, long addr); }

    Served serve(Link link, byte[] image, long finishAddr, long idleMs, Progress progress,
                 long totalMs, long firstMs, int maxReq, long[] resendAt, Runnable onWaitSecond) throws InterruptedException, InstallException {
        Served r = new Served();
        long t0 = System.currentTimeMillis(), last = t0;
        int seen = 0, resendIdx = 0;
        long said = 0;
        for (;;) {
            long now = System.currentTimeMillis();
            if (totalMs > 0 && now - t0 > totalMs) { r.timeout = true; break; }
            if (seen == 0) {
                if (firstMs > 0 && now - t0 > firstMs) { r.norequest = true; break; }
                long s = (now - t0) / 1000;
                if (onWaitSecond != null && s > said) { said = s; onWaitSecond.run(); }
                if (resendAt != null && resendIdx < resendAt.length && now - t0 >= resendAt[resendIdx]) {
                    resendIdx++; log("no request yet: UPGRADE again"); link.send(Proto.UPGRADE);
                }
            }
            byte[] pkt = link.read(seen > 0 ? 1000 : 250);
            if (pkt == null) {
                if (link.lost()) { r.lost = true; break; }
                if ((seen > 0 || firstMs <= 0) && System.currentTimeMillis() - last > idleMs) break;
                continue;
            }
            Proto.Request q = Proto.parseRequest(pkt);
            if (q == null) continue;
            seen++; last = System.currentTimeMillis();
            if (q.addr == Proto.ADDR_STEP1_DONE || q.addr == Proto.ADDR_STEP2_DONE) {
                link.send(Proto.successResponse(q.addr));
                if (q.addr == finishAddr) { r.finished = true; break; }
                continue;
            }
            if (q.len > Proto.MAXDATA || q.addr + q.len > image.length)
                throw fail("badreq", "the keyboard asked for data outside the package (" + Long.toHexString(q.addr) + "+" + q.len + "): stopped", "", r.served > 0 && finishAddr == Proto.ADDR_STEP2_DONE);
            if (maxReq > 0 && r.served >= maxReq) { r.toomany = true; break; }
            sleep(10);
            if (!link.send(Proto.response(q.addr, image, (int) q.addr, q.len, q.fl))) { r.lost = true; break; }
            r.served++;
            if (progress != null) progress.on(r.served, q.addr);
        }
        if (link.dropped() > 0) log("(" + link.dropped() + " messages dropped: the device sent faster than they were read)");
        return r;
    }

    // ---- install / resume -------------------------------------------------------------------------------------

    private boolean loaderAccepted(Proto.Identity ota, Proto.Identity running, Fwsc.Package pkg, Options o) {
        if (Proto.otherSmk(ota)) return false;
        if (!Proto.sameKeyboard(ota.model, running.model)) return false;
        if (pkg.isOfficial()) return true;
        if (Proto.ourLoader(ota)) return true;
        return o.allowOtherLoader;
    }

    /** Full install: running firmware -> update loader -> new firmware. Returns what the keyboard reports at the end. */
    public String install(Fwsc.Package pkg, Options o) throws InterruptedException, InstallException {
        Timing t = o.timing;
        if (!pkg.filesOk) throw fail("damaged", "the package is damaged (its CRCs do not match): nothing was sent");
        Dev dev = find(id -> !id.isLoader(), t.open);
        if (dev == null) {
            Dev ota = find(Proto.Identity::isLoader, t.open);
            if (ota != null) { ota.link.close(); throw fail("inloader", "the keyboard is already in update mode (" + ota.id.text + "): use Resume", ota.id.text, false); }
            throw fail("notfound", "keyboard not found (USB cable, OTG adapter, and no other app using it?)");
        }
        if (Proto.otherSmk(dev.id)) { dev.link.close(); throw fail("other", "the keyboard runs a firmware with its own updater (" + dev.id.text + "): nothing was sent", dev.id.text, false); }
        if (o.refuseOldStock && !pkg.isOfficial() && Proto.oldStock(dev.id)) {
            dev.link.close();
            throw fail("oldstock", "the keyboard runs M-Vave's firmware " + dev.id.text + ": update it to V016 with M-Vave's updater first. Nothing was sent.", dev.id.text, false);
        }
        if (!dev.id.model.equals(pkg.model) && !(o.anyModel && Proto.sameKeyboard(dev.id.model, pkg.model))) {
            dev.link.close();
            throw fail("model", "the keyboard is " + dev.id.text + ", the package is for " + pkg.product + ": nothing was sent", dev.id.text, false);
        }
        ls.step("start", 0, dev.id.text);
        log("installing " + pkg.product + " over " + dev.id.text + " on \"" + dev.name + "\"");
        dev.link.send(Proto.UPGRADE);
        long t1 = System.currentTimeMillis();
        sleep(t.settle);
        Served s1 = serve(dev.link, pkg.image, Proto.ADDR_STEP1_DONE, t.step1Idle, (n, a) -> ls.step("verify", n, ""),
                t.step1Total, 0, 0, null, null);
        if (s1.finished) sleep(40);
        dev.link.close();
        log("step 1: " + s1.served + " requests in " + (System.currentTimeMillis() - t1) / 1000 + " s: " + s1.outcome());
        if (s1.timeout) throw fail("timeout", "the keyboard's check of the package did not finish within " + t.step1Total / 1000 + " s: nothing was written. Switch it off and on.");
        boolean jumped = !s1.finished && s1.lost && s1.served == 0;
        if (!s1.finished && !jumped)
            throw fail(s1.lost ? "lost" : "stopped", "the keyboard " + (s1.lost ? "was disconnected" : "stopped") + " after " + s1.served + " requests: nothing was written");
        ls.step("loader", 0, "");
        gone(dev.link, t.gone);
        sleep(t.reboot);
        long wait = jumped ? t.jumped : t.loader;
        Dev ota = waitFor(Proto.Identity::isLoader, wait, t.open, "wait", t.reboot / 1000);
        if (jumped && !(ota != null && Proto.ourLoader(ota.id) && Proto.sameKeyboard(ota.id.model, dev.id.model))) {
            if (ota != null) ota.link.close();
            throw fail(ota != null ? "foreign" : "lost", ota != null
                    ? "the keyboard restarted into the update mode of another firmware (" + ota.id.text + ") without checking the package: nothing was written"
                    : "the keyboard was disconnected before it asked for anything: nothing was written", ota != null ? ota.id.text : "", false);
        }
        if (ota == null)
            throw fail("noloader", "the update mode did not appear within " + (wait + t.reboot) / 1000 + " s. Replug the keyboard, then press Resume: it goes on where it stopped.");
        if (!loaderAccepted(ota.id, dev.id, pkg, o)) {
            ota.link.close();
            throw fail("foreign", "the keyboard switched to an update mode this app does not know (" + ota.id.text + "). Nothing was written. "
                    + "Switch the keyboard off and on to cancel, or turn on \"Allow other update modes\" and press Resume to write anyway.", ota.id.text, false);
        }
        Served s2 = write(ota, pkg.image, t);
        if (!s2.finished) throw writeFail(s2, t);
        ls.step("written", 0, "");
        return comeBack(ota, pkg, o);
    }

    private String comeBack(Dev ota, Fwsc.Package pkg, Options o) throws InterruptedException, InstallException {
        Timing t = o.timing;
        ls.step("reboot", 0, "");
        gone(ota.link, t.gone);
        sleep(t.reboot);
        Dev back = waitFor(id -> !id.isLoader(), t.back, t.open, "back", 0);
        if (back == null) throw fail("noreturn", "written, but the keyboard did not come back: switch it off and on", "", true);
        back.link.close();
        if (!back.id.text.equals(pkg.product)) {
            if (o.allowOtherLoader) log("note: the package says " + pkg.product + ", the keyboard reports " + back.id.text);
            else throw fail("mismatch", "installed, but the keyboard reports " + back.id.text + " (the package says " + pkg.product + ")", back.id.text, true);
        }
        ls.step("done", 0, back.id.text);
        return back.id.text;
    }

    Served write(Dev ota, byte[] image, Timing t) throws InterruptedException, InstallException {
        log("update mode " + ota.id.text + " on \"" + ota.name + "\"");
        ota.link.send(Proto.UPGRADE);
        long t2 = System.currentTimeMillis();
        final long total = (image.length + Proto.MAXDATA - 1) / Proto.MAXDATA;
        final long[] waited = { 0 };
        Served s2 = serve(ota.link, image, Proto.ADDR_STEP2_DONE, t.idle, (n, a) -> ls.step("write", n, Long.toString(total)),
                0, t.firstReq, (int) (3 * total + 64), Proto.ourLoader(ota.id) ? t.resend : null,
                () -> { waited[0]++; if (waited[0] >= 3) ls.step("noreq", waited[0], ""); });
        ota.link.close();
        log("step 2: " + s2.served + " requests in " + (System.currentTimeMillis() - t2) / 1000 + " s: " + s2.outcome());
        return s2;
    }

    private InstallException writeFail(Served s2, Timing t) {
        if (s2.norequest) return fail("norequest", "the update mode appeared but did not ask for data within " + t.firstReq / 1000 + " s: nothing was written. Replug the keyboard and press Resume.");
        if (s2.toomany) return fail("toomany", "the keyboard kept asking (" + s2.served + " requests, more than a write needs): stopped. Replug and press Resume.", "", true);
        return fail(s2.lost ? "lost" : "stopped", "the update " + (s2.lost ? "was disconnected" : "stopped") + " after " + s2.served
                + " requests. Replug and press Resume to finish it (the keyboard stays in update mode).", "", s2.served > 0);
    }

    /** The keyboard is already in update mode: write the package. Returns what the keyboard reports at the end. */
    public String resume(Fwsc.Package pkg, Options o) throws InterruptedException, InstallException {
        Timing t = o.timing;
        if (!pkg.filesOk) throw fail("damaged", "the package is damaged (its CRCs do not match): nothing was sent");
        Dev ota = find(Proto.Identity::isLoader, t.open);
        if (ota == null) throw fail("notinloader", "no keyboard in update mode found (use Install for a keyboard that runs normally)");
        if (Proto.otherSmk(ota.id)) { ota.link.close(); throw fail("foreign", "the keyboard is in the update mode of a firmware with its own updater (" + ota.id.text + "): finish it with that updater", ota.id.text, false); }
        if (!Proto.ourLoader(ota.id) && !pkg.isOfficial() && !o.allowOtherLoader) {
            ota.link.close();
            throw fail("foreign", "the keyboard is in an update mode this app does not know (" + ota.id.text + "): turn on \"Allow other update modes\" to write to it", ota.id.text, false);
        }
        String lm = ota.id.bareModel();
        if (!lm.equals(pkg.model) && !(o.anyModel && Proto.sameKeyboard(lm, pkg.model))) {
            ota.link.close();
            throw fail("model", "the keyboard is in the update mode of " + ota.id.text + ", the package is for " + pkg.product, ota.id.text, false);
        }
        ls.step("start", 0, ota.id.text);
        Served s2 = write(ota, pkg.image, t);
        if (!s2.finished) throw writeFail(s2, t);
        ls.step("written", 0, "");
        return comeBack(ota, pkg, o);
    }
}
