import org.smk37.fwmanager.core.*; import java.nio.file.*; import java.util.*;
public class CatalogCheck { public static void main(String[] a) throws Exception {
  String html = new String(Files.readAllBytes(Paths.get(a[0], "index.html")), "UTF-8");
  Catalog c = Catalog.parse(html); int files = 0, ok = 0, desc = 0;
  for (Catalog.Entry e : c.entries) { if (!e.description.isEmpty()) desc++;
    for (Catalog.Variant v : e.variants.values()) { files++;
      byte[] b = Files.readAllBytes(Paths.get(a[0], v.pkg)); Fwsc.Package p = Fwsc.parse(b);
      if (Fwsc.sha256(b).equals(v.sha256) && b.length == v.size && p.product.equals(v.product) && p.filesOk) ok++; else System.out.println("MISMATCH " + v.pkg); } }
  System.out.println(c.entries.size() + " entries, " + files + " packages, " + ok + " verified (sha256, size, identity, checksums), " + desc + " with descriptions");
  Catalog.Entry m = c.entries.get(0); System.out.println(m.name + " " + m.version + " [" + m.tag + "] " + m.description + " | " + m.features + " | " + m.source);
  for (Catalog.Entry e : c.entries) if (e.warn != null) System.out.println("warn " + e.name + ": " + e.warn);
}}
