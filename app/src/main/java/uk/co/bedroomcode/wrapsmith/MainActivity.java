package uk.co.bedroomcode.wrapsmith;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.android.apksig.ApkSigner;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

import uk.co.bedroomcode.wrapsmith.core.ApkAssembler;
import uk.co.bedroomcode.wrapsmith.core.WebBundle;

public class MainActivity extends Activity {

    private static final String ACTION_INSTALL_STATUS = "uk.co.bedroomcode.wrapsmith.INSTALL_STATUS";
    private static final int REQ_SOURCE = 10;
    private static final int REQ_ICON = 11;
    private static final int REQ_SAVE_APK = 12;
    private static final int REQ_BACKUP_KEY = 13;
    private static final int REQ_RESTORE_KEY = 14;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private EditText editName, editPackage;
    private ImageView imgIcon;
    private Switch swFullscreen, swAwake;
    private RadioGroup grpOrientation;
    private Button btnBuild, btnOpen, btnSave;
    private TextView txtSource, txtLog, txtKey;

    private WebBundle bundle;
    private Bitmap customIcon;
    private boolean packageEdited;
    private boolean settingPackage;
    private boolean building;

    private File lastApk;
    private String lastPackage;
    private File pendingInstall;
    private String pendingPackage;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        editName = findViewById(R.id.editName);
        editPackage = findViewById(R.id.editPackage);
        imgIcon = findViewById(R.id.imgIcon);
        swFullscreen = findViewById(R.id.swFullscreen);
        swAwake = findViewById(R.id.swAwake);
        grpOrientation = findViewById(R.id.grpOrientation);
        btnBuild = findViewById(R.id.btnBuild);
        btnOpen = findViewById(R.id.btnOpen);
        btnSave = findViewById(R.id.btnSave);
        txtSource = findViewById(R.id.txtSource);
        txtLog = findViewById(R.id.txtLog);
        txtKey = findViewById(R.id.txtKey);
        imgIcon.setClipToOutline(true);

        findViewById(R.id.btnPick).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "text/html", "application/zip", "application/x-zip-compressed", "application/octet-stream"});
            startActivityForResult(i, REQ_SOURCE);
        });
        findViewById(R.id.btnIcon).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            startActivityForResult(i, REQ_ICON);
        });
        imgIcon.setOnClickListener(v -> findViewById(R.id.btnIcon).performClick());
        findViewById(R.id.btnIconReset).setOnClickListener(v -> {
            customIcon = null;
            refreshIcon();
        });
        btnBuild.setOnClickListener(v -> build());
        btnSave.setOnClickListener(v -> {
            if (lastApk == null) return;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/vnd.android.package-archive");
            i.putExtra(Intent.EXTRA_TITLE, lastApk.getName());
            startActivityForResult(i, REQ_SAVE_APK);
        });
        btnOpen.setOnClickListener(v -> openApp(lastPackage));
        findViewById(R.id.btnBackup).setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/x-pkcs12");
            i.putExtra(Intent.EXTRA_TITLE, "wrapsmith-signing-key.p12");
            startActivityForResult(i, REQ_BACKUP_KEY);
        });
        findViewById(R.id.btnRestore).setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Restore signing key?")
                .setMessage("This replaces Wrapsmith's current key with a backup. Apps built with the current key "
                        + "won't be updatable any more unless they were built with the backup.")
                .setPositiveButton("Choose backup", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, REQ_RESTORE_KEY);
                })
                .setNegativeButton("Cancel", null)
                .show());

        editName.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (!packageEdited) {
                    settingPackage = true;
                    editPackage.setText(ApkAssembler.packageFor(s.toString()));
                    settingPackage = false;
                }
                if (customIcon == null) refreshIcon();
            }
        });
        editPackage.addTextChangedListener(new SimpleWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (!settingPackage) packageEdited = true;
            }
        });

        IntentFilter f = new IntentFilter(ACTION_INSTALL_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(installReceiver, f);
        }

        refreshIcon();
        loadKeyInfo();
        if (savedInstanceState == null) handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingInstall != null && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingInstall;
            pendingInstall = null;
            install(apk, pendingPackage);
        }
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(installReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ input

    @SuppressWarnings("deprecation")
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class)
                    : (Uri) intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) {
                loadSource(u);
            } else {
                String text = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (text != null && text.toLowerCase(Locale.ROOT).contains("<html")) {
                    try {
                        setSource("shared.html", text.getBytes(StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        log("✗ " + e.getMessage());
                    }
                } else {
                    toast("That share didn't contain an HTML or zip file");
                }
            }
        } else if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            loadSource(intent.getData());
        }
        setIntent(new Intent(this, MainActivity.class));
    }

    private void loadSource(Uri uri) {
        txtSource.setText("Reading…");
        new Thread(() -> {
            try {
                String name = displayName(uri);
                byte[] data;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Couldn't open the file");
                    data = WebBundle.readAll(in);
                }
                ui.post(() -> {
                    try {
                        setSource(name, data);
                    } catch (IOException e) {
                        txtSource.setText("✗ " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                ui.post(() -> txtSource.setText("✗ " + e.getMessage()));
            }
        }).start();
    }

    private void setSource(String fileName, byte[] data) throws IOException {
        bundle = WebBundle.fromFile(fileName, data);
        txtSource.setText(fileName + "  ·  " + bundle.files.size() + " file" + (bundle.files.size() == 1 ? "" : "s")
                + "  ·  " + humanSize(bundle.totalBytes()));
        String title = bundle.title();
        if (title == null) {
            title = fileName.replaceAll("\\.(html?|zip)$", "").replace('_', ' ').replace('-', ' ').trim();
        }
        customIcon = null;
        packageEdited = false;
        editName.setText(title);
        restoreSaved(editPackage.getText().toString().trim());
        txtLog.setText("");
        btnOpen.setEnabled(false);
        btnSave.setEnabled(false);
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) return n;
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last != null ? last : "app.html";
    }

    // ------------------------------------------------------------------ remembered settings per app

    private SharedPreferences prefs() {
        return getSharedPreferences("apps", MODE_PRIVATE);
    }

    private File savedIconFile(String pkg) {
        File dir = new File(getFilesDir(), "icons");
        dir.mkdirs();
        return new File(dir, pkg + ".png");
    }

    private void restoreSaved(String pkg) {
        String json = prefs().getString(pkg, null);
        if (json == null) {
            swFullscreen.setChecked(false);
            swAwake.setChecked(false);
            grpOrientation.check(R.id.radAuto);
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            swFullscreen.setChecked(o.optBoolean("fullscreen"));
            swAwake.setChecked(o.optBoolean("keepScreenOn"));
            String or = o.optString("orientation", "auto");
            grpOrientation.check("portrait".equals(or) ? R.id.radPortrait
                    : "landscape".equals(or) ? R.id.radLandscape : R.id.radAuto);
            File icon = savedIconFile(pkg);
            if (icon.exists()) {
                customIcon = BitmapFactory.decodeFile(icon.getAbsolutePath());
                refreshIcon();
            }
            log("Built before on " + o.optString("built", "?") + " — building again updates it.");
        } catch (Exception ignored) {
        }
    }

    private void remember(ApkAssembler.Options o, Bitmap icon) {
        try {
            JSONObject j = new JSONObject();
            j.put("name", o.appName);
            j.put("fullscreen", o.fullscreen);
            j.put("keepScreenOn", o.keepScreenOn);
            j.put("orientation", o.orientation);
            j.put("built", o.versionName);
            prefs().edit().putString(o.packageName, j.toString()).apply();
            File f = savedIconFile(o.packageName);
            if (icon != null) {
                try (FileOutputStream out = new FileOutputStream(f)) {
                    icon.compress(Bitmap.CompressFormat.PNG, 100, out);
                }
            } else if (f.exists()) {
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ icon

    private void refreshIcon() {
        Bitmap layer = IconMaker.layer(customIcon, editName.getText().toString(), 216);
        imgIcon.setImageBitmap(IconMaker.preview(layer));
    }

    // ------------------------------------------------------------------ build

    private void build() {
        if (building) return;
        if (bundle == null) {
            toast("Choose an .html or .zip file first");
            return;
        }
        String name = editName.getText().toString().trim();
        String pkg = editPackage.getText().toString().trim();
        if (name.isEmpty()) {
            toast("Give the app a name");
            return;
        }
        if (!ApkAssembler.isValidPackage(pkg)) {
            toast("Package ID should look like uk.co.bedroomcode.app.mygame");
            return;
        }
        if (pkg.equals(getPackageName())) {
            toast("That's Wrapsmith's own package ID");
            return;
        }

        ApkAssembler.Options o = new ApkAssembler.Options();
        o.appName = name;
        o.packageName = pkg;
        o.versionCode = (int) (System.currentTimeMillis() / 60000L);
        o.versionName = new SimpleDateFormat("yyyy.MM.dd.HHmm", Locale.UK).format(new Date());
        o.fullscreen = swFullscreen.isChecked();
        o.keepScreenOn = swAwake.isChecked();
        int checked = grpOrientation.getCheckedRadioButtonId();
        o.orientation = checked == R.id.radPortrait ? "portrait" : checked == R.id.radLandscape ? "landscape" : "auto";

        final WebBundle web = bundle;
        final Bitmap icon = customIcon;
        building = true;
        btnBuild.setEnabled(false);
        btnOpen.setEnabled(false);
        btnSave.setEnabled(false);
        txtLog.setText("");
        log("Building " + name + "…");

        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                KeyManager.Keys keys = KeyManager.loadOrCreate(this);
                byte[] shell;
                try (InputStream in = getAssets().open("shell.apk")) {
                    shell = WebBundle.readAll(in);
                }
                File unsigned = new File(getCacheDir(), "unsigned.apk");
                ApkAssembler.IconRenderer renderer = (entry, orig) -> {
                    int size = IconMaker.pngSize(orig, 432);
                    if (entry.contains("ic_launcher_foreground")) return IconMaker.transparentPng(size);
                    return IconMaker.png(IconMaker.layer(icon, name, size));
                };
                try (OutputStream out = new FileOutputStream(unsigned)) {
                    ApkAssembler.assemble(shell, web, o, renderer, out, this::log);
                }

                log("Signing");
                File dir = new File(getFilesDir(), "builds");
                dir.mkdirs();
                String fileName = name.replaceAll("[^A-Za-z0-9 ._-]", "").trim().replace(' ', '-');
                if (fileName.isEmpty()) fileName = "app";
                File signed = new File(dir, fileName + ".apk");
                ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(
                        "wrapsmith", keys.key, Collections.singletonList(keys.cert)).build();
                new ApkSigner.Builder(Collections.singletonList(signer))
                        .setInputApk(unsigned)
                        .setOutputApk(signed)
                        .setMinSdkVersion(26)
                        .setV1SigningEnabled(false)
                        .setV2SigningEnabled(true)
                        .setV3SigningEnabled(true)
                        .setV4SigningEnabled(false)
                        .build()
                        .sign();
                unsigned.delete();

                remember(o, icon);
                long ms = System.currentTimeMillis() - t0;
                log("✓ Built " + signed.getName() + " (" + humanSize(signed.length()) + ") in "
                        + String.format(Locale.UK, "%.1fs", ms / 1000f));
                ui.post(() -> {
                    lastApk = signed;
                    lastPackage = pkg;
                    btnSave.setEnabled(true);
                    install(signed, pkg);
                });
            } catch (Throwable t) {
                log("✗ " + (t.getMessage() != null ? t.getMessage() : t.toString()));
            } finally {
                ui.post(() -> {
                    building = false;
                    btnBuild.setEnabled(true);
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ install

    private void install(File apk, String pkg) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            pendingInstall = apk;
            pendingPackage = pkg;
            log("Allow Wrapsmith to install apps, then come back — it'll carry on.");
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        log("Installing…");
        new Thread(() -> {
            try {
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(pkg);
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                }
                int id = pi.createSession(params);
                try (PackageInstaller.Session session = pi.openSession(id)) {
                    try (OutputStream out = session.openWrite("base.apk", 0, apk.length());
                         InputStream in = new FileInputStream(apk)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        session.fsync(out);
                    }
                    Intent status = new Intent(ACTION_INSTALL_STATUS).setPackage(getPackageName());
                    status.putExtra("pkg", pkg);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent pIntent = PendingIntent.getBroadcast(this, id, status, flags);
                    session.commit(pIntent.getIntentSender());
                }
            } catch (Exception e) {
                log("✗ Install failed: " + e.getMessage());
            }
        }).start();
    }

    private final BroadcastReceiver installReceiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String pkg = intent.getStringExtra("pkg");
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                        : (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(confirm);
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                log("✓ Installed. It's in your app drawer.");
                btnOpen.setEnabled(pkg != null);
                lastPackage = pkg;
            } else {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                    log("Install cancelled. Use “Save APK…” to install it later.");
                } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
                    log("✗ An app with this package ID is already installed but signed with a different key. "
                            + "Uninstall it first, or use a different package ID.");
                } else {
                    log("✗ Install failed" + (msg != null ? ": " + msg : ""));
                }
            }
        }
    };

    private void openApp(String pkg) {
        if (pkg == null) return;
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch != null) startActivity(launch);
        else toast("Couldn't open it — find it in your app drawer");
    }

    // ------------------------------------------------------------------ results

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        switch (requestCode) {
            case REQ_SOURCE:
                loadSource(uri);
                break;
            case REQ_ICON:
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    Bitmap b = BitmapFactory.decodeStream(in);
                    if (b == null) throw new IOException("Not an image");
                    customIcon = IconMaker.squareCrop(b);
                    refreshIcon();
                } catch (Exception e) {
                    toast("Couldn't read that image");
                }
                break;
            case REQ_SAVE_APK:
                copyTo(lastApk, uri, "APK saved");
                break;
            case REQ_BACKUP_KEY:
                new Thread(() -> {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new IOException("Couldn't write there");
                        out.write(KeyManager.export(this));
                        ui.post(() -> toast("Key backed up"));
                    } catch (Exception e) {
                        ui.post(() -> toast("Backup failed: " + e.getMessage()));
                    }
                }).start();
                break;
            case REQ_RESTORE_KEY:
                new Thread(() -> {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("Couldn't open the file");
                        KeyManager.importKey(this, WebBundle.readAll(in));
                        ui.post(() -> {
                            toast("Key restored");
                            loadKeyInfo();
                        });
                    } catch (Exception e) {
                        ui.post(() -> toast("That isn't a Wrapsmith key backup"));
                    }
                }).start();
                break;
            default:
                break;
        }
    }

    private void copyTo(File src, Uri dest, String doneMessage) {
        if (src == null) return;
        new Thread(() -> {
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = getContentResolver().openOutputStream(dest)) {
                if (out == null) throw new IOException("Couldn't write there");
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                ui.post(() -> toast(doneMessage));
            } catch (Exception e) {
                ui.post(() -> toast("Save failed: " + e.getMessage()));
            }
        }).start();
    }

    // ------------------------------------------------------------------ helpers

    private void loadKeyInfo() {
        txtKey.setText(KeyManager.exists(this) ? "Loading…" : "Creating your signing key…");
        new Thread(() -> {
            try {
                KeyManager.Keys k = KeyManager.loadOrCreate(this);
                String fp = k.fingerprint();
                ui.post(() -> txtKey.setText("Fingerprint  " + fp));
            } catch (Exception e) {
                ui.post(() -> txtKey.setText("✗ Key problem: " + e.getMessage()));
            }
        }).start();
    }

    private void log(String line) {
        ui.post(() -> {
            CharSequence cur = txtLog.getText();
            txtLog.setText(cur.length() == 0 ? line : cur + "\n" + line);
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private static String humanSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.UK, "%.0f KB", b / 1024f);
        return String.format(Locale.UK, "%.1f MB", b / 1048576f);
    }

    private abstract static class SimpleWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int count, int after) {
        }
    }
}
