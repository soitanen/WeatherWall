package com.weatherwall.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.provider.MediaStore;
import android.provider.Settings;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Настройки: выбор места (поиск города или GPS), ручное обновление погоды.
 */
public class SettingsActivity extends Activity {

    private static final String TAG = "WeatherWallUpdate";
    private static final int REQ_LOCATION = 10;
    private static final long GPS_TIMEOUT_MS = 45000;
    private static final String RELEASES_API =
            "https://api.github.com/repos/soitanen/WeatherWall/releases/latest";
    private static final String ACTION_INSTALL_RESULT =
            "com.weatherwall.app.INSTALL_RESULT";
    private static final String APK_NAME = "WeatherWall.apk";

    private EditText searchInput;
    private ListView resultsList;
    private TextView currentLocation;
    private final List<WeatherRepository.Place> places = new ArrayList<>();
    private final List<String> displays = new ArrayList<>();
    private ArrayAdapter<String> adapter;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String userAgent;

    private final BroadcastReceiver installResultReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Bundle extras = intent.getExtras();
            Log.e(TAG, "install result status=" + status + " msg=" + msg
                    + " extras=" + extras);

            // Android может потребовать подтверждения установки (неизвестный источник).
            // В этом случае в extras приходит Intent CONFIRM_INSTALL — его надо запустить.
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(confirm);
                    return;
                } catch (Exception e) {
                    Log.e(TAG, "cannot start confirm intent", e);
                }
            }

            if (status == PackageInstaller.STATUS_SUCCESS) {
                Toast.makeText(context, R.string.update_install_success,
                        Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(context,
                        getString(R.string.update_install_fail_fmt,
                                msg == null ? String.valueOf(status) : msg),
                        Toast.LENGTH_LONG).show();
            }
        }
    };

    private final AtomicBoolean gotFix = new AtomicBoolean(false);
    private LocationManager locationManager;
    private LocationListener locationListener;

    private final LocationListener gpsListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            if (gotFix.compareAndSet(false, true)) {
                stopGps();
                useFix(location);
            }
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }

        @Override
        public void onProviderEnabled(String provider) {
        }

        @Override
        public void onProviderDisabled(String provider) {
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        registerReceiver(installResultReceiver, new IntentFilter(ACTION_INSTALL_RESULT));

        userAgent = getString(R.string.met_user_agent);
        searchInput = findViewById(R.id.searchInput);
        resultsList = findViewById(R.id.resultsList);
        currentLocation = findViewById(R.id.currentLocation);
        Button btnSearch = findViewById(R.id.btnSearch);
        Button btnGps = findViewById(R.id.btnGps);
        Button btnMap = findViewById(R.id.btnMap);
        Button btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        Button btnRefreshNow = findViewById(R.id.btnRefreshNow);
        Button btnBack = findViewById(R.id.btnBack);

        adapter = new ArrayAdapter<>(this, R.layout.item_city, R.id.cityName, displays);
        resultsList.setAdapter(adapter);

        updateCurrentLocation();

        btnSearch.setOnClickListener(v -> doSearch());
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                doSearch();
                return true;
            }
            return false;
        });

        btnGps.setOnClickListener(v -> {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            } else {
                startGps();
            }
        });

        btnMap.setOnClickListener(v ->
                startActivity(new Intent(this, MapPickerActivity.class)));

        btnCheckUpdate.setOnClickListener(v -> checkUpdate());

        btnRefreshNow.setOnClickListener(v -> {
            Prefs.markForceRefresh(this);
            Toast.makeText(this, R.string.weather_refreshed, Toast.LENGTH_SHORT).show();
            finish();
        });

        btnBack.setOnClickListener(v -> finish());

        resultsList.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= places.size()) {
                return;
            }
            WeatherRepository.Place p = places.get(position);
            Prefs.setLocation(this, p.lat, p.lon, p.name);
            Prefs.markForceRefresh(this);
            Toast.makeText(this, String.format(getString(R.string.loc_selected), p.display),
                    Toast.LENGTH_SHORT).show();
            finish();
        });
    }

    private void updateCurrentLocation() {
        if (Prefs.hasLocation(this)) {
            double lat = Prefs.getLat(this), lon = Prefs.getLon(this);
            String name = Prefs.getName(this);
            if (name.isEmpty()) {
                name = String.format(java.util.Locale.US, "%.3f, %.3f", lat, lon);
            }
            currentLocation.setText(String.format(java.util.Locale.US, "%s — %.3f, %.3f",
                    name, lat, lon));
        } else {
            currentLocation.setText(R.string.choose_city_hint);
        }
    }

    private void doSearch() {
        final String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) {
            return;
        }
        runOnUiThread(() -> {
            places.clear();
            displays.clear();
            displays.add(getString(R.string.searching));
            adapter.notifyDataSetChanged();
        });
        executor.execute(() -> {
            final List<WeatherRepository.Place> found = WeatherRepository.geocode(q, userAgent);
            runOnUiThread(() -> {
                places.clear();
                places.addAll(found);
                displays.clear();
                if (places.isEmpty()) {
                    displays.add(getString(R.string.no_results));
                } else {
                    for (WeatherRepository.Place p : places) {
                        displays.add(p.display);
                    }
                }
                adapter.notifyDataSetChanged();
            });
        });
    }

    // ===================== обновление из GitHub Releases =====================

    private void checkUpdate() {
        Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                String body = HttpUtil.get(RELEASES_API, userAgent);
                org.json.JSONObject release = new org.json.JSONObject(body);
                String latest = normalizeVersion(release.optString("tag_name", ""));
                String current = currentVersion();
                if (compareVersions(latest, current) <= 0) {
                    runOnUiThread(() -> Toast.makeText(this,
                            R.string.update_latest, Toast.LENGTH_SHORT).show());
                    return;
                }
                String apkUrl = null;
                org.json.JSONArray assets = release.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        org.json.JSONObject a = assets.getJSONObject(i);
                        String name = a.optString("name", "");
                        if (name.toLowerCase(Locale.US).endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", null);
                            break;
                        }
                    }
                }
                if (apkUrl == null) {
                    runOnUiThread(() -> Toast.makeText(this,
                            R.string.update_no_apk, Toast.LENGTH_LONG).show());
                    return;
                }
                final String url = apkUrl, ver = latest;
                runOnUiThread(() -> showUpdateDialog(ver, url));
            } catch (Exception e) {
                final String msg = e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.update_download_fail, msg),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showUpdateDialog(String version, String url) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.update_dialog_title)
                .setMessage(String.format(getString(R.string.update_dialog_msg_fmt), version))
                .setPositiveButton(R.string.update_install, (d, w) -> downloadAndInstall(url))
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private void downloadAndInstall(String url) {
        Toast.makeText(this, R.string.update_downloading, Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                byte[] data = HttpUtil.getBytes(url, userAgent);
                if (data.length < 4 || data[0] != 'P' || data[1] != 'K'
                        || data.length > 50 * 1024 * 1024) {
                    runOnUiThread(() -> Toast.makeText(this,
                            R.string.update_bad_apk, Toast.LENGTH_LONG).show());
                    return;
                }
                // Кладём файл в обычные «Загрузки», чтобы его было видно в проводнике
                Uri apkUri = saveToDownloads(data);
                if (apkUri != null) {
                    runOnUiThread(() -> Toast.makeText(this,
                            R.string.update_saved_to_downloads, Toast.LENGTH_SHORT).show());
                }
                if (apkUri == null) {
                    File cache = new File(getCacheDir(), ApkFileProvider.FILE_NAME);
                    FileOutputStream fos = new FileOutputStream(cache);
                    fos.write(data);
                    fos.close();
                    apkUri = Uri.parse("content://" + ApkFileProvider.AUTHORITY
                            + "/" + ApkFileProvider.FILE_NAME);
                }
                final Uri uri = apkUri;
                runOnUiThread(() -> installApk(uri));
            } catch (Exception e) {
                final String msg = e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage();
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.update_download_fail, msg),
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    /** MediaStore.Downloads доступен с API 29 и не требует разрешений на файлы. */
    private Uri saveToDownloads(byte[] data) {
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, APK_NAME);
            values.put(MediaStore.Downloads.MIME_TYPE,
                    "application/vnd.android.package-archive");
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                return null;
            }
            OutputStream out = getContentResolver().openOutputStream(uri);
            if (out == null) {
                return null;
            }
            out.write(data);
            out.flush();
            out.close();
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            getContentResolver().update(uri, values, null, null);
            return uri;
        } catch (Exception e) {
            return null;
        }
    }

    /** Современная установка через PackageInstaller — не нужен старый ACTION_INSTALL_PACKAGE. */
    private void installApk(Uri apkUri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.update_need_permission, Toast.LENGTH_LONG).show();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            int sessionId = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(sessionId);

            InputStream in = getContentResolver().openInputStream(apkUri);
            if (in == null) {
                session.abandon();
                throw new java.io.IOException("Не удалось прочитать APK");
            }
            OutputStream out = session.openWrite(APK_NAME, 0, -1);
            byte[] buf = new byte[16384];
            int n;
            long copied = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                copied += n;
            }
            Log.d(TAG, "staged " + copied + " bytes from " + apkUri);
            in.close();
            out.flush();
            session.fsync(out);
            out.close();

            Intent result = new Intent(ACTION_INSTALL_RESULT).setPackage(getPackageName());
            // PackageInstaller заполняет extras через fillIn — PendingIntent обязан быть mutable
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, result, flags);
            session.commit(pi.getIntentSender());
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.update_download_fail,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                    Toast.LENGTH_LONG).show();
        }
    }

    private String currentVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "0" : v;
        } catch (Exception e) {
            return "0";
        }
    }

    /** "v1.8" -> "1.8". */
    private static String normalizeVersion(String raw) {
        if (raw == null) {
            return "0";
        }
        String v = raw.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        v = v.replaceAll("[^0-9.]", "").replaceAll("\\.+", ".").replaceAll("\\.$", "");
        return v.isEmpty() ? "0" : v;
    }

    /** Сравнение версий по числовым частям: 1.10 > 1.8. */
    private static int compareVersions(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parsePart(pa[i]) : 0;
            int vb = i < pb.length ? parsePart(pb[i]) : 0;
            if (va != vb) {
                return va < vb ? -1 : 1;
            }
        }
        return 0;
    }

    private static int parsePart(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    // ===================== GPS =====================

    private void startGps() {
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (locationManager == null) {
            Toast.makeText(this, R.string.gps_fail, Toast.LENGTH_LONG).show();
            return;
        }
        gotFix.set(false);
        locationListener = gpsListener;

        // свежая последняя известная позиция — берём сразу
        Location best = null;
        for (String p : new String[]{LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
            try {
                Location loc = locationManager.getLastKnownLocation(p);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            } catch (SecurityException ignored) {
            }
        }
        if (best != null && System.currentTimeMillis() - best.getTime() < 10 * 60 * 1000L) {
            useFix(best);
            return;
        }

        Toast.makeText(this, R.string.gps_started, Toast.LENGTH_LONG).show();
        boolean requested = false;
        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestSingleUpdate(LocationManager.GPS_PROVIDER,
                        gpsListener, Looper.getMainLooper());
                requested = true;
            }
        } catch (Exception ignored) {
        }
        try {
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestSingleUpdate(LocationManager.NETWORK_PROVIDER,
                        gpsListener, Looper.getMainLooper());
                requested = true;
            }
        } catch (Exception ignored) {
        }
        if (!requested) {
            Toast.makeText(this, R.string.gps_fail, Toast.LENGTH_LONG).show();
            return;
        }
        handler.postDelayed(() -> {
            if (!gotFix.get()) {
                stopGps();
                Toast.makeText(this, R.string.gps_fail, Toast.LENGTH_LONG).show();
            }
        }, GPS_TIMEOUT_MS);
    }

    private void stopGps() {
        try {
            if (locationManager != null && locationListener != null) {
                locationManager.removeUpdates(locationListener);
            }
        } catch (Exception ignored) {
        }
    }

    private void useFix(Location loc) {
        final double lat = loc.getLatitude(), lon = loc.getLongitude();
        executor.execute(() -> {
            String name = WeatherRepository.reverseGeocode(lat, lon, userAgent);
            if (name == null || name.isEmpty()) {
                name = String.format(java.util.Locale.US, "GPS %.3f, %.3f", lat, lon);
            }
            final String fName = name;
            runOnUiThread(() -> {
                Prefs.setLocation(SettingsActivity.this, lat, lon, fName);
                Prefs.markForceRefresh(SettingsActivity.this);
                Toast.makeText(this, R.string.gps_ok, Toast.LENGTH_SHORT).show();
                updateCurrentLocation();
            });
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION) {
            boolean ok = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (ok) {
                startGps();
            } else {
                Toast.makeText(this, R.string.gps_no_permission, Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            unregisterReceiver(installResultReceiver);
        } catch (Exception ignored) {
        }
        stopGps();
        executor.shutdownNow();
    }
}
