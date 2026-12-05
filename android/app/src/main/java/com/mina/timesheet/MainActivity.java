package com.mina.timesheet;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import com.google.android.gms.tasks.CancellationTokenSource;

public class MainActivity extends Activity {
    private static final int PICK = 1;
    private static final int AUTH = 2;
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private volatile String pendingAction = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.addJavascriptInterface(new M3Update(this, web, "timesheet"), "M3U");
        web.addJavascriptInterface(new M3Feedback(this, web), "M3");
        web.addJavascriptInterface(new MKNative(this, web), "MKN");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                try {
                    startActivityForResult(Intent.createChooser(i, "Choose file"), PICK);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        if (DriveSync.prefs(this).getBoolean("on", false)) DriveSync.schedule(this);
        GeoFence.register(this); // put the work-gate watch back if location was switched off and on
        ActionReceiver.live = new java.lang.ref.WeakReference<>(this);

        if (state != null) web.restoreState(state);
        else web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == AUTH) {
            try {
                AuthorizationResult r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
                afterToken(r.getAccessToken());
            } catch (Exception e) {
                fail(e);
            }
            return;
        }
        if (req != PICK || fileCallback == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                out = new Uri[n];
                for (int k = 0; k < n; k++) out[k] = data.getClipData().getItemAt(k).getUri();
            } else if (data.getData() != null) {
                out = new Uri[]{ data.getData() };
            }
        }
        fileCallback.onReceiveValue(out);
        fileCallback = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        // 1) let the page close its top popup / menu, 2) go back in the page history,
        // 3) go to the first tab, 4) only then send the app to the background (never kill it).
        web.evaluateJavascript("(function(){try{return !!(window.MK&&MK.back())}catch(e){return false}})()", v -> {
            if ("true".equals(v)) return;
            if (web.canGoBack()) { web.goBack(); return; }
            web.evaluateJavascript("(function(){try{return !!(window.MK&&MK.home())}catch(e){return false}})()", h -> {
                if (!"true".equals(h)) moveTaskToBack(true);
            });
        });
    }

    /* ---------- Work gate location ---------- */

    private static final int LOC = 78;
    private static final int LOC_BG = 79;
    private volatile boolean wantHere = false;

    private void geoSend(JSONObject o) {
        final String code = "window.onGeo&&window.onGeo(" + o.toString() + ")";
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private JSONObject geoStatus() {
        JSONObject o = new JSONObject();
        try {
            boolean svc = true;
            android.location.LocationManager lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm != null && Build.VERSION.SDK_INT >= 28) svc = lm.isLocationEnabled();
            o.put("type", "status").put("fine", GeoFence.hasFine(this)).put("bg", GeoFence.hasBackground(this))
                    .put("svc", svc).put("needsSettings", Build.VERSION.SDK_INT >= 30);
        } catch (Exception ignored) { }
        return o;
    }

    @SuppressWarnings("MissingPermission")
    private void fetchHere() {
        wantHere = false;
        try {
            CancellationTokenSource cts = new CancellationTokenSource();
            LocationServices.getFusedLocationProviderClient(this)
                    .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.getToken())
                    .addOnSuccessListener(loc -> {
                        try {
                            if (loc == null) {
                                geoSend(new JSONObject().put("type", "error").put("message", "Could not find your location. Turn on Location and try again outdoors."));
                            } else {
                                geoSend(new JSONObject().put("type", "here").put("lat", loc.getLatitude()).put("lng", loc.getLongitude()).put("acc", Math.round(loc.getAccuracy())));
                            }
                        } catch (Exception ignored) { }
                    })
                    .addOnFailureListener(e -> {
                        try { geoSend(new JSONObject().put("type", "error").put("message", "Could not find your location. Turn on Location and try again.")); } catch (Exception ignored) { }
                    });
        } catch (Exception e) {
            try { geoSend(new JSONObject().put("type", "error").put("message", "Location is not available on this phone.")); } catch (Exception ignored) { }
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != LOC && req != LOC_BG) return;
        GeoFence.register(this);
        geoSend(geoStatus());
        if (req == LOC && wantHere) {
            if (GeoFence.hasFine(this)) fetchHere();
            else {
                wantHere = false;
                try { geoSend(new JSONObject().put("type", "error").put("message", "Location permission was not given.")); } catch (Exception ignored) { }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // coming back from the phone's settings after allowing "All the time"
        if (web != null) {
            GeoFence.register(this);
            geoSend(geoStatus());
            pokeActions();
        }
    }

    private WebView printView; // kept until printing has finished

    /** Opens the Android print screen for a page, where "Save as PDF" makes the file. */
    private void printPage(String title, String html) {
        runOnUiThread(() -> {
            final WebView pv = new WebView(this);
            printView = pv;
            pv.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView v, String url) {
                    try {
                        android.print.PrintManager pm = (android.print.PrintManager) getSystemService(PRINT_SERVICE);
                        String job = title.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
                        if (job.isEmpty()) job = "Time Sheet report";
                        android.print.PrintAttributes attrs = new android.print.PrintAttributes.Builder()
                                .setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4).build();
                        pm.print(job, v.createPrintDocumentAdapter(job), attrs);
                    } catch (Exception ignored) { }
                }
            });
            pv.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        });
    }

    /** Asks the page to pick up clock actions pressed on a notification or the widget. */
    void pokeActions() {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript("window.onNativeActions&&window.onNativeActions()", null); });
    }

    /* ---------- Google Drive ---------- */

    private void send(JSONObject o) {
        final String code = "window.onDrive&&window.onDrive(" + o.toString() + ")";
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            SharedPreferences p = DriveSync.prefs(this);
            o.put("type", "status").put("on", p.getBoolean("on", false)).put("email", p.getString("email", ""))
                    .put("last", p.getLong("last", 0)).put("error", p.getString("error", ""));
        } catch (Exception ignored) { }
        return o;
    }

    private void startAuth(String action) {
        pendingAction = action;
        runOnUiThread(() -> Identity.getAuthorizationClient(this).authorize(DriveSync.request())
                .addOnSuccessListener(r -> {
                    if (r.hasResolution()) {
                        try {
                            startIntentSenderForResult(r.getPendingIntent().getIntentSender(), AUTH, null, 0, 0, 0);
                        } catch (Exception e) {
                            fail(e);
                        }
                    } else {
                        afterToken(r.getAccessToken());
                    }
                })
                .addOnFailureListener(this::fail));
    }

    private void afterToken(String token) {
        final String action = pendingAction;
        new Thread(() -> {
            try {
                if (token == null) throw new Exception("Google did not return access.");
                if ("connect".equals(action)) {
                    String email = DriveSync.email(token);
                    DriveSync.prefs(this).edit().putBoolean("on", true).putString("email", email).putString("error", "").apply();
                    DriveSync.schedule(this);
                    if (DriveSync.snapshot(this).exists()) DriveSync.upload(this, token);
                    send(status().put("justConnected", true));
                } else if ("backup".equals(action)) {
                    DriveSync.upload(this, token);
                    send(status().put("message", "Backed up to Google Drive."));
                } else if ("restore".equals(action)) {
                    String data = DriveSync.latest(token);
                    send(new JSONObject().put("type", "restore").put("data", data));
                }
            } catch (Exception e) {
                fail(e);
            }
        }).start();
    }

    private void fail(Exception e) {
        String msg;
        if (e instanceof ApiException) {
            int code = ((ApiException) e).getStatusCode();
            if (code == 10) msg = "Google sign-in isn't set up for this app yet. Finish the Google Cloud steps, then try again.";
            else if (code == 16 || code == 12501) msg = "Sign-in was cancelled.";
            else if (code == 7) msg = "No internet connection.";
            else msg = "Google error " + code + ". Please try again.";
        } else {
            msg = e.getMessage() == null ? "Something went wrong." : e.getMessage();
        }
        DriveSync.prefs(this).edit().putString("error", msg).apply();
        try { send(new JSONObject().put("type", "error").put("message", msg)); } catch (Exception ignored) { }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (web != null) web.evaluateJavascript("window.onDeviceTheme&&window.onDeviceTheme()", null);
    }

    /** Functions the page can call as Android.xxx(). */
    private class Bridge {
        /** Paints the navigation bar like the bottom of the page (a bottom sheet, the page, a dim popup). */
        @JavascriptInterface
        public void setNav(final String color, final boolean darkIcons) {
            runOnUiThread(() -> {
                try {
                    android.view.Window w = getWindow();
                    w.setNavigationBarColor(android.graphics.Color.parseColor(color));
                    if (Build.VERSION.SDK_INT >= 26) {
                        android.view.View d = w.getDecorView();
                        int f = d.getSystemUiVisibility();
                        f = darkIcons ? (f | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) : (f & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                        d.setSystemUiVisibility(f);
                    }
                } catch (Exception ignored) {}
            });
        }

        /** Paints the phone's status and navigation bars like the page and picks light or dark icons. */
        @JavascriptInterface
        public void setBars(final String color, final boolean darkIcons) {
            runOnUiThread(() -> {
                try {
                    android.view.Window w = getWindow();
                    int c = android.graphics.Color.parseColor(color);
                    w.setStatusBarColor(c);
                    w.setNavigationBarColor(c);
                    if (Build.VERSION.SDK_INT >= 23) {
                        android.view.View d = w.getDecorView();
                        int f = d.getSystemUiVisibility();
                        f = darkIcons ? (f | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) : (f & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
                        if (Build.VERSION.SDK_INT >= 26) {
                            f = darkIcons ? (f | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) : (f & ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                        }
                        d.setSystemUiVisibility(f);
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public boolean isDark() {
            int m = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return m == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        }

        @JavascriptInterface
        public String saveFile(String name, String text) {
            try {
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(bytes); }
                    return "Downloads";
                } else {
                    File f = new File(getExternalFilesDir(null), name);
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(bytes); }
                    return f.getParent();
                }
            } catch (Exception e) {
                return "";
            }
        }

        /* Uber invoices (PDF) attached to a day: kept in the app's private storage */
        private File invFile(String id) {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) return null;
            File d = new File(getFilesDir(), "invoices");
            d.mkdirs();
            return new File(d, id);
        }

        private byte[] invBytes(String id) {
            File f = invFile(id);
            if (f == null || !f.exists()) return null;
            try {
                byte[] b = new byte[(int) f.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                }
                return b;
            } catch (Exception e) {
                return null;
            }
        }

        @JavascriptInterface
        public boolean invPut(String id, String b64) {
            File f = invFile(id);
            if (f == null) return false;
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(android.util.Base64.decode(b64, android.util.Base64.DEFAULT));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String invGet(String id) {
            byte[] b = invBytes(id);
            return b == null ? "" : android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
        }

        @JavascriptInterface
        public void invDel(String id) {
            File f = invFile(id);
            if (f != null) f.delete();
        }

        @JavascriptInterface
        public String invList() {
            org.json.JSONArray a = new org.json.JSONArray();
            File[] fs = new File(getFilesDir(), "invoices").listFiles();
            if (fs != null) for (File f : fs) a.put(f.getName());
            return a.toString();
        }

        /** Copies an invoice PDF to the phone's Downloads folder. Returns where it went, or "" on failure. */
        @JavascriptInterface
        public String invSave(String id, String name) {
            byte[] b = invBytes(id);
            if (b == null) return "";
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(b); }
                    return "Downloads";
                } else {
                    File f = new File(getExternalFilesDir(null), name);
                    try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); }
                    return f.getParent();
                }
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void storeBackup(String json) {
            try { DriveSync.saveSnapshot(MainActivity.this, json); } catch (Exception ignored) { }
        }

        /** Replaces the list of upcoming reminders/alarms: JSON array of {t, id, k, title, text}. */
        @JavascriptInterface
        public void setPlan(String json) {
            try { Reminders.setPlan(MainActivity.this, json); } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public String notifStatus() {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return "denied";
            }
            return "granted";
        }

        @JavascriptInterface
        public void askNotifications() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
                }
            });
        }

        /** Downloads a web page as text (for the holiday calendar) and hands it to window.onNetText(id, ok, text). */
        @JavascriptInterface
        public void fetchText(final String id, final String url) {
            new Thread(() -> {
                String out = "";
                boolean ok = false;
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(25000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) TimeSheet");
                    int code = c.getResponseCode();
                    if (code >= 200 && code < 300) {
                        try (InputStream in = c.getInputStream(); ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                            out = new String(bo.toByteArray(), StandardCharsets.UTF_8);
                            ok = true;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
                final String js = "window.onNetText&&window.onNetText(" + JSONObject.quote(id) + "," + ok + "," + JSONObject.quote(out) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        }

        /** Gate settings and the next days' clock state: {on, lat, lng, r, days:{date:{i,o,p}}}. */
        @JavascriptInterface
        public void setGeo(String json) {
            try { GeoFence.set(MainActivity.this, json); } catch (Exception ignored) { }
        }

        /** Clock actions pressed outside the app, oldest first: [{k:'in'|'out'|'step'|'back', t}]. */
        @JavascriptInterface
        public String takeActions() { return ActionReceiver.take(MainActivity.this); }

        @JavascriptInterface
        public void printHtml(String title, String html) { printPage(title, html); }

        @JavascriptInterface
        public String gateLog() { return GeoFence.gateLog(MainActivity.this); }

        @JavascriptInterface
        public String geoStatus() { return MainActivity.this.geoStatus().toString(); }

        /** Finds where the phone is now and hands it to window.onGeo({type:'here', lat, lng, acc}). */
        @JavascriptInterface
        public void geoHere() {
            runOnUiThread(() -> {
                wantHere = true;
                if (GeoFence.hasFine(MainActivity.this)) fetchHere();
                else requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION}, LOC);
            });
        }

        /** Asks for location "All the time", which the system needs to notice arriving and leaving while the app is closed. */
        @JavascriptInterface
        public void geoAskBackground() {
            runOnUiThread(() -> {
                if (!GeoFence.hasFine(MainActivity.this)) {
                    requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION}, LOC);
                } else if (Build.VERSION.SDK_INT >= 29 && !GeoFence.hasBackground(MainActivity.this)) {
                    // Android 11+ opens the app's location page, where you choose "Allow all the time"
                    requestPermissions(new String[]{android.Manifest.permission.ACCESS_BACKGROUND_LOCATION}, LOC_BG);
                }
            });
        }

        @JavascriptInterface
        public void setFullReminders(boolean on) { Reminders.setFull(MainActivity.this, on); }

        @JavascriptInterface
        public boolean fullRemindersAllowed() { return Reminders.fullAllowed(MainActivity.this); }

        @JavascriptInterface
        public void openFullScreenSettings() {
            runOnUiThread(() -> {
                try {
                    Intent i = Build.VERSION.SDK_INT >= 34
                            ? new Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", getPackageName(), null))
                            : new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
                    startActivity(i);
                } catch (Exception e) {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))); } catch (Exception ignored) { }
                }
            });
        }

        @JavascriptInterface
        public void geoOpenSettings() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
                    startActivity(i);
                } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public String driveStatus() { return status().toString(); }

        @JavascriptInterface
        public void driveConnect() { startAuth("connect"); }

        @JavascriptInterface
        public void driveBackupNow() { startAuth("backup"); }

        @JavascriptInterface
        public void driveRestore() { startAuth("restore"); }

        @JavascriptInterface
        public void driveDisconnect() {
            DriveSync.unschedule(MainActivity.this);
            DriveSync.prefs(MainActivity.this).edit().clear().apply();
            send(status());
        }
    }
}
