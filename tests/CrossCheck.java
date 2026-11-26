// Compares Fwsc.parse and Proto.response with the original JavaScript (ref.js output).
import org.smk37.fwmanager.core.*;
import java.nio.file.*; import java.util.*;
public class CrossCheck {
  public static void main(String[] a) throws Exception {
    Path dir = Paths.get(a[0]); List<String> out = new ArrayList<>();
    List<Path> fs = new ArrayList<>(); try (var s = Files.list(dir)) { s.filter(p -> p.toString().endsWith(".fwsc")).forEach(fs::add); }
    fs.sort(Comparator.comparing(p -> p.getFileName().toString()));
    for (Path p : fs) {
      Fwsc.Package k = Fwsc.parse(Files.readAllBytes(p));
      out.add(String.join("|", p.getFileName().toString(), k.product, "" + k.blocks, "" + k.filesOk, Fwsc.sha256(k.image)));
    }
    Fwsc.Package k = Fwsc.parse(Files.readAllBytes(dir.resolve("makkuro37-0.3-elite.fwsc")));
    byte[] r = Proto.response(0x1234, k.image, 0x1234, 512, 3);
    out.add("RESP|" + Fwsc.sha256(r) + "|" + r.length);
    System.out.println(String.join("\n", out));
  }
}
