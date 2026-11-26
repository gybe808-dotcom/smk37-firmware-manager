// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.smk37.fwmanager.core.Fwsc;
import org.smk37.fwmanager.core.InstallException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The firmware packages the user imported, kept in the app's own storage. */
public final class FirmwareLibrary {
    public static final class Entry {
        public final File file; public final Fwsc.Package pkg; public final String error;
        Entry(File f, Fwsc.Package p, String e) { file = f; pkg = p; error = e; }
    }

    private static final int MAX_SIZE = 4 * 1024 * 1024;
    private final File dir;
    private final ContentResolver cr;

    public FirmwareLibrary(Context ctx) {
        dir = new File(ctx.getFilesDir(), "firmware");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        cr = ctx.getContentResolver();
    }

    public List<Entry> list() {
        File[] fs = dir.listFiles();
        List<Entry> out = new ArrayList<>();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : fs) {
            try { out.add(new Entry(f, Fwsc.parse(Files.readAllBytes(f.toPath())), null)); }
            catch (InstallException | IOException e) { out.add(new Entry(f, null, e.getMessage())); }
        }
        return out;
    }

    /** Copies a picked file into the library. Throws when it is not a firmware package. */
    public Entry importUri(Uri uri) throws IOException, InstallException {
        byte[] data;
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) throw new IOException("cannot open the file");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            while ((n = is.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > MAX_SIZE) throw new IOException("the file is too large for a firmware package"); }
            data = bo.toByteArray();
        }
        Fwsc.Package pkg = Fwsc.parse(data);     // refuses what is not a package
        String name = displayName(uri);
        if (name == null || name.trim().isEmpty()) name = pkg.product.replaceAll("[^A-Za-z0-9._ -]", "_") + ".fwsc";
        name = name.replaceAll("[/\\\\]", "_");
        File f = new File(dir, name);
        for (int i = 2; f.exists(); i++) {
            if (Arrays.equals(Files.readAllBytes(f.toPath()), data)) return new Entry(f, pkg, null);   // already there
            String base = name.replaceFirst("(\\.[^.]*)?$", "");
            String ext = name.substring(base.length());
            f = new File(dir, base + " (" + i + ")" + ext);
        }
        try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(data); }
        return new Entry(f, pkg, null);
    }

    public boolean delete(Entry e) { return e.file.delete(); }

    private String displayName(Uri uri) {
        try (Cursor c = cr.query(uri, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) { }
        String p = uri.getLastPathSegment();
        return p == null ? null : p.substring(p.lastIndexOf('/') + 1);
    }
}
