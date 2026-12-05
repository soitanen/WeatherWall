package com.weatherwall.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Настройки: выбор места (поиск города или GPS), ручное обновление погоды.
 */
public class SettingsActivity extends Activity {

    private static final int REQ_LOCATION = 10;
    private static final long GPS_TIMEOUT_MS = 45000;

    private EditText searchInput;
    private ListView resultsList;
    private TextView currentLocation;
    private final List<WeatherRepository.Place> places = new ArrayList<>();
    private final List<String> displays = new ArrayList<>();
    private ArrayAdapter<String> adapter;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String userAgent;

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

        userAgent = getString(R.string.met_user_agent);
        searchInput = findViewById(R.id.searchInput);
        resultsList = findViewById(R.id.resultsList);
        currentLocation = findViewById(R.id.currentLocation);
        Button btnSearch = findViewById(R.id.btnSearch);
        Button btnGps = findViewById(R.id.btnGps);
        Button btnMap = findViewById(R.id.btnMap);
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
        stopGps();
        executor.shutdownNow();
    }
}
