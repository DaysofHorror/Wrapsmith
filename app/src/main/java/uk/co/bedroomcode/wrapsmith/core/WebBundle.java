package uk.co.bedroomcode.wrapsmith.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The web files that go into assets/www/ of the generated app. */
public final class WebBundle {

    /** Relative path (e.g. "index.html", "img/logo.png") to file contents. */
    public final Map<String, byte[]> files;

    private WebBundle(Map<String, byte[]> files) {
        this.files = files;
    }

    public static WebBundle fromFile(String fileName, byte[] data) throws IOException {
        String lower = fileName == null ? "" : fileName.toLowerCase();
        boolean isZip = data.length > 4 && data[0] == 'P' && data[1] == 'K' && data[2] == 3 && data[3] == 4;
        if (isZip || lower.endsWith(".zip")) return fromZip(data);
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("index.html", data);
        return new WebBundle(m);
    }

    private static WebBundle fromZip(byte[] data) throws IOException {
        Map<String, byte[]> all = new LinkedHashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (e.isDirectory() || name.startsWith("__MACOSX/") || name.contains("/.") || name.startsWith(".")
                        || name.contains("../")) continue;
                all.put(name, readAll(zin));
            }
        }
        if (all.isEmpty()) throw new IOException("The zip is empty");

        // The app's root is the folder holding the shallowest index.html.
        String best = null;
        for (String name : all.keySet()) {
            String base = name.substring(name.lastIndexOf('/') + 1).toLowerCase();
            if (base.equals("index.html") || base.equals("index.htm")) {
                if (best == null || depth(name) < depth(best)) best = name;
            }
        }
        String renameTo = null;
        if (best == null) {
            // No index.html: accept a zip with exactly one .html file.
            for (String name : all.keySet()) {
                if (name.toLowerCase().endsWith(".html") || name.toLowerCase().endsWith(".htm")) {
                    if (best != null) throw new IOException("No index.html in the zip, and more than one .html file");
                    best = name;
                }
            }
            if (best == null) throw new IOException("No .html file found in the zip");
        }
        String root = best.contains("/") ? best.substring(0, best.lastIndexOf('/') + 1) : "";
        if (!best.substring(root.length()).equals("index.html")) renameTo = best;

        Map<String, byte[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> en : all.entrySet()) {
            if (!en.getKey().startsWith(root)) continue;
            String rel = en.getKey().substring(root.length());
            if (en.getKey().equals(renameTo)) rel = "index.html";
            if (!rel.isEmpty()) out.put(rel, en.getValue());
        }
        return new WebBundle(out);
    }

    private static int depth(String p) {
        int d = 0;
        for (int i = 0; i < p.length(); i++) if (p.charAt(i) == '/') d++;
        return d;
    }

    /** The page's &lt;title&gt;, if it has one. */
    public String title() {
        byte[] html = files.get("index.html");
        if (html == null) return null;
        String s = new String(html, 0, Math.min(html.length, 64 * 1024), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(s);
        if (!m.find()) return null;
        String t = m.group(1).replaceAll("\\s+", " ").trim()
                .replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">");
        return t.isEmpty() ? null : t;
    }

    public long totalBytes() {
        long n = 0;
        for (byte[] b : files.values()) n += b.length;
        return n;
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }
}
