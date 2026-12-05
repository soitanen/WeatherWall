package com.weatherwall.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Выбор точки на карте OpenStreetMap: маркер по центру, координаты — центр карты. */
public class MapPickerActivity extends Activity {

    private OsmMapView mapView;
    private TextView coordsText;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String userAgent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_map_picker);

        userAgent = getString(R.string.met_user_agent);
        mapView = findViewById(R.id.mapView);
        coordsText = findViewById(R.id.mapCoords);
        mapView.setUserAgent(getString(R.string.tile_user_agent));
        mapView.setOnCenterChangeListener((lat, lon, zoom) -> updateCoords(lat, lon, zoom));

        if (Prefs.hasLocation(this)) {
            mapView.setCenter(Prefs.getLat(this), Prefs.getLon(this));
        }

        findViewById(R.id.btnMapBack).setOnClickListener(v -> finish());
        ((Button) findViewById(R.id.btnMapSave)).setOnClickListener(v -> savePoint());
    }

    private void updateCoords(double lat, double lon, float zoom) {
        coordsText.setText(String.format(getString(R.string.map_coords_fmt), lat, lon, zoom));
    }

    private void savePoint() {
        final double lat = mapView.getCenterLat();
        final double lon = mapView.getCenterLon();
        final String fallback = String.format(Locale.US, "%.5f, %.5f", lat, lon);

        Prefs.setLocation(this, lat, lon, fallback);
        Prefs.markForceRefresh(this);
        Toast.makeText(this, R.string.map_saved, Toast.LENGTH_SHORT).show();

        // название места подтягиваем в фоне, чтобы не тормозить сохранение
        executor.execute(() -> {
            String name = WeatherRepository.reverseGeocode(lat, lon, userAgent);
            if (name != null && !name.isEmpty()) {
                final String n = name;
                runOnUiThread(() -> Prefs.setPlaceName(this, n));
            }
        });
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }
}
