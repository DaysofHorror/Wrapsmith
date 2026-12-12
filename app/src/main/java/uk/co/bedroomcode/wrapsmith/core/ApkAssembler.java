package uk.co.bedroomcode.wrapsmith.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Turns the shell APK plus a web bundle into a new, unsigned APK. */
public final class ApkAssembler {

    public static final class Options {
        public String appName;
        public String packageName;
        public int versionCode;
        public String versionName;
        public boolean fullscreen;
        public boolean keepScreenOn;
        /** "auto", "portrait" or "landscape". */
        public String orientation = "auto";
    }

    /** Replaces launcher icon images. Receives the entry name and the original PNG. */
    public interface IconRenderer {
        byte[] render(String entryName, byte[] originalPng) throws IOException;
    }

    public interface Progress {
        void step(String message);
    }

    private ApkAssembler() {}

    public static void assemble(byte[] shellApk, WebBundle web, Options o, IconRenderer icons,
                                OutputStream out, Progress progress) throws IOException {
        if (!isValidPackage(o.packageName)) throw new IOException("Invalid package name: " + o.packageName);
        if (!web.files.containsKey("index.html")) throw new IOException("No index.html");

        try (ApkZipWriter zw = new ApkZipWriter(out);
             ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(shellApk))) {
            ZipEntry e;
            boolean sawManifest = false;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName();
                if (e.isDirectory() || name.isEmpty()) continue; // skip padding entries
                byte[] data = WebBundle.readAll(zin);
                boolean stored = e.getMethod() == ZipEntry.STORED;

                if (name.startsWith("META-INF/")) continue;               // old signature
                if (name.startsWith("assets/www/") || name.equals("assets/wrapsmith.json")) continue;

                if (name.equals("AndroidManifest.xml")) {
                    progress.step("Patching manifest");
                    data = AxmlPatcher.patch(data, o.packageName, o.appName, o.versionCode, o.versionName);
                    sawManifest = true;
                } else if (icons != null && name.startsWith("res/") && name.toLowerCase(Locale.ROOT).endsWith(".png")) {
                    data = icons.render(name, data);
                }
                // resources.arsc must stay uncompressed (and aligned) on Android 11+.
                zw.add(name, data, stored || name.equals("resources.arsc"));
            }
            if (!sawManifest) throw new IOException("Shell APK has no manifest");

            progress.step("Adding " + web.files.size() + " web file(s)");
            for (Map.Entry<String, byte[]> f : web.files.entrySet()) {
                String n = f.getKey().toLowerCase(Locale.ROOT);
                boolean store = n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp")
                        || n.endsWith(".mp3") || n.endsWith(".ogg") || n.endsWith(".mp4") || n.endsWith(".webm")
                        || n.endsWith(".woff2") || n.endsWith(".zip") || n.endsWith(".glb") || n.endsWith(".m4a");
                zw.add("assets/www/" + f.getKey(), f.getValue(), store);
            }
            zw.add("assets/wrapsmith.json", configJson(o).getBytes("UTF-8"), false);
        }
    }

    static String configJson(Options o) {
        return "{\"name\":" + q(o.appName)
                + ",\"fullscreen\":" + o.fullscreen
                + ",\"keepScreenOn\":" + o.keepScreenOn
                + ",\"orientation\":" + q(o.orientation == null ? "auto" : o.orientation)
                + "}";
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    public static boolean isValidPackage(String p) {
        return p != null && p.length() <= 200 && p.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    }

    /** "Frog Quest!" -> "uk.co.bedroomcode.app.frogquest" */
    public static String packageFor(String appName) {
        String slug = appName == null ? "" : appName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (slug.isEmpty()) slug = "untitled";
        if (!Character.isLetter(slug.charAt(0))) slug = "a" + slug;
        if (slug.length() > 40) slug = slug.substring(0, 40);
        return "uk.co.bedroomcode.app." + slug;
    }
}
