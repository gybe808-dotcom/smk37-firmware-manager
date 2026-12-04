// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;

import org.smk37.fwmanager.core.Backup;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Full flash backups kept in the app (files/backups: NAME.bin and NAME.json, as M-Flasher saves them),
 *  and the backup helper packages that ship in assets/mboot. */
public final class BackupStore {
    public static final class Entry {
        public final File bin, json; public final long size, modified;
        public final String firmware, crc, unitId, loader, saved;
        Entry(File bin, File json, String firmware, String crc, String unitId, String loader, String saved) {
            this.bin = bin; this.json = json; this.size = bin.length(); this.modified = bin.lastModified();
            this.firmware = firmware; this.crc = crc; this.unitId = unitId; this.loader = loader; this.saved = saved;
        }
        public String name() { return bin.getName().replaceFirst("\\.bin$", ""); }
        public boolean complete() { return size == Backup.FLASH_SIZE; }
    }

    private final File dir;
    private final AssetManager assets;
    private final ContentResolver cr;

    public BackupStore(Context ctx) {
        dir = new File(ctx.getFilesDir(), "backups");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        assets = ctx.getAssets();
        cr = ctx.getContentResolver();
    }

    /** The helper packages, for Backup. */
    public Backup.Packages packages() {
        return (kind, variant) -> {
            String file = "mboot/stage-" + variant + ("stageListed".equals(kind) ? "-listed" : "") + ".fwsc";
            try (InputStream is = assets.open(file)) { return readAll(is); }
        };
    }

    public Entry save(Backup.Result r, String toolVersion) throws IOException {
        String base = r.baseName();
        File bin = new File(dir, base + ".bin"), json = new File(dir, base + ".json");
        for (int i = 2; bin.exists(); i++) { bin = new File(dir, base + " (" + i + ").bin"); json = new File(dir, base + " (" + i + ").json"); }
        write(bin, r.flash);
        write(json, r.json(toolVersion).getBytes(StandardCharsets.UTF_8));
        return load(bin);
    }

    public List<Entry> list() {
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".bin"));
        List<Entry> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));   // newest first
        for (File f : fs) out.add(load(f));
        return out;
    }

    private Entry load(File bin) {
        File json = new File(dir, bin.getName().replaceFirst("\\.bin$", ".json"));
        String text = "";
        try { if (json.exists()) text = new String(Files.readAllBytes(json.toPath()), StandardCharsets.UTF_8); } catch (IOException ignored) { }
        return new Entry(bin, json, field(text, "firmware"), field(text, "crc32"), field(text, "unit id"), field(text, "loader"), field(text, "saved"));
    }

    private static String field(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    /** Copies a backup's .bin to where the user picked (Downloads, Google Drive...). */
    public void export(Entry e, Uri to) throws IOException {
        try (OutputStream os = cr.openOutputStream(to)) {
            if (os == null) throw new IOException("cannot write there");
            os.write(Files.readAllBytes(e.bin.toPath()));
        }
    }

    public boolean delete(Entry e) {
        boolean ok = e.bin.delete();
        //noinspection ResultOfMethodCallIgnored
        e.json.delete();
        return ok;
    }

    private static void write(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".part");
        try (FileOutputStream fo = new FileOutputStream(tmp)) { fo.write(data); fo.getFD().sync(); }
        if (!tmp.renameTo(f)) throw new IOException("cannot save " + f.getName());
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }
}
