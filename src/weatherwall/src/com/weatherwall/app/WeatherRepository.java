package com.weatherwall.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.TimeZone;

/** Загрузка и разбор данных met.no: locationforecast 2.0 compact + sunrise 3.0. */
public final class WeatherRepository {

    public static final String FORECAST_URL = "https://api.met.no/weatherapi/locationforecast/2.0/compact";
    public static final String SUNRISE_URL = "https://api.met.no/weatherapi/sunrise/3.0/sun";
    private static final String GEO_METEO_URL = "https://geocoding-api.open-meteo.com/v1/search";
    private static final String NOMINATIM_URL = "https://nominatim.openstreetmap.org/search";
    private static final String NOMINATIM_REVERSE_URL = "https://nominatim.openstreetmap.org/reverse";

    /** Текущая погода. */
    public static class Current {
        public double temp = Double.NaN;
        public String symbol;
        public double wind = Double.NaN;
        public double windDir = Double.NaN;
        public double humidity = Double.NaN;
        public double pressure = Double.NaN; // гПа
    }

    /** Один почасовой шаг прогноза (для режима «вместо секунд»). */
    public static class Hour {
        public String label;      // "14:00" в местном времени
        public int hourOfDay = -1; // 0..23 — для двухстрочного вывода
        public double temp = Double.NaN;
        public String symbol;
    }

    /** Один день прогноза. */
    public static class Day {
        public String dateIso;  // yyyy-MM-dd (локальная дата)
        public String symbol;
        public double hi = -999;
        public double lo = 999;
        double noonDiff = Double.MAX_VALUE; // «расстояние» выбранного символа от 12:00
    }

    /** Результат разбора compact. */
    public static class Forecast {
        public Current current = new Current();
        public List<Day> days = new ArrayList<>();
        public List<Hour> hours = new ArrayList<>(); // ближайшие почасовые шаги
        public String updatedAt; // meta.updated_at
    }

    /** Найденный город. */
    public static class Place {
        public String name;
        public String display;
        public double lat;
        public double lon;
    }

    /** Наблюдение METAR ближайшего аэропорта. */
    public static class Metar {
        public String icao;
        public String name;
        public double lat = Double.NaN;
        public double lon = Double.NaN;
        public double distanceKm = Double.NaN;
        public long obsTimeMs;
        public double temp = Double.NaN;          // °C
        public double windDir = Double.NaN;       // градусы, откуда дует
        public double windSpeed = Double.NaN;     // м/с
        public double windGust = Double.NaN;      // м/с
        public String clouds = "";                // например "FEW 335м, BKN 1158м"
        public String raw = "";                   // исходный код METAR
    }

    private WeatherRepository() {
    }

    public static String forecastUrl(double lat, double lon) {
        // met.no требует точность не лучше 4 знаков после запятой
        return String.format(Locale.US, FORECAST_URL + "?lat=%.4f&lon=%.4f", lat, lon);
    }

    public static String sunriseUrl(double lat, double lon, String dateIso, String offset) {
        return String.format(Locale.US, SUNRISE_URL + "?lat=%.4f&lon=%.4f&date=%s&offset=%s",
                lat, lon, dateIso, HttpUtil.enc(offset));
    }

    /** Смещение устройства в формате +HH:MM для sunrise 3.0. */
    public static String localOffset() {
        return offsetOf(TimeZone.getDefault(), System.currentTimeMillis());
    }

    /** Смещение заданного пояса в формате +HH:MM (для параметра offset sunrise 3.0). */
    public static String offsetOf(TimeZone tz, long whenMs) {
        int minutes = tz.getOffset(whenMs) / 60000;
        char sign = minutes >= 0 ? '+' : '-';
        int abs = Math.abs(minutes);
        return String.format(Locale.US, "%c%02d:%02d", sign, abs / 60, abs % 60);
    }

    /** Лёгкий запрос к Open-Meteo: нужен только часовой пояс выбранного места. */
    public static String timezoneUrl(double lat, double lon) {
        return String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m&timezone=auto", lat, lon);
    }

    /**
     * Часовой пояс места из поля utc_offset_seconds ответа Open-Meteo.
     * Если ответа нет или поле отсутствует — возвращается пояс устройства.
     */
    public static TimeZone locationTimeZone(String json, TimeZone fallback) {
        try {
            int seconds = new JSONObject(json).optInt("utc_offset_seconds", Integer.MIN_VALUE);
            if (seconds == Integer.MIN_VALUE) {
                return fallback;
            }
            int minutes = Math.round(seconds / 60f);
            char sign = minutes >= 0 ? '+' : '-';
            int abs = Math.abs(minutes);
            return TimeZone.getTimeZone(String.format(Locale.US, "GMT%c%02d:%02d",
                    sign, abs / 60, abs % 60));
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Сегодняшняя дата в формате yyyy-MM-dd (локальная для устройства). */
    public static String todayIso() {
        return todayIso(TimeZone.getDefault());
    }

    /** Сегодняшняя дата в заданном поясе (например, поясе выбранного города). */
    public static String todayIso(TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        f.setTimeZone(tz);
        return f.format(new Date(System.currentTimeMillis()));
    }

    /**
     * Разбор ответа locationforecast 2.0 compact.
     *
     * @param nowMs текущее время — для выбора текущего шага и группировки по локальным дням
     */
    public static Forecast parseCompact(String json, long nowMs) throws JSONException {
        return parseCompact(json, nowMs, TimeZone.getDefault());
    }

    /**
     * Разбор с явным часовым поясом места — дни прогноза группируются по местной дате.
     *
     * @param localTz часовой пояс выбранного города
     */
    public static Forecast parseCompact(String json, long nowMs, TimeZone localTz) throws JSONException {
        JSONObject root = new JSONObject(json);
        JSONObject props = root.getJSONObject("properties");
        JSONArray ts = props.getJSONArray("timeseries");

        Forecast out = new Forecast();
        out.updatedAt = props.getJSONObject("meta").optString("updated_at", null);

        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        SimpleDateFormat dayFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        dayFmt.setTimeZone(localTz);
        SimpleDateFormat hourFmt = new SimpleDateFormat("HH:mm", Locale.US);
        hourFmt.setTimeZone(localTz);

        LinkedHashMap<String, Day> byDay = new LinkedHashMap<>();
        double bestDiff = Double.MAX_VALUE;
        double bestSymDiff = Double.MAX_VALUE;

        for (int i = 0; i < ts.length(); i++) {
            JSONObject item = ts.getJSONObject(i);
            Date t;
            try {
                t = iso.parse(item.getString("time"));
            } catch (ParseException e) {
                continue;
            }
            long ms = t.getTime();
            long diff = Math.abs(ms - nowMs);

            JSONObject data = item.getJSONObject("data");
            JSONObject details = data.getJSONObject("instant").getJSONObject("details");

            // --- текущая погода: ближайший к «сейчас» шаг ---
            if (diff < bestDiff) {
                bestDiff = diff;
                Current c = out.current;
                c.temp = details.optDouble("air_temperature", Double.NaN);
                c.wind = details.optDouble("wind_speed", Double.NaN);
                c.windDir = details.optDouble("wind_from_direction", Double.NaN);
                c.humidity = details.optDouble("relative_humidity", Double.NaN);
                c.pressure = details.optDouble("air_pressure_at_sea_level", Double.NaN);
            }

            String symbol = summaryOf(data);

            // символ текущей погоды — от шага с символом, ближайшего к «сейчас»
            if (symbol != null && diff < bestSymDiff) {
                bestSymDiff = diff;
                out.current.symbol = symbol;
            }

            // --- ближайшие почасовые шаги (met.no даёт их подряд ~2,6 суток) ---
            if (ms >= nowMs - 30 * 60 * 1000L && out.hours.size() < 12) {
                Hour h = new Hour();
                h.label = hourFmt.format(t);
                try {
                    h.hourOfDay = Integer.parseInt(h.label.substring(0, 2));
                } catch (Exception ignored) {
                }
                h.temp = details.optDouble("air_temperature", Double.NaN);
                h.symbol = symbol;
                out.hours.add(h);
            }

            // --- группировка по локальным дням ---
            Calendar cal = Calendar.getInstance(localTz);
            cal.setTime(t);
            String dayIso = dayFmt.format(t);
            Day day = byDay.get(dayIso);
            if (day == null) {
                if (byDay.size() >= 5) {
                    continue; // достаточно 5 дней
                }
                day = new Day();
                day.dateIso = dayIso;
                byDay.put(dayIso, day);
            }
            double temp = details.optDouble("air_temperature", Double.NaN);
            if (!Double.isNaN(temp)) {
                if (temp > day.hi) {
                    day.hi = temp;
                }
                if (temp < day.lo) {
                    day.lo = temp;
                }
            }
            // символ дня — от шага, ближайшего к 12:00 местного времени
            if (symbol != null) {
                double noonDiff = Math.abs(cal.get(Calendar.HOUR_OF_DAY) - 12.0);
                if (day.symbol == null || noonDiff < day.noonDiff) {
                    day.noonDiff = noonDiff;
                    day.symbol = symbol;
                }
            }
        }

        out.days.addAll(byDay.values());
        return out;
    }

    /** symbol_code из next_1_hours / next_6_hours / next_12_hours (первый имеющийся). */
    private static String summaryOf(JSONObject data) {
        String[] blocks = {"next_1_hours", "next_6_hours", "next_12_hours"};
        for (String b : blocks) {
            JSONObject h = data.optJSONObject(b);
            if (h != null) {
                JSONObject s = h.optJSONObject("summary");
                if (s != null) {
                    String code = s.optString("symbol_code", null);
                    if (code != null && !code.isEmpty()) {
                        return code;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Разбор sunrise 3.0: properties.sunrise.time / sunset.time.
     * Время может прийти с любым смещением ("+03:00" или "Z") — приводим
     * к поясу устройства, чтобы на экране всегда было локальное время.
     */
    public static String[] parseSunrise(String json, TimeZone deviceTz) throws JSONException {
        JSONObject props = new JSONObject(json).getJSONObject("properties");
        String[] out = new String[2];
        out[0] = hhOf(props.optJSONObject("sunrise"), deviceTz);
        out[1] = hhOf(props.optJSONObject("sunset"), deviceTz);
        return out;
    }

    private static String hhOf(JSONObject obj, TimeZone tz) {
        if (obj == null) {
            return null;
        }
        String time = obj.optString("time", null);
        if (time == null || time.length() < 16) {
            return null;
        }
        // сервер может вернуть "2026-11-29T08:31+03:00" или "2026-11-29T05:31:00Z"
        String[] patterns = {"yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mmXXX"};
        for (String p : patterns) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(p, Locale.US);
                f.setLenient(false);
                Date d = f.parse(time);
                if (d != null) {
                    Calendar c = Calendar.getInstance(tz);
                    c.setTime(d);
                    return String.format(Locale.US, "%02d:%02d",
                            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
                }
            } catch (ParseException ignored) {
                // пробуем следующий формат
            }
        }
        return time.substring(11, 16); // крайний случай — как есть
    }

    // ===================== METAR ближайшего аэропорта =====================

    /**
     * Запрос свежих METAR в области вокруг точки. AWC/NOAA возвращает координаты
     * станций, поэтому ближайший аэропорт выбирается уже на стороне приложения.
     * Размер области увеличивается к полюсам, где градусы долготы короче.
     */
    public static String metarUrl(double lat, double lon) {
        double dLat = 1.5;
        double dLon = Math.min(12.0, 2.0 / Math.max(0.25, Math.cos(Math.toRadians(lat))));
        return String.format(Locale.US,
                "https://aviationweather.gov/api/data/metar"
                        + "?bbox=%.3f,%.3f,%.3f,%.3f&format=json&hours=2",
                lat - dLat, lon - dLon, lat + dLat, lon + dLon);
    }

    /** Из массива наблюдений берём по одной последней сводке на станцию, затем ближайшую. */
    public static Metar parseNearestMetar(String json, double lat, double lon) throws JSONException {
        JSONArray arr = new JSONArray(json);
        Map<String, Metar> latest = new HashMap<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            String icao = o.optString("icaoId", "");
            if (icao.isEmpty()) {
                continue;
            }
            Metar m = new Metar();
            m.icao = icao;
            m.name = o.optString("name", "");
            m.lat = o.optDouble("lat", Double.NaN);
            m.lon = o.optDouble("lon", Double.NaN);
            m.obsTimeMs = o.optLong("obsTime", 0L) * 1000L;
            m.temp = o.optDouble("temp", Double.NaN);
            m.windDir = o.optDouble("wdir", Double.NaN);
            // В JSON AWC скорость ветра даётся в узлах, даже если в rawOb стоит MPS
            m.windSpeed = o.optDouble("wspd", Double.NaN) * 0.514444;
            m.windGust = o.optDouble("wgst", Double.NaN) * 0.514444;
            m.clouds = cloudsOf(o.optJSONArray("clouds"));
            m.raw = o.optString("rawOb", "");
            Metar prev = latest.get(icao);
            if (prev == null || m.obsTimeMs > prev.obsTimeMs) {
                latest.put(icao, m);
            }
        }

        Metar best = null;
        double bestKm = Double.MAX_VALUE;
        for (Metar m : latest.values()) {
            if (Double.isNaN(m.lat) || Double.isNaN(m.lon)) {
                continue;
            }
            double km = distanceKm(lat, lon, m.lat, m.lon);
            if (km < bestKm) {
                bestKm = km;
                best = m;
            }
        }
        if (best != null) {
            best.distanceKm = bestKm;
        }
        return best;
    }

    private static String cloudsOf(JSONArray clouds) {
        if (clouds == null || clouds.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < clouds.length(); i++) {
            JSONObject c = clouds.optJSONObject(i);
            if (c == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            String cover = c.optString("cover", "");
            sb.append(cover.isEmpty() ? "—" : cover);
            double baseFt = c.optDouble("base", -1);
            if (baseFt > 0) {
                sb.append(' ').append(Math.round(baseFt * 0.3048)).append('м');
            }
        }
        return sb.toString();
    }

    private static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Резервный источник погоды: Open-Meteo forecast API. */
    public static String openMeteoUrl(double lat, double lon) {
        return String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,"
                        + "wind_direction_10m,pressure_msl,weather_code"
                        + "&hourly=temperature_2m,weather_code"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                        + "&forecast_days=5&timezone=auto&wind_speed_unit=ms", lat, lon);
    }

    /** Разбор ответа Open-Meteo в структуру Forecast. */
    public static Forecast parseOpenMeteo(String json, boolean isDay) throws JSONException {
        JSONObject root = new JSONObject(json);
        Forecast out = new Forecast();

        JSONObject cur = root.getJSONObject("current");
        Current c = out.current;
        c.temp = cur.optDouble("temperature_2m", Double.NaN);
        c.humidity = cur.optDouble("relative_humidity_2m", Double.NaN);
        c.wind = cur.optDouble("wind_speed_10m", Double.NaN);
        c.windDir = cur.optDouble("wind_direction_10m", Double.NaN);
        c.pressure = cur.optDouble("pressure_msl", Double.NaN);
        c.symbol = wmoToSymbol(cur.optInt("weather_code", 3), isDay);

        JSONObject daily = root.getJSONObject("daily");
        JSONArray times = daily.getJSONArray("time");
        JSONArray wc = daily.getJSONArray("weather_code");
        JSONArray hi = daily.getJSONArray("temperature_2m_max");
        JSONArray lo = daily.getJSONArray("temperature_2m_min");
        int n = Math.min(5, times.length());
        for (int i = 0; i < n; i++) {
            Day d = new Day();
            d.dateIso = times.getString(i);
            d.hi = hi.getDouble(i);
            d.lo = lo.getDouble(i);
            d.symbol = wmoToSymbol(wc.getInt(i), true);
            out.days.add(d);
        }

        // Почасовой прогноз: начинаем с текущего часа (время уже в поясе места)
        JSONObject hourly = root.optJSONObject("hourly");
        if (hourly != null) {
            JSONArray hTimes = hourly.optJSONArray("time");
            JSONArray hTemp = hourly.optJSONArray("temperature_2m");
            JSONArray hCode = hourly.optJSONArray("weather_code");
            if (hTimes != null && hTemp != null && hCode != null) {
                String nowHour = cur.optString("time", "");
                if (nowHour.length() >= 13) {
                    nowHour = nowHour.substring(0, 13); // "2026-11-30T09"
                }
                int start = 0;
                for (int i = 0; i < hTimes.length(); i++) {
                    String t = hTimes.getString(i);
                    if (t.length() >= 13 && t.substring(0, 13).equals(nowHour)) {
                        start = i;
                        break;
                    }
                }
                for (int i = start; i < hTimes.length() && out.hours.size() < 12; i++) {
                    String t = hTimes.getString(i);
                    if (t.length() < 16) {
                        continue;
                    }
                    String label = t.substring(11, 16);
                    int hh;
                    try {
                        hh = Integer.parseInt(label.substring(0, 2));
                    } catch (Exception e) {
                        hh = 12;
                    }
                    Hour h = new Hour();
                    h.label = label;
                    h.hourOfDay = hh;
                    h.temp = hTemp.optDouble(i, Double.NaN);
                    h.symbol = wmoToSymbol(hCode.optInt(i, 3), hh >= 6 && hh < 19);
                    out.hours.add(h);
                }
            }
        }
        return out;
    }

    /** Код погоды WMO -> код в стиле met.no (для SymbolMapper). */
    static String wmoToSymbol(int code, boolean day) {
        String sfx = day ? "_day" : "_night";
        if (code == 0) {
            return "clearsky" + sfx;
        }
        if (code == 1) {
            return "fair" + sfx;
        }
        if (code == 2) {
            return "partlycloudy" + sfx;
        }
        if (code == 3) {
            return "cloudy";
        }
        if (code == 45 || code == 48) {
            return "fog";
        }
        if (code == 51 || code == 53 || code == 55) {
            return "lightrain";
        }
        if (code == 56 || code == 57 || code == 66 || code == 67) {
            return "sleet";
        }
        if (code == 61) {
            return "lightrain";
        }
        if (code == 63) {
            return "rain";
        }
        if (code == 65) {
            return "heavyrain";
        }
        if (code == 71 || code == 77) {
            return "lightsnow";
        }
        if (code == 73) {
            return "snow";
        }
        if (code == 75) {
            return "heavysnow";
        }
        if (code == 80 || code == 81) {
            return "rainshowers" + sfx;
        }
        if (code == 82) {
            return "heavyrainshowers";
        }
        if (code == 85 || code == 86) {
            return "snowshowers" + sfx;
        }
        if (code == 95) {
            return "thunderstorm";
        }
        if (code == 96 || code == 99) {
            return "rainshowersandthunder" + sfx;
        }
        return "cloudy";
    }

    /** Поиск города: Open-Meteo geocoding (основной), Nominatim (резерв). */
    public static List<Place> geocode(String query, String userAgent) {
        List<Place> out = new ArrayList<>();
        try {
            String url = GEO_METEO_URL + "?name=" + HttpUtil.enc(query)
                    + "&count=10&language=ru&format=json";
            JSONArray results = new JSONObject(HttpUtil.get(url, userAgent)).optJSONArray("results");
            if (results != null) {
                for (int i = 0; i < results.length(); i++) {
                    JSONObject r = results.getJSONObject(i);
                    Place p = new Place();
                    p.name = r.optString("name", "");
                    p.lat = r.optDouble("latitude", Double.NaN);
                    p.lon = r.optDouble("longitude", Double.NaN);
                    String admin = r.optString("admin1", "");
                    String country = r.optString("country", "");
                    StringBuilder sb = new StringBuilder(p.name);
                    if (!admin.isEmpty() && !admin.equals(p.name)) {
                        sb.append(", ").append(admin);
                    }
                    if (!country.isEmpty()) {
                        sb.append(", ").append(country);
                    }
                    p.display = sb.toString();
                    if (!Double.isNaN(p.lat) && !Double.isNaN(p.lon)) {
                        out.add(p);
                    }
                }
            }
        } catch (Exception ignored) {
            // переходим к Nominatim
        }
        if (out.isEmpty()) {
            try {
                String url = NOMINATIM_URL + "?q=" + HttpUtil.enc(query)
                        + "&format=jsonv2&limit=10&accept-language=ru&addressdetails=0";
                JSONArray arr = new JSONArray(HttpUtil.get(url, userAgent));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject r = arr.getJSONObject(i);
                    Place p = new Place();
                    p.lat = r.optDouble("lat", Double.NaN);
                    p.lon = r.optDouble("lon", Double.NaN);
                    String dn = r.optString("display_name", "");
                    // берём первые два сегмента "улица, город, страна" -> "город, страна"
                    String[] segs = dn.split(",");
                    if (segs.length >= 2) {
                        p.name = segs[0].trim();
                        p.display = segs[0].trim() + ", " + segs[segs.length - 1].trim();
                    } else {
                        p.name = dn.trim();
                        p.display = dn.trim();
                    }
                    if (!Double.isNaN(p.lat) && !Double.isNaN(p.lon) && p.name.isEmpty()) {
                        p.name = "Место " + (i + 1);
                    }
                    if (!Double.isNaN(p.lat) && !Double.isNaN(p.lon)) {
                        out.add(p);
                    }
                }
            } catch (Exception ignored2) {
                // оба сервиса недоступны
            }
        }
        return out;
    }

    /** Обратное геокодирование координат -> название места (Nominatim). */
    public static String reverseGeocode(double lat, double lon, String userAgent) {
        try {
            String url = NOMINATIM_REVERSE_URL + "?lat=" + lat + "&lon=" + lon
                    + "&format=jsonv2&accept-language=ru&zoom=14";
            JSONObject o = new JSONObject(HttpUtil.get(url, userAgent));
            String name = o.optString("name", "");
            if (!name.isEmpty()) {
                return name;
            }
            JSONObject addr = o.optJSONObject("address");
            if (addr != null) {
                String[] keys = {"city", "town", "village", "municipality", "county", "state"};
                for (String k : keys) {
                    String v = addr.optString(k, "");
                    if (!v.isEmpty()) {
                        return v;
                    }
                }
            }
            String dn = o.optString("display_name", "");
            if (!dn.isEmpty()) {
                String[] segs = dn.split(",");
                return segs[0].trim();
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
