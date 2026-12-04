package net.hexapower.reps;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

/** Hexa Power app: the reps web system in a WebView, plus native background location. */
public class MainActivity extends Activity {
    static final String HOME = "https://reps.hexa-power.net/";
    static final String HOST = "reps.hexa-power.net";
    private static final int REQ_FINE = 11, REQ_BG = 12, REQ_NOTIF = 13;

    private WebView web;
    private GeolocationPermissions.Callback geoCb;
    private String geoOrigin;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        TrackService.ensureChannels(this);
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT); // splash logo shows until the page paints
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString() + " HexaPowerApp/" + BuildConfigLite.version(this));
        web.addJavascriptInterface(new Bridge(), "HexaApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    v.loadDataWithBaseURL(null, "<html dir='rtl'><body style='background:#141416;color:#eee;font-family:sans-serif;text-align:center;padding-top:40vh'>"
                            + "<h3>لا يوجد اتصال بالإنترنت</h3><button style='padding:12px 24px;font-size:16px;background:#e11d2e;color:#fff;border:0;border-radius:10px' "
                            + "onclick=\"location.href='" + HOME + "'\">إعادة المحاولة</button></body></html>", "text/html", "utf-8", null);
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (hasFine()) { cb.invoke(origin, true, false); return; }
                geoCb = cb; geoOrigin = origin;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_FINE);
            }
        });
        web.loadUrl(urlFor(getIntent()));
    }

    private String urlFor(Intent i) {
        String path = i != null ? i.getStringExtra("path") : null;
        return path != null && path.startsWith("/") ? HOME + path.substring(1) : HOME;
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i != null && i.getStringExtra("path") != null) web.loadUrl(urlFor(i));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (TrackService.enabled(this)) TrackService.start(this);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    boolean hasFine() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    boolean hasBackground() {
        return Build.VERSION.SDK_INT < 29 || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    boolean batteryFree() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /** Walk the rep through the permissions one at a time, then start the service. */
    void permissionStep() {
        if (!hasFine()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_FINE);
            return;
        }
        TrackService.start(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs().getBoolean("askedNotif", false)) {
            prefs().edit().putBoolean("askedNotif", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            return;
        }
        if (!hasBackground()) {
            new AlertDialog.Builder(this)
                    .setTitle("السماح بالموقع طوال الوقت")
                    .setMessage("حتى يعمل التطبيق والجوال مقفول: في الشاشة التالية اختر «السماح طوال الوقت» (Allow all the time).")
                    .setCancelable(false)
                    .setPositiveButton("متابعة", (d, w) -> {
                        if (Build.VERSION.SDK_INT == 29)
                            requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, REQ_BG);
                        else openAppSettings();
                    }).show();
            return;
        }
        if (!batteryFree() && !prefs().getBoolean("askedBattery", false)) {
            prefs().edit().putBoolean("askedBattery", true).apply();
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) { openAppSettings(); }
        }
    }

    void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) { }
    }

    SharedPreferences prefs() { return getSharedPreferences(TrackService.PREFS, MODE_PRIVATE); }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_FINE && geoCb != null) {
            geoCb.invoke(geoOrigin, hasFine(), false);
            geoCb = null;
        }
        if (TrackService.enabled(this)) web.postDelayed(this::permissionStep, 400);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (TrackService.enabled(this) && hasFine() && hasBackground() && !batteryFree() && !prefs().getBoolean("askedBattery", false))
            web.postDelayed(this::permissionStep, 400);
    }

    /** window.HexaApp in the page. */
    class Bridge {
        @JavascriptInterface
        public void startTracking(String cfg) {
            try {
                JSONObject j = new JSONObject(cfg);
                prefs().edit()
                        .putBoolean("on", true)
                        .putString("token", j.optString("token"))
                        .putString("url", j.optString("url"))
                        .putString("start", j.optString("start", "08:00"))
                        .putString("end", j.optString("end", "22:00"))
                        .putString("remind", j.optString("remind", ""))
                        .putString("days", j.optString("days", "0,1,2,3,4,6"))
                        .apply();
            } catch (Exception e) { return; }
            runOnUiThread(MainActivity.this::permissionStep);
        }

        @JavascriptInterface
        public void stopTracking() {
            prefs().edit().putBoolean("on", false).remove("token").apply();
            runOnUiThread(() -> TrackService.stop(MainActivity.this));
        }

        @JavascriptInterface
        public String status() {
            try {
                return new JSONObject()
                        .put("tracking", TrackService.enabled(MainActivity.this))
                        .put("fine", hasFine()).put("background", hasBackground()).put("battery", batteryFree())
                        .put("version", BuildConfigLite.version(MainActivity.this)).toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public void fixPermissions() {
            prefs().edit().putBoolean("askedBattery", false).putBoolean("askedNotif", false).apply();
            runOnUiThread(MainActivity.this::permissionStep);
        }

        @JavascriptInterface
        public void notify(String title, String body, String path) {
            TrackService.alert(MainActivity.this, title, body, path, (int) (System.currentTimeMillis() % 100000));
        }
    }
}
