// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** genkigenki's firmware catalog, read from his site's page (https://genkigenki.github.io/smk37/): the FW list the
 *  page's installer uses (names, versions, one package per keyboard model with its SHA-256), plus each card's text. */
public final class Catalog {
    public static final String SITE = "https://genkigenki.github.io/smk37/";
    /** Keyboard model keys, as the site names them. */
    public static final String[] MODELS = { "elite", "pro", "mke", "fm1" };
    public static final String[] MODEL_NAMES = { "SMK-37 Elite", "SMK-37 Pro / Starrykey 37 Play", "MKE-P37", "FM-1" };

    public static final class Variant {
        public final String model, product, pkg, sha256; public final long size;
        Variant(String model, String product, String pkg, String sha256, long size) {
            this.model = model; this.product = product; this.pkg = pkg; this.sha256 = sha256; this.size = size;
        }
        public String fileName() { return pkg.substring(pkg.lastIndexOf('/') + 1); }
        public String url() { return SITE + pkg; }
    }

    public static final class Entry {
        public final String id, name, version; public final boolean community; public final String warn;
        public final Map<String, Variant> variants = new LinkedHashMap<>();
        public String description = "", tag = "", source = "";
        public final List<String> features = new ArrayList<>();
        Entry(String id, String name, String version, boolean community, String warn) {
            this.id = id; this.name = name; this.version = version; this.community = community; this.warn = warn;
        }
    }

    public final List<Entry> entries;
    Catalog(List<Entry> e) { entries = Collections.unmodifiableList(e); }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    /** Parses the site's index.html. Throws IllegalArgumentException when the page has no catalog. */
    @SuppressWarnings("unchecked")
    public static Catalog parse(String html) {
        int at = html.indexOf("const FW = [");
        if (at < 0) throw new IllegalArgumentException("the page has no firmware list (the site may have changed)");
        List<Object> fw = (List<Object>) MiniJson.parse(html, at + "const FW = ".length(), null);
        List<Entry> out = new ArrayList<>();
        for (Object o : fw) {
            Map<String, Object> f = (Map<String, Object>) o;
            Entry e = new Entry(str(f.get("id")), str(f.get("name")), str(f.get("version")),
                    Boolean.TRUE.equals(f.get("community")), f.get("warn") == null ? null : str(f.get("warn")));
            Map<String, Object> v = (Map<String, Object>) f.get("v");
            if (v != null) for (Map.Entry<String, Object> me : v.entrySet()) {
                Map<String, Object> x = (Map<String, Object>) me.getValue();
                String pkg = str(x.get("pkg"));
                if (!pkg.matches("^[A-Za-z0-9._/-]+\\.fwsc$") || pkg.contains("..")) continue;   // never a path elsewhere
                Number size = (Number) x.get("size");
                e.variants.put(me.getKey(), new Variant(me.getKey(), str(x.get("product")), pkg, str(x.get("sha256")).toLowerCase(), size == null ? -1 : size.longValue()));
            }
            card(html, e);
            out.add(e);
        }
        return new Catalog(out);
    }

    private static final Pattern P = Pattern.compile("<p>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern LI = Pattern.compile("<li>(.*?)</li>", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<span class=\"tag[^\"]*\">(.*?)</span>", Pattern.DOTALL);
    private static final Pattern SRC = Pattern.compile("<h3>\\s*<a href=\"(https?://[^\"]+)\"");

    /** The card's text (description, features, tag, source link); best effort, the catalog works without it. */
    private static void card(String html, Entry e) {
        int a = html.indexOf("id=\"fw-" + e.id + "\"");
        if (a < 0) return;
        int b = html.indexOf("</article>", a);
        String c = html.substring(a, b < 0 ? Math.min(html.length(), a + 6000) : b);
        int det = c.indexOf("<details");
        String body = det < 0 ? c : c.substring(0, det);   // (the model picker's own <p> is not the description)
        Matcher m = P.matcher(body); if (m.find()) e.description = text(m.group(1));
        m = LI.matcher(body); while (m.find()) e.features.add(text(m.group(1)));
        m = TAG.matcher(c); if (m.find()) e.tag = text(m.group(1));
        m = SRC.matcher(c); if (m.find()) e.source = m.group(1);
    }

    static String text(String h) {
        String t = h.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
        t = t.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
        Matcher m = Pattern.compile("&#x([0-9a-fA-F]+);").matcher(t);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(m.group(1), 16)))));
        m.appendTail(sb);
        t = sb.toString();
        m = Pattern.compile("&#(\\d+);").matcher(t); sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(Integer.parseInt(m.group(1))))));
        m.appendTail(sb);
        return sb.toString().replace("︎", "");
    }

    /** The site's model key for what a keyboard reports, or null when the identity doesn't say (e.g. "SMK-37+VA"). */
    public static String modelKey(Proto.Identity id) {
        if (id == null) return null;
        String m = id.bareModel().toUpperCase();
        if (m.equals("SMK-37 ELITE")) return "elite";
        if (m.equals("SMK-37 PRO") || m.startsWith("STARRYKEY-37")) return "pro";
        if (m.equals("MKE-P37")) return "mke";
        if (m.equals("FM-1")) return "fm1";
        return null;
    }
}
