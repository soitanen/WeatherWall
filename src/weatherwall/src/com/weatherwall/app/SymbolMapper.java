package com.weatherwall.app;

/**
 * Сопоставление кодов погоды met.no (symbol_code) с иконкой и русским описанием.
 * Примеры кодов: clearsky_day, fair_night, partlycloudy_day, cloudy, fog,
 * lightrain, rain, heavyrain, rainshowers_day, lightsnow, sleetshowers_day,
 * thunderstorm, rainshowersandthunder_day и т.д.
 */
public final class SymbolMapper {

    private SymbolMapper() {
    }

    /** Есть ли в коде признак ночи. */
    public static boolean isNight(String code) {
        return code != null && code.endsWith("_night");
    }

    /** Векторная иконка для кода погоды. */
    public static int iconFor(String code) {
        if (code == null) {
            return R.drawable.ic_cloudy;
        }
        boolean night = isNight(code);
        String c = code.toLowerCase();

        if (c.contains("thunder")) {
            return R.drawable.ic_thunder;
        }
        if (c.contains("sleet")) {
            return R.drawable.ic_sleet;
        }
        if (c.contains("snowshowers")) {
            return night ? R.drawable.ic_rainshowers_night : R.drawable.ic_snowshowers;
        }
        if (c.contains("snow")) {
            return R.drawable.ic_snow;
        }
        if (c.contains("rainshowers")) {
            return night ? R.drawable.ic_rainshowers_night : R.drawable.ic_rainshowers;
        }
        if (c.contains("rain")) {
            if (c.startsWith("light")) {
                return R.drawable.ic_lightrain;
            }
            if (c.startsWith("heavy")) {
                return R.drawable.ic_heavyrain;
            }
            return R.drawable.ic_rain;
        }
        if (c.contains("fog")) {
            return R.drawable.ic_fog;
        }
        if (c.contains("partlycloudy")) {
            return night ? R.drawable.ic_partly_night : R.drawable.ic_partly;
        }
        if (c.contains("clearsky")) {
            return night ? R.drawable.ic_clear_night : R.drawable.ic_clear_day;
        }
        if (c.contains("fair")) {
            return night ? R.drawable.ic_fair_night : R.drawable.ic_fair;
        }
        if (c.contains("cloudy")) {
            return R.drawable.ic_cloudy;
        }
        return R.drawable.ic_cloudy;
    }

    /** Короткое русское описание погоды. */
    public static String descFor(String code) {
        if (code == null) {
            return "";
        }
        String c = code.toLowerCase();
        boolean light = c.startsWith("light");
        boolean heavy = c.startsWith("heavy");

        if (c.contains("thunder")) {
            return "Гроза";
        }
        if (c.contains("sleet")) {
            if (c.contains("showers")) {
                return "Мокрый снег с дождём";
            }
            return heavy ? "Сильный мокрый снег"
                    : light ? "Небольшой мокрый снег" : "Мокрый снег";
        }
        if (c.contains("snow")) {
            if (c.contains("showers")) {
                return "Снегопад";
            }
            return heavy ? "Сильный снег" : light ? "Небольшой снег" : "Снег";
        }
        if (c.contains("rain")) {
            if (c.contains("showers")) {
                return heavy ? "Сильный ливень" : "Ливень";
            }
            return heavy ? "Сильный дождь" : light ? "Небольшой дождь" : "Дождь";
        }
        if (c.contains("fog")) {
            return "Туман";
        }
        if (c.contains("partlycloudy")) {
            return "Переменная облачность";
        }
        if (c.contains("clearsky")) {
            return "Ясно";
        }
        if (c.contains("fair")) {
            return "Малооблачно";
        }
        if (c.contains("cloudy")) {
            return "Облачно";
        }
        return "Облачно";
    }

    /** Румб по градусам направления ветра. */
    public static String windDirRu(double deg) {
        String[] dirs = {"С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ"};
        if (Double.isNaN(deg) || Double.isInfinite(deg)) {
            return "";
        }
        int idx = (int) Math.floor(((deg + 22.5) % 360) / 45.0);
        if (idx < 0) {
            idx += 8;
        }
        if (idx > 7) {
            idx = 7;
        }
        return dirs[idx];
    }
}
