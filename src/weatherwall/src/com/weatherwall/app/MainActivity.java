package com.weatherwall.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Главный экран: flip-часы слева, текущая погода + восход/закат + прогноз на 5 дней справа.
 * Данные — api.met.no (locationforecast 2.0 compact, sunrise 3.0); кэш на случай отсутствия сети.
 */
public class MainActivity extends Activity {

    // Обновляем погоду каждые 30 минут независимо от региона
    private static final long REFRESH_MS = 30 * 60 * 1000L;
    // при сбое сети пробуем снова через 5 минут, а не через основной интервал
    private static final long RETRY_MS = 5 * 60 * 1000L;
    private static final String CACHE_METNO = "weather_cache_metno.json";
    private static final String CACHE_OPENMETEO = "weather_cache_openmeteo.json";
    private static final String CACHE_METAR = "weather_cache_metar.json";

    private FlipClockView flipClock;
    private TextView dateText, statusText, tempText, descText, windText, humidityText,
            pressureText, sunriseText, sunsetText,
            metarTitle, metarTempText, metarCloudText, metarWindText, metarRawText;
    private ImageView currentIcon;
    private LinearLayout forecastRow;
    private LinearLayout hourlyRow;
    private TempGraphView tempGraph;

    private final TextView[] hourDigit = new TextView[6];
    private final TextView[] hourUnitText = new TextView[6];
    private final TextView[] hourTempText = new TextView[6];
    private final ImageView[] hourIcon = new ImageView[6];

    private final TextView[] dayName = new TextView[5];
    private final TextView[] dayDate = new TextView[5];
    private final TextView[] dayHi = new TextView[5];
    private final TextView[] dayLo = new TextView[5];
    private final ImageView[] dayIcon = new ImageView[5];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat statusFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());

    private WeatherRepository.Forecast forecast;
    private WeatherRepository.Metar metar;
    private String weatherSource; // MET Norway / Open-Meteo — для строки статуса
    private boolean statusStale;
    private String[] sunTimes = new String[2];
    private String sunDateIso;
    private volatile TimeZone locationTz = TimeZone.getDefault(); // пояс выбранного места, не планшета
    private long lastFetchAt = 0;
    private long lastMetarFetchAt = 0;
    private long lastForceSeen = 0;
    private boolean refreshing = false;
    private boolean metarRefreshing = false;
    private boolean settingsAutoOpened = false;
    private String userAgent;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Calendar now = Calendar.getInstance();
            flipClock.setTime(now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE),
                    now.get(Calendar.SECOND));

            SimpleDateFormat wd = new SimpleDateFormat("EEEE", Locale.getDefault());
            SimpleDateFormat dm = new SimpleDateFormat("d MMMM", Locale.getDefault());
            String weekday = capitalize(wd.format(now.getTime()));
            dateText.setText(String.format("%s, %s", weekday, dm.format(now.getTime())));

            long forced = Prefs.getForceRefresh(MainActivity.this);
            boolean force = forced != lastForceSeen;
            if (force) {
                lastForceSeen = forced;
                sunDateIso = null; // место могло измениться — пересчитать восход/закат
                lastMetarFetchAt = 0;
                getFileStreamPath(CACHE_METAR).delete(); // старый аэропорт больше не актуален
            }
            if ((force || System.currentTimeMillis() - lastFetchAt >= refreshIntervalMs())
                    && Prefs.hasLocation(MainActivity.this) && !refreshing) {
                fetchWeather();
            }
            if (Prefs.hasLocation(MainActivity.this) && !metarRefreshing
                    && System.currentTimeMillis() - lastMetarFetchAt >= REFRESH_MS) {
                fetchMetar();
            }
            String today = WeatherRepository.todayIso(locationTz);
            if (Prefs.hasLocation(MainActivity.this) && !today.equals(sunDateIso)) {
                fetchSunrise(today);
            }
            handler.postDelayed(this, 1000);
        }
    };

    /** Данные, которые надо сохранить при повороте экрана (Activity пересоздаётся). */
    private static final class SavedState {
        WeatherRepository.Forecast forecast;
        WeatherRepository.Metar metar;
        String[] sunTimes;
        String sunDateIso;
        String weatherSource;
        TimeZone tz;
        long lastFetchAt, lastMetarFetchAt, lastForceSeen;
        boolean settingsAutoOpened, statusStale;
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        SavedState s = new SavedState();
        s.forecast = forecast;
        s.metar = metar;
        s.sunTimes = sunTimes;
        s.sunDateIso = sunDateIso;
        s.weatherSource = weatherSource;
        s.tz = locationTz;
        s.lastFetchAt = lastFetchAt;
        s.lastMetarFetchAt = lastMetarFetchAt;
        s.lastForceSeen = lastForceSeen;
        s.settingsAutoOpened = settingsAutoOpened;
        s.statusStale = statusStale;
        return s;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        userAgent = getString(R.string.met_user_agent);
        String savedTz = Prefs.getTimeZoneId(this);
        if (savedTz != null && !savedTz.isEmpty()) {
            locationTz = TimeZone.getTimeZone(savedTz);
        }
        SavedState saved = (SavedState) getLastNonConfigurationInstance();
        if (saved != null) {
            forecast = saved.forecast;
            metar = saved.metar;
            if (saved.sunTimes != null) {
                sunTimes = saved.sunTimes;
            }
            sunDateIso = saved.sunDateIso;
            weatherSource = saved.weatherSource;
            if (saved.tz != null) {
                locationTz = saved.tz;
            }
            lastFetchAt = saved.lastFetchAt;
            lastMetarFetchAt = saved.lastMetarFetchAt;
            lastForceSeen = saved.lastForceSeen;
            settingsAutoOpened = saved.settingsAutoOpened;
            statusStale = saved.statusStale;
            // если поворот прервал загрузку — запускаем её заново сразу
            if (forecast == null) {
                lastFetchAt = 0;
                lastMetarFetchAt = 0;
            }
        }
        flipClock = findViewById(R.id.flipClock);
        flipClock.setOnSecondsAreaClickListener(() ->
                flipClock.setForecastMode(!flipClock.isForecastMode()));
        dateText = findViewById(R.id.dateText);
        statusText = findViewById(R.id.statusText);
        tempText = findViewById(R.id.tempText);
        descText = findViewById(R.id.descText);
        windText = findViewById(R.id.windText);
        humidityText = findViewById(R.id.humidityText);
        pressureText = findViewById(R.id.pressureText);
        sunriseText = findViewById(R.id.sunriseText);
        sunsetText = findViewById(R.id.sunsetText);
        metarTitle = findViewById(R.id.metarTitle);
        metarTempText = findViewById(R.id.metarTempText);
        metarCloudText = findViewById(R.id.metarCloudText);
        metarWindText = findViewById(R.id.metarWindText);
        metarRawText = findViewById(R.id.metarRawText);
        currentIcon = findViewById(R.id.currentIcon);
        forecastRow = findViewById(R.id.forecastRow);
        hourlyRow = findViewById(R.id.hourlyRow);
        tempGraph = findViewById(R.id.tempGraph);

        buildForecastCards();
        buildHourlyCards();
        if (forecast != null) {
            applyWeather(statusStale);
        }
        applySun();
        if (metar != null) {
            applyMetar(metar);
        }

        findViewById(R.id.btnSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    android.Manifest.permission.ACCESS_FINE_LOCATION,
                    android.Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
        }

        handler.post(tick);

        if (!Prefs.hasLocation(this)) {
            statusText.setText(R.string.choose_city_hint);
            handler.postDelayed(() -> {
                if (!settingsAutoOpened && !Prefs.hasLocation(MainActivity.this)) {
                    settingsAutoOpened = true;
                    startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                }
            }, 600);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    private void hideSystemBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    /** Интервал обновления погоды: 30 минут. */
    private long refreshIntervalMs() {
        return REFRESH_MS;
    }

    // ===================== погода =====================

    /** Часовой пояс выбранного места (не планшета); запрашивается у Open-Meteo. */
    private TimeZone ensureLocationTimeZone(double lat, double lon) {
        TimeZone tz = locationTz != null ? locationTz : TimeZone.getDefault();
        try {
            tz = WeatherRepository.locationTimeZone(
                    HttpUtil.get(WeatherRepository.timezoneUrl(lat, lon), userAgent), tz);
            Prefs.setTimeZoneId(this, tz.getID());
        } catch (Exception ignored) {
            // сеть недоступна — используем последний известный пояс города
        }
        locationTz = tz;
        return tz;
    }

    private void fetchWeather() {
        final double lat = Prefs.getLat(this), lon = Prefs.getLon(this);
        refreshing = true;
        lastFetchAt = System.currentTimeMillis();
        final boolean day = isDayNow();
        executor.execute(() -> {
            String errMetno = null, errBackup = null;
            WeatherRepository.Forecast f = null;
            String source = null;
            TimeZone tz = ensureLocationTimeZone(lat, lon);

            // основной источник — MET Norway
            try {
                String body = HttpUtil.get(WeatherRepository.forecastUrl(lat, lon), userAgent);
                f = WeatherRepository.parseCompact(body, System.currentTimeMillis(), tz);
                saveCache(body, CACHE_METNO);
                source = getString(R.string.source_metno);
            } catch (Exception e) {
                errMetno = shortErr(e);
            }
            // резервный источник — Open-Meteo
            if (f == null) {
                try {
                    String body = HttpUtil.get(WeatherRepository.openMeteoUrl(lat, lon), userAgent);
                    f = WeatherRepository.parseOpenMeteo(body, day);
                    saveCache(body, CACHE_OPENMETEO);
                    source = getString(R.string.source_openmeteo);
                } catch (Exception e) {
                    errBackup = shortErr(e);
                }
            }

            final WeatherRepository.Forecast fFinal = f;
            final String srcFinal = source;
            final String eMet = errMetno, eBk = errBackup;
            runOnUiThread(() -> {
                refreshing = false;
                if (fFinal != null) {
                    forecast = fFinal;
                    weatherSource = srcFinal;
                    applyWeather(false);
                } else {
                    // обе сети недоступны — пробуем снова через ~5 минут
                    lastFetchAt = System.currentTimeMillis() - refreshIntervalMs() + RETRY_MS;
                    if (!loadCachedWeather()) {
                        statusText.setText(String.format(getString(R.string.status_fail_fmt),
                                eMet, eBk));
                        statusText.setTextColor(getColor(R.color.error));
                    }
                }
            });
        });
    }

    /** Читает кэш последнего успешного ответа (MET Norway, затем Open-Meteo). */
    private boolean loadCachedWeather() {
        WeatherRepository.Forecast f = readCache(CACHE_METNO, false);
        String src = getString(R.string.source_metno);
        if (f == null) {
            f = readCache(CACHE_OPENMETEO, true);
            src = getString(R.string.source_openmeteo);
        }
        if (f == null) {
            return false;
        }
        forecast = f;
        weatherSource = src;
        applyWeather(true);
        return true;
    }

    private WeatherRepository.Forecast readCache(String name, boolean openMeteo) {
        try {
            File file = getFileStreamPath(name);
            if (!file.exists() || file.length() == 0) {
                return null;
            }
            FileInputStream in = openFileInput(name);
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8));
            }
            in.close();
            return openMeteo
                    ? WeatherRepository.parseOpenMeteo(sb.toString(), isDayNow())
                    : WeatherRepository.parseCompact(sb.toString(), System.currentTimeMillis(), locationTz);
        } catch (Exception e) {
            return null;
        }
    }

    private void saveCache(String body, String name) {
        try {
            FileOutputStream out = openFileOutput(name, MODE_PRIVATE);
            out.write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.close();
        } catch (IOException ignored) {
        }
    }

    /** Короткое описание ошибки для строки статуса. */
    private static String shortErr(Exception e) {
        String m = e.getMessage();
        if (m != null && m.length() > 60) {
            m = m.substring(0, 60);
        }
        return m == null ? e.getClass().getSimpleName() : m;
    }

    /**
     * Единый формат ветра: стрелка (хвост = откуда, наконечник = куда),
     * затем направление и скорость — одинаково и для погоды, и для METAR.
     */
    private CharSequence formatWind(double dirDeg, double speed, double gust) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (!Double.isNaN(dirDeg)) {
            int start = sb.length();
            sb.append("→"); // символ-заглушка, заменяется картинкой-стрелкой
            WindArrowDrawable arrow = new WindArrowDrawable(
                    getColor(R.color.text_tertiary), getColor(R.color.accent));
            arrow.setDegrees((float) dirDeg + 180f); // метео-направление — «откуда»
            int size = dp(18);
            arrow.setBounds(0, 0, size, size);
            sb.setSpan(new ImageSpan(arrow, ImageSpan.ALIGN_CENTER), start, start + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.append(' ').append(SymbolMapper.windDirRu(dirDeg)).append(' ');
        }
        if (!Double.isNaN(speed)) {
            sb.append(String.valueOf(Math.round(speed))).append(" м/с");
        }
        if (!Double.isNaN(gust) && !Double.isNaN(speed) && gust > speed) {
            sb.append(' ').append(String.format(getString(R.string.metar_gust_fmt),
                    Math.round(gust)));
        }
        return sb.length() == 0 ? "--" : sb;
    }

    private void applyWeather(boolean stale) {
        if (forecast == null) {
            return;
        }
        statusStale = stale;
        WeatherRepository.Current c = forecast.current;
        flipClock.setHourly(forecast.hours);
        updateHourlyCards();
        if (tempGraph != null) {
            tempGraph.setDays(forecast.days);
        }

        if (!Double.isNaN(c.temp)) {
            tempText.setText(String.format(Locale.getDefault(), "%d°", Math.round(c.temp)));
        }
        if (c.symbol != null) {
            currentIcon.setImageResource(SymbolMapper.iconFor(c.symbol));
            descText.setText(SymbolMapper.descFor(c.symbol));
            currentIcon.setContentDescription(SymbolMapper.descFor(c.symbol));
        }
        if (!Double.isNaN(c.wind)) {
            windText.setText(formatWind(c.windDir, c.wind, Double.NaN));
        }
        if (!Double.isNaN(c.humidity)) {
            humidityText.setText(String.format(getString(R.string.humidity_value),
                    Math.round(c.humidity)));
        }
        if (!Double.isNaN(c.pressure)) {
            long mmHg = Math.round(c.pressure * 0.7500637);
            pressureText.setText(String.format(getString(R.string.pressure_mmhg_value), mmHg));
        }

        updateForecastCards();

        if (stale) {
            statusText.setText(String.format(getString(R.string.status_cache_fmt),
                    statusFmt.format(new Date())));
            statusText.setTextColor(getColor(R.color.error));
        } else {
            statusText.setText(String.format(getString(R.string.status_ok_fmt),
                    weatherSource, statusFmt.format(new Date())));
            statusText.setTextColor(getColor(R.color.text_tertiary));
        }
    }

    // ===================== восход / закат =====================

    private void fetchSunrise(final String dateIso) {
        sunDateIso = dateIso;
        final double lat = Prefs.getLat(this), lon = Prefs.getLon(this);
        executor.execute(() -> {
            // Важно: восход/закат показываем в поясе выбранного места, а не планшета
            TimeZone tz = ensureLocationTimeZone(lat, lon);

            String[] api = null;
            try {
                String offset = WeatherRepository.offsetOf(tz, System.currentTimeMillis());
                String url = WeatherRepository.sunriseUrl(lat, lon, dateIso, offset);
                api = WeatherRepository.parseSunrise(HttpUtil.get(url, userAgent), tz);
            } catch (Exception ignored) {
            }
            // локальный расчёт — резерв и контроль правильности
            SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            df.setTimeZone(tz);
            Calendar cal = Calendar.getInstance(tz);
            try {
                Date d = df.parse(dateIso);
                if (d != null) {
                    cal.setTime(d);
                }
            } catch (java.text.ParseException ignored2) {
            }
            String[] calc = SunCalc.sunriseSunset(lat, lon, tz, cal);

            String[] out = new String[2];
            out[0] = preferSane(api == null ? null : api[0], calc[0]);
            out[1] = preferSane(api == null ? null : api[1], calc[1]);
            runOnUiThread(() -> {
                sunTimes = out;
                applySun();
            });
        });
    }

    /** Значение от API, если оно согласуется с локальным расчётом (расхождение <= 45 минут). */
    private static String preferSane(String api, String calc) {
        if (api == null) {
            return calc;
        }
        if (calc == null) {
            return api;
        }
        int a = minutesOf(api), c = minutesOf(calc);
        if (a >= 0 && c >= 0 && Math.abs(a - c) > 45) {
            return calc;
        }
        return api;
    }

    private static int minutesOf(String hhmm) {
        try {
            String[] p = hhmm.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) {
            return -1;
        }
    }

    /** Сейчас день или ночь — для выбора дневного/ночного значка. */
    private boolean isDayNow() {
        try {
            if (sunTimes[0] != null && sunTimes[1] != null) {
                SimpleDateFormat localTime = new SimpleDateFormat("HH:mm", Locale.getDefault());
                localTime.setTimeZone(locationTz);
                int nowM = minutesOf(localTime.format(new Date()));
                int sr = minutesOf(sunTimes[0]), ss = minutesOf(sunTimes[1]);
                if (sr >= 0 && ss >= 0 && sr <= ss) {
                    return nowM >= sr && nowM <= ss;
                }
            }
        } catch (Exception ignored) {
        }
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return h >= 8 && h < 20;
    }

    private void applySun() {
        sunriseText.setText(sunTimes[0] == null ? "--:--" : sunTimes[0]);
        sunsetText.setText(sunTimes[1] == null ? "--:--" : sunTimes[1]);
    }

    // ===================== METAR ближайшего аэропорта =====================

    /** Раз в 30 минут: найти ближайший аэропорт по координатам и взять его METAR. */
    private void fetchMetar() {
        final double lat = Prefs.getLat(this), lon = Prefs.getLon(this);
        metarRefreshing = true;
        lastMetarFetchAt = System.currentTimeMillis();
        executor.execute(() -> {
            WeatherRepository.Metar parsed = null;
            try {
                String body = HttpUtil.get(WeatherRepository.metarUrl(lat, lon), userAgent);
                parsed = WeatherRepository.parseNearestMetar(body, lat, lon);
                if (parsed != null) {
                    saveCache(body, CACHE_METAR);
                }
            } catch (Exception ignored) {
            }
            if (parsed == null) {
                parsed = readMetarCache(lat, lon);
            }
            final WeatherRepository.Metar m = parsed;
            runOnUiThread(() -> {
                metarRefreshing = false;
                metar = m;
                applyMetar(m);
            });
        });
    }

    private WeatherRepository.Metar readMetarCache(double lat, double lon) {
        try {
            File file = getFileStreamPath(CACHE_METAR);
            if (!file.exists() || file.length() == 0) {
                return null;
            }
            FileInputStream in = openFileInput(CACHE_METAR);
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8));
            }
            in.close();
            return WeatherRepository.parseNearestMetar(sb.toString(), lat, lon);
        } catch (Exception e) {
            return null;
        }
    }

    private void applyMetar(WeatherRepository.Metar m) {
        if (m == null) {
            metarTitle.setText(R.string.metar_no_data);
            metarTempText.setText("--°");
            metarCloudText.setText("--");
            metarWindText.setText("--");
            metarRawText.setText("");
            return;
        }
        metarTitle.setText(String.format(getString(R.string.metar_title_fmt),
                m.icao, Math.round(m.distanceKm)));
        metarTempText.setText(Double.isNaN(m.temp) ? "--°"
                : String.format(Locale.getDefault(), "%d°", Math.round(m.temp)));
        metarCloudText.setText(m.clouds == null || m.clouds.isEmpty()
                ? getString(R.string.metar_cloud_none) : m.clouds);

        metarWindText.setText(formatWind(m.windDir, m.windSpeed, m.windGust));
        metarRawText.setText(m.raw);
    }

    // ===================== почасовой прогноз (только книжная ориентация) =====================

    private void buildHourlyCards() {
        if (hourlyRow == null) {
            return;
        }
        hourlyRow.removeAllViews();
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cardLp.setMargins(dp(2), 0, dp(2), 0);
        LinearLayout.LayoutParams innerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        innerLp.gravity = Gravity.CENTER_HORIZONTAL;
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(36), dp(36));

        for (int i = 0; i < 6; i++) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setBackgroundResource(R.drawable.card_bg);
            card.setLayoutParams(cardLp);
            card.setPadding(dp(2), dp(4), dp(2), dp(4));

            hourDigit[i] = new TextView(this);
            hourDigit[i].setTextSize(20);
            hourDigit[i].setTypeface(null, Typeface.BOLD);
            hourDigit[i].setTextColor(getColor(R.color.text_primary));
            hourDigit[i].setLayoutParams(innerLp);
            card.addView(hourDigit[i]);

            hourUnitText[i] = new TextView(this);
            hourUnitText[i].setTextSize(11);
            hourUnitText[i].setTextColor(getColor(R.color.text_tertiary));
            hourUnitText[i].setLayoutParams(innerLp);
            card.addView(hourUnitText[i]);

            hourIcon[i] = new ImageView(this);
            hourIcon[i].setLayoutParams(iconLp);
            card.addView(hourIcon[i]);

            hourTempText[i] = new TextView(this);
            hourTempText[i].setTextSize(18);
            hourTempText[i].setTextColor(getColor(R.color.text_primary));
            hourTempText[i].setLayoutParams(innerLp);
            card.addView(hourTempText[i]);

            hourlyRow.addView(card);
        }
    }

    private void updateHourlyCards() {
        if (hourlyRow == null) {
            return;
        }
        for (int i = 0; i < 6; i++) {
            WeatherRepository.Hour h = forecast != null && i < forecast.hours.size()
                    ? forecast.hours.get(i) : null;
            if (h == null) {
                hourDigit[i].setText("--");
                hourUnitText[i].setText("");
                hourTempText[i].setText("--");
                hourIcon[i].setImageDrawable(null);
                continue;
            }
            hourDigit[i].setText(h.hourOfDay < 0 ? "--" : String.valueOf(h.hourOfDay));
            hourUnitText[i].setText(h.hourOfDay < 0 ? "" : RuPlural.hour(this, h.hourOfDay));
            hourTempText[i].setText(Double.isNaN(h.temp) ? "--"
                    : String.format(Locale.getDefault(), "%d°", Math.round(h.temp)));
            hourIcon[i].setImageResource(SymbolMapper.iconFor(h.symbol));
        }
    }

    // ===================== карточки прогноза =====================

    private void buildForecastCards() {
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        cardLp.setMargins(dp(2), 0, dp(2), 0);

        LinearLayout.LayoutParams innerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        innerLp.gravity = Gravity.CENTER_HORIZONTAL;

        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(64), dp(64));
        iconLp.setMargins(0, dp(4), 0, dp(4));

        for (int i = 0; i < 5; i++) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
            card.setBackgroundResource(R.drawable.card_bg);
            card.setLayoutParams(cardLp);
            card.setPadding(dp(2), dp(6), dp(2), dp(6));

            dayDate[i] = new TextView(this);
            dayDate[i].setTextSize(12);
            dayDate[i].setTextColor(getColor(R.color.text_tertiary));
            dayDate[i].setLayoutParams(innerLp);
            card.addView(dayDate[i]);

            dayName[i] = new TextView(this);
            dayName[i].setTextSize(17);
            dayName[i].setTypeface(null, Typeface.BOLD);
            dayName[i].setTextColor(getColor(R.color.text_secondary));
            dayName[i].setLayoutParams(innerLp);
            card.addView(dayName[i]);

            dayIcon[i] = new ImageView(this);
            dayIcon[i].setLayoutParams(iconLp);
            card.addView(dayIcon[i]);

            dayHi[i] = new TextView(this);
            dayHi[i].setTextSize(30);
            dayHi[i].setTextColor(getColor(R.color.text_primary));
            dayHi[i].setLayoutParams(innerLp);
            card.addView(dayHi[i]);

            dayLo[i] = new TextView(this);
            dayLo[i].setTextSize(23);
            dayLo[i].setTextColor(getColor(R.color.text_secondary));
            dayLo[i].setLayoutParams(innerLp);
            card.addView(dayLo[i]);

            forecastRow.addView(card);
        }
    }

    private void updateForecastCards() {
        SimpleDateFormat shortDay = new SimpleDateFormat("EE", Locale.getDefault());
        SimpleDateFormat dmy = new SimpleDateFormat("d.MM", Locale.US);
        SimpleDateFormat isoFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        Calendar today = Calendar.getInstance(locationTz);
        String todayIso = WeatherRepository.todayIso(locationTz);
        Calendar tomorrow = (Calendar) today.clone();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        String tomorrowIso = isoFmt.format(tomorrow.getTime());

        for (int i = 0; i < 5; i++) {
            if (forecast == null || i >= forecast.days.size()) {
                dayName[i].setText("--");
                dayDate[i].setText("");
                dayHi[i].setText("--");
                dayLo[i].setText("");
                dayIcon[i].setImageDrawable(null);
                continue;
            }
            WeatherRepository.Day d = forecast.days.get(i);
            String name;
            if (d.dateIso.equals(todayIso)) {
                name = getString(R.string.today);
            } else if (d.dateIso.equals(tomorrowIso)) {
                name = getString(R.string.tomorrow);
            } else {
                name = capitalize(shortDay.format(parseIso(d.dateIso, isoFmt)));
            }
            dayName[i].setText(name);
            try {
                Date dd = parseIso(d.dateIso, isoFmt);
                dayDate[i].setText(dmy.format(dd));
            } catch (Exception e) {
                dayDate[i].setText("");
            }
            dayHi[i].setText(String.format(Locale.getDefault(), "%d°", Math.round(d.hi)));
            dayLo[i].setText(String.format(Locale.getDefault(), "%d°", Math.round(d.lo)));
            if (d.symbol != null) {
                dayIcon[i].setImageResource(SymbolMapper.iconFor(d.symbol));
            }
        }
    }

    private Date parseIso(String iso, SimpleDateFormat fmt) {
        try {
            return fmt.parse(iso);
        } catch (java.text.ParseException e) {
            return new Date();
        }
    }

    private String capitalize(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }
}
