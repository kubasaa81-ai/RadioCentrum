package pl.kuba.radiocentrum.radio;

import android.content.Context;

import java.util.HashSet;
import java.util.Set;

final class Prefs {
    private Prefs() {
    }

    static String code(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getString("code", "");
    }

    static boolean autoRead(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("autoRead", true);
    }

    static void setAutoRead(Context c, boolean v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("autoRead", v).apply();
    }

    static int voiceMode(Context c) {
        int v = c.getSharedPreferences("rc", Context.MODE_PRIVATE).getInt("voice", 2);
        return v < 0 || v > 3 ? 2 : v;
    }

    static void setVoiceMode(Context c, int v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putInt("voice", v).apply();
    }

    static String lightKey(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getString("lightKey", null);
    }

    static String lightOn(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getString("lightOn", null);
    }

    static void setLight(Context c, String key, String onValue) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit()
                .putString("lightKey", key).putString("lightOn", onValue).apply();
    }

    static Set<String> favs(Context c) {
        return new HashSet<>(c.getSharedPreferences("rc", Context.MODE_PRIVATE)
                .getStringSet("favs", new HashSet<>()));
    }

    static void setFavs(Context c, Set<String> s) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putStringSet("favs", s).apply();
    }

    static boolean camAlerts(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("camAlerts2", false) /* domyślnie wyłączone – ostrzega Yanosik */;
    }

    static void setCamAlerts(Context c, boolean v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("camAlerts2", v).apply();
    }

    static boolean aaAuto(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("aaAuto", true);
    }

    static void setAaAuto(Context c, boolean v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("aaAuto", v).apply();
    }

    /** Po starcie radia włącz w tle radio FM. */
    /** Przy starcie: Pulpit po lewej, Yanosik obok (podzielony ekran). */
    static boolean yanSplit(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("yanSplit", true);
    }

    static void setYanSplit(Context c, boolean v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("yanSplit", v).apply();
    }

    /** Co przy starcie radia, po radiu FM: 0 = sam Pulpit, 1 = Waze obok, 2 = Yanosik w tle (okienko nad Pulpitem). */
    static int startExtra(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("rc", Context.MODE_PRIVATE);
        return sp.getInt("startExtra", 2);
    }

    static void setStartExtra(Context c, int v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putInt("startExtra", v)
                .putBoolean("yanSplit", v == 1).apply();
    }

    static String startExtraLabel(int v) {
        return v == 1 ? "Przy starcie: Waze obok" : v == 2 ? "Przy starcie: Yanosik w tle" : "Przy starcie: sam Pulpit";
    }

    static boolean fmAuto(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("fmAuto", true);
    }

    static void setFmAuto(Context c, boolean v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("fmAuto", v).apply();
    }

    static int aaDelay(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getInt("aaDelay", 25);
    }

    static void setAaDelay(Context c, int v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putInt("aaDelay", v).apply();
    }

    static void setCode(Context c, String code) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putString("code", code).apply();
    }

    /** Odbiór danych z CAN (druga lista słuchaczy – obok fabrycznej aplikacji). */
    static volatile boolean canOnCached;

    static boolean canOn(Context c) {
        boolean v = c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("canOn", false);
        canOnCached = v;
        return v;
    }

    static void setCanOn(Context c, boolean v) {
        canOnCached = v;
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("canOn", v).apply();
    }

    /** Podpowiedź „zmień bieg na wyższy” po przekroczeniu progu obrotów (0 = wyłączona). */
    static final int[] SHIFT_RPM = {0, 1800, 1900, 2000, 2200, 2500};

    static int shiftRpm(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getInt("shiftRpm", 2000);
    }

    static void setShiftRpm(Context c, int v) {
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putInt("shiftRpm", v).apply();
    }
}
