package uk.co.bedroomcode.shell;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The template every Wrapsmith app is made from: a full-screen WebView that serves
 * assets/www/ from a local https origin, so localStorage, fetch() and ES modules work
 * just like they do on a real website.
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final String BASE = "https://" + HOST + "/";
    private static final int REQ_FILE = 1;
    private static final int REQ_PERMS = 2;

    private WebView web;
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> fileCallback;
    private PermissionRequest pendingPermission;
    private boolean fullscreen;
    private final Map<String, OutputStream> saveStreams = new HashMap<>();
    private final Map<String, Uri> saveUris = new HashMap<>();
    private final Map<String, String> saveNames = new HashMap<>();

    /**
     * Lets wrapped pages save files (Android has no download support in a WebView).
     * Injected after every page load: <a download> links to blob: or data: URLs, and
     * a.click() on them, are sent here and saved to Movies, Pictures, Music or Download.
     */
    private static final String DOWNLOAD_HOOK = "(function(){if(window.__wsHook||!window.Wrapsmith)return;window.__wsHook=1;"
            + "async function save(h,n){try{const b=await(await fetch(h)).blob();const id=Wrapsmith.begin(n||'download',b.type||'application/octet-stream');"
            + "if(!id){Wrapsmith.toast('Could not save '+n);return}const u8=new Uint8Array(await b.arrayBuffer()),CH=393216;"
            + "for(let o=0;o<u8.length;o+=CH){const sub=u8.subarray(o,o+CH);let s='';for(let i=0;i<sub.length;i+=8192)s+=String.fromCharCode.apply(null,sub.subarray(i,i+8192));"
            + "if(!Wrapsmith.chunk(id,btoa(s))){Wrapsmith.abort(id);Wrapsmith.toast('Could not save '+n);return}}Wrapsmith.finish(id)}catch(e){Wrapsmith.toast('Could not save '+n)}}"
            + "const isF=a=>a&&a.hasAttribute&&a.hasAttribute('download')&&/^(blob|data):/.test(a.href||'');"
            + "document.addEventListener('click',e=>{const a=e.target&&e.target.closest?e.target.closest('a[download]'):null;if(isF(a)){e.preventDefault();save(a.href,a.getAttribute('download'))}},true);"
            + "const oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){if(isF(this)){save(this.href,this.getAttribute('download'));return}return oc.call(this)};})();";

    /** window.Wrapsmith in the page. Calls arrive on a background thread. */
    public class Bridge {
        @JavascriptInterface
        public String begin(String name, String mime) {
            if (Build.VERSION.SDK_INT < 29) return "";
            try {
                if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
                String safe = name == null ? "download" : name.replaceAll("[\\/:*?\"<>|]", "_");
                if (safe.isEmpty()) safe = "download";
                String dir;
                Uri coll;
                if (mime.startsWith("video/")) {
                    dir = Environment.DIRECTORY_MOVIES;
                    coll = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                } else if (mime.startsWith("image/")) {
                    dir = Environment.DIRECTORY_PICTURES;
                    coll = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                } else if (mime.startsWith("audio/")) {
                    dir = Environment.DIRECTORY_MUSIC;
                    coll = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                } else {
                    dir = Environment.DIRECTORY_DOWNLOADS;
                    coll = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                }
                String folder = dir + "/" + appFolder();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri u = getContentResolver().insert(coll, v);
                if (u == null) return "";
                OutputStream o = getContentResolver().openOutputStream(u);
                if (o == null) return "";
                String id = Long.toString(System.nanoTime());
                synchronized (saveStreams) {
                    saveStreams.put(id, o);
                    saveUris.put(id, u);
                    saveNames.put(id, folder + "/" + safe);
                }
                return id;
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean chunk(String id, String base64) {
            OutputStream o;
            synchronized (saveStreams) { o = saveStreams.get(id); }
            if (o == null) return false;
            try {
                o.write(Base64.decode(base64, Base64.DEFAULT));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String finish(String id) {
            OutputStream o;
            Uri u;
            String where;
            synchronized (saveStreams) {
                o = saveStreams.remove(id);
                u = saveUris.remove(id);
                where = saveNames.remove(id);
            }
            if (o == null || u == null) return "";
            try {
                o.close();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(u, v, null, null);
                toast("Saved to " + where);
                return u.toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void abort(String id) {
            OutputStream o;
            Uri u;
            synchronized (saveStreams) {
                o = saveStreams.remove(id);
                u = saveUris.remove(id);
                saveNames.remove(id);
            }
            try { if (o != null) o.close(); } catch (Exception ignored) { }
            try { if (u != null) getContentResolver().delete(u, null, null); } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void share(String uri, String mime, String title) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(mime == null || mime.isEmpty() ? "*/*" : mime);
                    i.putExtra(Intent.EXTRA_STREAM, Uri.parse(uri));
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, title == null ? "Share" : title));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Couldn't open sharing", Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface
        public void toast(String msg) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show());
        }

        @JavascriptInterface
        public int version() {
            return 1;
        }
    }

    private String appFolder() {
        String label;
        try {
            label = getApplicationInfo().loadLabel(getPackageManager()).toString();
        } catch (Exception e) {
            label = "Wrapsmith";
        }
        label = label.replaceAll("[\\/:*?\"<>|]", "").trim();
        return label.isEmpty() ? "Wrapsmith" : label;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        JSONObject cfg = readConfig();
        fullscreen = cfg.optBoolean("fullscreen", false);
        if (cfg.optBoolean("keepScreenOn", false)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        String orientation = cfg.optString("orientation", "auto");
        if ("portrait".equals(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else if ("landscape".equals(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }

        WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                return serveAsset(u.getPath());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(DOWNLOAD_HOOK, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (HOST.equals(u.getHost())) return false;
                // Links to other sites open in the browser.
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (ActivityNotFoundException ignored) {
                }
                return true;
            }
        });

        web.addJavascriptInterface(new Bridge(), "Wrapsmith");
        // Ordinary web downloads (http/https links) open in the browser.
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            if (url != null && url.startsWith("http")) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (ActivityNotFoundException ignored) {
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> handlePermission(request));
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                // Fullscreen video / element.requestFullscreen()
                customView = view;
                customViewCallback = callback;
                root.addView(view, new FrameLayout.LayoutParams(-1, -1));
                applySystemBars(true);
            }

            @Override
            public void onHideCustomView() {
                if (customView != null) root.removeView(customView);
                customView = null;
                if (customViewCallback != null) customViewCallback.onCustomViewHidden();
                customViewCallback = null;
                applySystemBars(fullscreen);
            }
        });

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        applySystemBars(fullscreen);

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(BASE + "index.html");
        }
    }

    private JSONObject readConfig() {
        try (InputStream in = getAssets().open("wrapsmith.json")) {
            return new JSONObject(new String(readAll(in), "UTF-8"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private WebResourceResponse serveAsset(String path) {
        if (path == null || path.isEmpty() || path.equals("/")) path = "/index.html";
        if (path.endsWith("/")) path += "index.html";
        String asset = "www" + path;
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "no-cache");
        try {
            InputStream in = getAssets().open(asset);
            String mime = mimeFor(path);
            String enc = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")
                    || mime.contains("xml") ? "utf-8" : null;
            return new WebResourceResponse(mime, enc, 200, "OK", headers, in);
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers,
                    new ByteArrayInputStream(new byte[0]));
        }
    }

    private static final Map<String, String> MIME = new HashMap<>();
    static {
        String[] m = {
                "html", "text/html", "htm", "text/html", "js", "text/javascript", "mjs", "text/javascript",
                "css", "text/css", "json", "application/json", "txt", "text/plain", "xml", "application/xml",
                "svg", "image/svg+xml", "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
                "gif", "image/gif", "webp", "image/webp", "ico", "image/x-icon", "bmp", "image/bmp",
                "mp3", "audio/mpeg", "ogg", "audio/ogg", "wav", "audio/wav", "m4a", "audio/mp4",
                "mp4", "video/mp4", "webm", "video/webm", "woff", "font/woff", "woff2", "font/woff2",
                "ttf", "font/ttf", "otf", "font/otf", "wasm", "application/wasm", "glb", "model/gltf-binary",
                "gltf", "model/gltf+json", "bin", "application/octet-stream", "csv", "text/csv",
                "webmanifest", "application/manifest+json"
        };
        for (int i = 0; i < m.length; i += 2) MIME.put(m[i], m[i + 1]);
    }

    private static String mimeFor(String path) {
        int dot = path.lastIndexOf('.');
        String ext = dot >= 0 ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        String mime = MIME.get(ext);
        return mime != null ? mime : "application/octet-stream";
    }

    private void handlePermission(PermissionRequest request) {
        List<String> needed = new ArrayList<>();
        for (String r : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) needed.add(Manifest.permission.CAMERA);
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) needed.add(Manifest.permission.RECORD_AUDIO);
        }
        List<String> missing = new ArrayList<>();
        for (String p : needed) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (missing.isEmpty()) {
            request.grant(request.getResources());
        } else {
            if (pendingPermission != null) pendingPermission.deny();
            pendingPermission = request;
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_PERMS || pendingPermission == null) return;
        boolean ok = results.length > 0;
        for (int r : results) ok &= r == PackageManager.PERMISSION_GRANTED;
        if (ok) pendingPermission.grant(pendingPermission.getResources());
        else pendingPermission.deny();
        pendingPermission = null;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars(boolean hide) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = hide
                    ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
            w.setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(!hide);
            WindowInsetsController c = w.getInsetsController();
            if (c == null) return;
            if (hide) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } else {
            int flags = hide
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    : View.SYSTEM_UI_FLAG_VISIBLE;
            w.getDecorView().setSystemUiVisibility(flags);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && (fullscreen || customView != null)) applySystemBars(true);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (customView != null) {
            if (customViewCallback != null) customViewCallback.onCustomViewHidden();
            return;
        }
        if (web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }
}
