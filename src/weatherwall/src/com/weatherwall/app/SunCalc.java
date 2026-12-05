package com.weatherwall.app;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Локальный расчёт восхода/заката (алгоритм Meeus/NOAA "sunrise equation").
 * Резервный вариант на случай, если запрос к api.met.no не удался.
 * Точность ~±10 минут против api.met.no (проверено: Москва 29.11 — 08:31/16:04 vs 08:31/16:03).
 */
public final class SunCalc {

    private static final double RAD = Math.PI / 180.0;

    private SunCalc() {
    }

    /**
     * @param lat     широта, градусы
     * @param lonEast восточная долгота, градусы
     * @param tz      часовой пояс, в котором надо показать результат (место, не планшет)
     * @param day     дата, для которой нужен расчёт (важен день; время игнорируется)
     * @return массив из двух строк "ЧЧ:мм" (восход, закат); элемент null для полярного дня/ночи
     */
    public static String[] sunriseSunset(double lat, double lonEast, TimeZone tz, Calendar day) {
        // Формула NOAA ожидает юлианскую дату 12:00 UTC этой календарной даты.
        // Раньше здесь брался полдень в tz, из-за чего результат «сдвигался» на
        // часовой пояс и выглядел как UTC. Пояс нужен только при выводе (fmt).
        Calendar noon = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        noon.clear();
        noon.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH),
                12, 0, 0);
        double jd = noon.getTimeInMillis() / 86400000.0 + 2440587.5;

        double n = jd - 2451545.0;              // дни с эпохи J2000
        double Js = n - lonEast / 360.0;        // средний солнечный полдень (восточная долгота — раньше)

        double M = normDeg(357.5291 + 0.98560028 * Js);
        double C = 1.9148 * Math.sin(M * RAD)
                + 0.02 * Math.sin(2 * M * RAD)
                + 0.0003 * Math.sin(3 * M * RAD);
        double lam = normDeg(M + C + 102.9372 + 180.0);
        double Jt = 2451545.0 + Js + 0.0053 * Math.sin(M * RAD) - 0.0069 * Math.sin(2 * lam * RAD);

        double decl = Math.asin(Math.sin(lam * RAD) * Math.sin(23.4397 * RAD));
        double cosW = (Math.sin(-0.833 * RAD) - Math.sin(lat * RAD) * Math.sin(decl))
                / (Math.cos(lat * RAD) * Math.cos(decl));
        if (cosW > 1.0 || cosW < -1.0) {
            return new String[]{null, null};    // полярный день или полярная ночь
        }
        double w = Math.acos(cosW) / RAD;       // часовой угол, градусы

        String rise = fmt(Jt - w / 360.0, tz);
        String set = fmt(Jt + w / 360.0, tz);
        return new String[]{rise, set};
    }

    /** JD -> "ЧЧ:мм" в заданном поясе. */
    private static String fmt(double jd, TimeZone tz) {
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis((long) ((jd - 2440587.5) * 86400000.0));
        return String.format(java.util.Locale.US, "%02d:%02d",
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    private static double normDeg(double v) {
        v = v % 360.0;
        if (v < 0) {
            v += 360.0;
        }
        return v;
    }
}
