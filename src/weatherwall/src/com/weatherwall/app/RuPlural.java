package com.weatherwall.app;

import android.content.Context;

/** Русские склонения для чисел (пока только «час»). */
public final class RuPlural {

    private RuPlural() {
    }

    public static String hour(Context c, int hour) {
        int mod100 = hour % 100;
        if (mod100 >= 11 && mod100 <= 14) {
            return c.getString(R.string.hour_unit_many);
        }
        int mod10 = hour % 10;
        if (mod10 == 1) {
            return c.getString(R.string.hour_unit_one);
        }
        if (mod10 >= 2 && mod10 <= 4) {
            return c.getString(R.string.hour_unit_few);
        }
        return c.getString(R.string.hour_unit_many);
    }
}
