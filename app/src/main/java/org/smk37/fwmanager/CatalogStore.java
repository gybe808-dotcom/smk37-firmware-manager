// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.content.Context;
import android.content.res.AssetManager;

import org.smk37.fwmanager.core.Catalog;
import org.smk37.fwmanager.core.Fwsc;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** genkigenki's catalog, fetched from his site (a build may also carry a snapshot in assets/genkigenki);
 *  "Update catalog" fetches the current page, and packages are downloaded when they are first installed. Every
 *  package is checked against the SHA-256 and size the catalog gives before it is used. */
public final class CatalogStore {
    public interface Progress { void on(long done, long total); }

    private static final String ASSET_DIR = "genkigenki";
    private static final int MAX_PAGE = 8 * 1024 * 1024, MAX_PKG = 4 * 1024 * 1024;

    private final AssetManager assets;
    private final File dir, fwDir, page;
    private final Set<String> bundled = new HashSet<>();
    private Catalog catalog;
    private boolean fromSite;

    public CatalogStore(Context ctx) {
        assets = ctx.getAssets();
        dir = new File(ctx.getFilesDir(), "catalog");
        fwDir = new File(dir, "firmware");
        //noinspection ResultOfMethodCallIgnored
        fwDir.mkdirs();
        page = new File(dir, "index.html");
        try { String[] l = assets.list(ASSET_DIR + "/firmware"); if (l != null) bundled.addAll(Arrays.asList(l)); } catch (IOException ignored) { }
    }

    public Catalog catalog() { return catalog; }
    /** true: the catalog was fetched from the site; false: the snapshot inside the app. */
    public boolean fromSite() { return fromSite; }
    public long pageDate() { return page.exists() ? page.lastModified() : 0; }

    /** The saved catalog, else the snapshot inside the app if there is one, else null (fetch it with refresh()). */
    public Catalog load() throws IOException {
        if (page.exists()) {
            try { catalog = Catalog.parse(new String(Files.readAllBytes(page.toPath()), StandardCharsets.UTF_8)); fromSite = true; return catalog; }
            catch (IllegalArgumentException e) { /* a damaged copy: fall back to the snapshot */ }
        }
        InputStream is;
        try { is = assets.open(ASSET_DIR + "/index.html"); }
        catch (IOException none) { catalog = null; return null; }   // (builds without the snapshot: fetched on first use)
        try (InputStream in = is) {
            catalog = Catalog.parse(new String(readAll(in, MAX_PAGE), StandardCharsets.UTF_8));
            fromSite = false;
            return catalog;
        }
    }

    /** Fetches the site's page; returns the new catalog (the old one stays if the page can't be read). */
    public Catalog refresh() throws IOException {
        byte[] b = get(Catalog.SITE, MAX_PAGE, null);
        Catalog c = Catalog.parse(new String(b, StandardCharsets.UTF_8));   // throws before anything is saved
        File tmp = new File(dir, "index.html.part");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(b); }
        if (!tmp.renameTo(page)) throw new IOException("cannot save the catalog");
        catalog = c; fromSite = true;
        return c;
    }

    public enum Where { INCLUDED, DOWNLOADED, ONLINE }

    public Where where(Catalog.Variant v) {
        File f = new File(fwDir, v.fileName());
        if (f.exists() && f.length() == v.size) return Where.DOWNLOADED;
        if (bundled.contains(v.fileName())) return Where.INCLUDED;
        return Where.ONLINE;
    }

    /** The package's bytes, verified; null when it must be downloaded first. */
    public byte[] bytes(Catalog.Variant v) throws IOException {
        File f = new File(fwDir, v.fileName());
        if (f.exists()) {
            byte[] b = Files.readAllBytes(f.toPath());
            if (ok(b, v)) return b;
        }
        if (bundled.contains(v.fileName())) {
            try (InputStream is = assets.open(ASSET_DIR + "/firmware/" + v.fileName())) {
                byte[] b = readAll(is, MAX_PKG);
                if (ok(b, v)) return b;   // (a different file of the same name: the catalog has a newer build)
            }
        }
        return null;
    }

    public byte[] download(Catalog.Variant v, Progress p) throws IOException {
        byte[] b = get(v.url(), MAX_PKG, p);
        if (!ok(b, v)) throw new IOException("the download of " + v.fileName() + " does not match the catalog (SHA-256): not used");
        File tmp = new File(fwDir, v.fileName() + ".part");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(b); }
        if (!tmp.renameTo(new File(fwDir, v.fileName()))) throw new IOException("cannot save " + v.fileName());
        return b;
    }

    private static boolean ok(byte[] b, Catalog.Variant v) {
        return (v.size < 0 || b.length == v.size) && Fwsc.sha256(b).equals(v.sha256);
    }

    private static byte[] get(String url, int max, Progress p) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "SMK37-Firmware-Manager-Android");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("the site answered " + code + " for " + url);
            long total = c.getContentLength();
            try (InputStream is = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384]; int n;
                while ((n = is.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > max) throw new IOException("the download is larger than expected: stopped");
                    if (p != null) p.on(bo.size(), total);
                }
                return bo.toByteArray();
            }
        } finally { c.disconnect(); }
    }

    private static byte[] readAll(InputStream is, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = is.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > max) throw new IOException("too large"); }
        return bo.toByteArray();
    }
}
