package net.hexapower.reps;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground service that reports the rep's location during work hours, even with the app closed. */
public class TrackService extends Service implements LocationListener {
    static final String PREFS = "hexa";
    static final String CH_TRACK = "track", CH_ALERT = "alerts";
    private static final int NOTIF_ID = 1;
    private static final long TICK_MS = 60_000L, SEND_MIN_MS = 45_000L, HEARTBEAT_MS = 5 * 60_000L;
    private static final TimeZone RIYADH = TimeZone.getTimeZone("Asia/Riyadh");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private LocationManager lm;
    private boolean listening = false;
    private Location last;
    private long lastSent = 0;
    private Location lastSentLoc;

    static boolean enabled(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        return p.getBoolean("on", false) && !p.getString("token", "").isEmpty();
    }

    static void start(Context c) {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        Intent i = new Intent(c, TrackService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) { }
    }

    static void stop(Context c) {
        c.stopService(new Intent(c, TrackService.class));
    }

    static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel t = new NotificationChannel(CH_TRACK, "تشغيل التطبيق", NotificationManager.IMPORTANCE_MIN);
        t.setShowBadge(false);
        nm.createNotificationChannel(t);
        NotificationChannel a = new NotificationChannel(CH_ALERT, "تنبيهات الزيارات", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(a);
    }

    static PendingIntent open(Context c, String path, int req) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (path != null) i.putExtra("path", path);
        return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @SuppressWarnings("deprecation")
    static Notification.Builder builder(Context c, String channel) {
        return Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, channel) : new Notification.Builder(c);
    }

    static void alert(Context c, String title, String body, String path, int id) {
        ensureChannels(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification n = builder(c, CH_ALERT)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(open(c, path, id))
                .build();
        try { nm.notify(id, n); } catch (Exception ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels(this);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = builder(this, CH_TRACK)
                .setSmallIcon(android.R.drawable.ic_dialog_map)
                .setContentTitle("هيكسا باور")
                .setContentText("التطبيق يعمل")
                .setOngoing(true)
                .setContentIntent(open(this, null, 0))
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(NOTIF_ID, n);
        } catch (Exception e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!enabled(this)) { stopSelf(); return START_NOT_STICKY; }
        handler.removeCallbacks(tick);
        handler.post(tick);
        return START_STICKY;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!enabled(TrackService.this)) { stopSelf(); return; }
            boolean on = inHours();
            if (on && !listening) listen(true);
            else if (!on && listening) listen(false);
            if (on && last != null && System.currentTimeMillis() - lastSent > HEARTBEAT_MS) send(last);
            remindCheck();
            handler.postDelayed(this, TICK_MS);
        }
    };

    private void listen(boolean on) {
        if (lm == null) return;
        try {
            if (on) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 30_000L, 20f, this, Looper.getMainLooper());
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 60_000L, 50f, this, Looper.getMainLooper());
                Location g = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (g != null && last == null) last = g;
                listening = true;
            } else {
                lm.removeUpdates(this);
                listening = false;
            }
        } catch (SecurityException ignored) {
        } catch (Exception ignored) { }
    }

    private int[] hm(String s, int def) {
        try {
            String[] a = s.split(":");
            return new int[]{Integer.parseInt(a[0].trim()), Integer.parseInt(a[1].trim().substring(0, 2))};
        } catch (Exception e) {
            return new int[]{def, 0};
        }
    }

    private int nowMin(Calendar c) { return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE); }

    private boolean inHours() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        int[] s = hm(p.getString("start", "08:00"), 8), e = hm(p.getString("end", "22:00"), 22);
        int m = nowMin(Calendar.getInstance(RIYADH));
        return m >= s[0] * 60 + s[1] && m <= e[0] * 60 + e[1];
    }

    private void remindCheck() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String r = p.getString("remind", "");
        if (r.isEmpty()) return;
        Calendar c = Calendar.getInstance(RIYADH);
        int dow = c.get(Calendar.DAY_OF_WEEK) - 1; // 0 = Sunday, like JavaScript
        if (!("," + p.getString("days", "0,1,2,3,4,6") + ",").contains("," + dow + ",")) return;
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(RIYADH);
        String today = f.format(c.getTime());
        if (today.equals(p.getString("remindedOn", ""))) return;
        int[] t = hm(r, 10);
        int m = nowMin(c), at = t[0] * 60 + t[1];
        if (m >= at && m < at + 60) {
            p.edit().putString("remindedOn", today).apply();
            alert(this, "📝 ضع خطة زياراتك لليوم", "افتح التطبيق وشوف توصيات النظام وحدد زيارات اليوم", "/?myplan=1", 900);
        }
    }

    @Override
    public void onLocationChanged(Location l) {
        if (l == null) return;
        if (last != null && LocationManager.NETWORK_PROVIDER.equals(l.getProvider()) && LocationManager.GPS_PROVIDER.equals(last.getProvider())
                && l.getTime() - last.getTime() < 120_000L) return; // keep the fresher GPS fix
        last = l;
        if (!inHours()) return;
        long now = System.currentTimeMillis();
        boolean moved = lastSentLoc == null || l.distanceTo(lastSentLoc) >= 50;
        if (now - lastSent >= SEND_MIN_MS && (moved || now - lastSent >= HEARTBEAT_MS)) send(l);
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    @Override public void onProviderEnabled(String provider) { if (listening) { listen(false); listen(true); } }
    @Override public void onProviderDisabled(String provider) { }

    private int battery() {
        try {
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return -1;
            int lvl = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            return lvl >= 0 && sc > 0 ? Math.round(lvl * 100f / sc) : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private void send(final Location l) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String token = p.getString("token", ""), base = p.getString("url", "");
        if (token.isEmpty() || base.isEmpty()) return;
        lastSent = System.currentTimeMillis();
        lastSentLoc = l;
        final int batt = battery();
        net.execute(() -> {
            HttpURLConnection c = null;
            try {
                StringBuilder u = new StringBuilder(base).append(base.contains("?") ? "&" : "?")
                        .append("id=").append(token)
                        .append("&lat=").append(l.getLatitude())
                        .append("&lon=").append(l.getLongitude())
                        .append("&timestamp=").append(l.getTime() / 1000);
                if (l.hasAccuracy()) u.append("&accuracy=").append(Math.round(l.getAccuracy()));
                if (l.hasSpeed()) u.append("&speed=").append(l.getSpeed() * 1.943844f); // knots, like Traccar
                if (l.hasBearing()) u.append("&bearing=").append(Math.round(l.getBearing()));
                if (batt >= 0) u.append("&batt=").append(batt);
                c = (HttpURLConnection) new URL(u.toString()).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(15000);
                int code = c.getResponseCode();
                if (code == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line);
                    }
                    JSONObject j = new JSONObject(sb.toString());
                    org.json.JSONArray al = j.optJSONArray("alerts");
                    if (al != null) for (int k = 0; k < al.length(); k++) {
                        JSONObject m = al.optJSONObject(k);
                        if (m == null) continue;
                        alert(this, m.optString("title"), m.optString("body"), m.optString("url", "/"), 2000 + (int) (m.optLong("id") % 100000));
                    }
                    JSONObject a = j.optJSONObject("arrived");
                    if (a != null) {
                        long plan = a.optLong("plan");
                        alert(this, "📍 وصلت إلى " + a.optString("name"), "اضغط لتأكيد الزيارة وكتابة التقرير", "/?plan=" + plan, (int) (plan % 100000) + 1000);
                    }
                } else {
                    lastSent = 0; // retry on the next fix
                }
            } catch (Exception e) {
                lastSent = 0;
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        listen(false);
        net.shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
