package com.weatherwall.app;

import android.content.Context;
import android.content.SharedPreferences;

/** Простое хранилище настроек: координаты, название места, флаг принудительного обновления. */
public class Prefs {

    private static final String FILE = "weatherwall";
    private static final String K_LAT = "lat_bits";
    private static final String K_LON = "lon_bits";
    private static final String K_NAME = "place_name";
    private static final String K_FORCE = "force_refresh_ms";
    private static final String K_TZ = "location_tz";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean hasLocation(Context c) {
        return sp(c).contains(K_LAT) && sp(c).contains(K_LON);
    }

    public static double getLat(Context c) {
        return Double.longBitsToDouble(sp(c).getLong(K_LAT, 0L));
    }

    public static double getLon(Context c) {
        return Double.longBitsToDouble(sp(c).getLong(K_LON, 0L));
    }

    public static String getName(Context c) {
        return sp(c).getString(K_NAME, "");
    }

    public static void setLocation(Context c, double lat, double lon, String name) {
        sp(c).edit()
                .putLong(K_LAT, Double.doubleToRawLongBits(lat))
                .putLong(K_LON, Double.doubleToRawLongBits(lon))
                .putString(K_NAME, name == null ? "" : name)
                .remove(K_TZ)   // город сменился — старый пояс больше не годится
                .apply();
    }

    public static void setPlaceName(Context c, String name) {
        sp(c).edit().putString(K_NAME, name == null ? "" : name).apply();
    }

    /** Сохранённый часовой пояс выбранного города (ID TimeZone). */
    public static String getTimeZoneId(Context c) {
        return sp(c).getString(K_TZ, "");
    }

    public static void setTimeZoneId(Context c, String id) {
        sp(c).edit().putString(K_TZ, id == null ? "" : id).apply();
    }

    /** Время последнего принудительного обновления (ставит экран настроек). */
    public static long getForceRefresh(Context c) {
        return sp(c).getLong(K_FORCE, 0L);
    }

    public static void markForceRefresh(Context c) {
        sp(c).edit().putLong(K_FORCE, System.currentTimeMillis()).apply();
    }
}
