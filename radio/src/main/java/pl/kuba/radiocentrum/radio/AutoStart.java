package pl.kuba.radiocentrum.radio;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Locale;

/**
 * Po starcie / wybudzeniu radia: uruchom Android Auto (ZLink), a po kilkunastu sekundach wróć na Pulpit.
 * Android Auto zostaje połączone w tle.
 */
final class AutoStart {
    private AutoStart() {
    }

    static final String[] AA_WORDS = {"zlink", "android auto", "carplay", "autokit", "carlink", "auto link", "phonelink"};
    static final int[] DELAYS = {15, 25, 40, 60, 0}; // 0 = zostań w Android Auto

    private static long lastRun;
    private static final Handler h = new Handler(Looper.getMainLooper());

    /** Zapisana albo wykryta aplikacja Android Auto (np. ZLink5). */
    static ComponentName aaApp(Context c) {
        String f = c.getSharedPreferences("rc", Context.MODE_PRIVATE).getString("role_aa", null);
        if (f != null) {
            ComponentName cn = ComponentName.unflattenFromString(f);
            if (cn != null) return cn;
        }
        PackageManager pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        for (String w : AA_WORDS) {
            for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
                if (ri.activityInfo == null) continue;
                String t = (ri.loadLabel(pm) + " " + ri.activityInfo.packageName).toLowerCase(Locale.ROOT);
                if (t.contains(w)) return new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
            }
        }
        return null;
    }

    static boolean launchAA(Context c) {
        ComponentName cn = aaApp(c);
        if (cn == null) return false;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(cn);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void backToPulpit(Context c) {
        try {
            Intent i = new Intent(c, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            c.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    static final String[] FM_WORDS = {"fmradio", "localradio", "radio", "fm", "tuner"};

    /** Aplikacja radia FM: wybrana w Ustawieniach albo wykryta. */
    static ComponentName radioApp(Context c) {
        String f = c.getSharedPreferences("rc", Context.MODE_PRIVATE).getString("role_radio", null);
        if (f != null) {
            ComponentName cn = ComponentName.unflattenFromString(f);
            if (cn != null) return cn;
        }
        PackageManager pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.addCategory(Intent.CATEGORY_LAUNCHER);
        for (String w : FM_WORDS) {
            for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
                if (ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(c.getPackageName())) continue; // nie my (Radio Centrum)
                String t = (ri.loadLabel(pm) + " " + pkg).toLowerCase(Locale.ROOT);
                if (t.contains(w)) return new ComponentName(pkg, ri.activityInfo.name);
            }
        }
        return null;
    }

    static boolean launch(Context c, ComponentName cn) {
        if (cn == null) return false;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(cn);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Po starcie / wybudzeniu radia: radio FM w tle, ewentualnie Android Auto, na końcu zawsze Pulpit.
     * Pulpit jest pokazywany kilka razy, bo radio samo potrafi przywrócić ostatnią aplikację (np. Mapy).
     */
    static void run(Context c) {
        final Context app = c.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        if (lastRun != 0 && now - lastRun < 60 * 1000) return;
        lastRun = now;
        h.removeCallbacksAndMessages(null);
        backToPulpit(app);
        long t = 3000;
        if (Prefs.fmAuto(app)) {
            h.postDelayed(() -> launch(app, radioApp(app)), t);
            t += 2500;
        }
        long pulpitAt;
        if (Prefs.aaAuto(app) && aaApp(app) != null) {
            h.postDelayed(() -> launchAA(app), t);
            int d = Prefs.aaDelay(app);
            if (d == 0) return; // zostań w Android Auto
            pulpitAt = t + d * 1000L;
        } else {
            pulpitAt = t;
        }
        int extra = Prefs.startExtra(app);
        if (extra == 2 && !YanRadio.startedThisTrip() && YanRadio.pkg(app) != null) {
            // Yanosik w tle: włącz go, a gdy wystartuje – wróć na Pulpit (Yanosik pokaże swoje okienko nad Pulpitem)
            h.postDelayed(() -> YanRadio.launchNow(app), pulpitAt);
            // Yanosik uruchamia się długo i potrafi sam wrócić na wierzch (ekran startowy, GPS) – kilka powrotów
            long[] back = {8000, 14000, 22000, 32000, 45000, 60000};
            for (int k = 0; k < back.length; k++) {
                final int n = k + 1;
                h.postDelayed(() -> Bg.h().post(() -> yanBack(app, n)), pulpitAt + back[k]); // sprawdzanie okien w tle
            }
            return;
        }
        h.postDelayed(() -> backToPulpit(app), pulpitAt);
        h.postDelayed(() -> backToPulpit(app), pulpitAt + 6000);
        h.postDelayed(() -> backToPulpit(app), pulpitAt + 15000);
        if (extra == 1 && YanRadio.installed(app, YanRadio.WAZE)) { // na koniec: Pulpit po lewej, Waze po prawej
            h.postDelayed(() -> YanRadio.splitWith(app, YanRadio.WAZE, "Waze"), pulpitAt + 17000);
        }
    }

    /** Powrót na Pulpit po starcie Yanosika (gdy Pulpit już jest na ekranie – nic nie rób). */
    private static void yanBack(Context app, int n) {
        if (MainActivity.pulpitOnTop()) return; // Pulpit już jest na ekranie
        // pomocnik widzi, że na ekranie nie ma Yanosika (np. sam włączyłeś YouTube) – nie zabieraj go
        if (Boolean.FALSE.equals(YanRadio.yanOnTop())) return;
        AccWatch.log("Start: Yanosik w tle – wracam na Pulpit (" + n + ")");
        backToPulpit(app);
    }

    private static long lastEnsure;

    /**
     * Pulpit na ekranie, a nic nie gra → włącz radio w tle i wróć na Pulpit.
     * Nie w czasie rozmowy, nie zaraz po starcie (tym zajmuje się run), najwyżej raz na 2 min.
     */
    static void ensureRadio(final MainActivity a) {
        final Context app = a.getApplicationContext();
        if (!Prefs.fmAuto(app)) return;
        h.postDelayed(() -> {
            if (!a.homeVisible()) return;
            long now = SystemClock.elapsedRealtime();
            if (lastRun != 0 && now - lastRun < 90 * 1000) return;
            if (lastEnsure != 0 && now - lastEnsure < 120 * 1000) return;
            android.media.AudioManager am = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int mode = am.getMode();
            if (mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_IN_COMMUNICATION
                    || mode == android.media.AudioManager.MODE_RINGTONE) return;
            if (MainActivity.inSplit()) return; // radio FM nie umie dzielić ekranu – zepsułoby Waze obok
            if (am.isMusicActive()) return; // coś gra (radio, muzyka z telefonu, YouTube…)
            ComponentName cn = radioApp(app);
            if (cn == null) return;
            lastEnsure = now;
            AccWatch.log("Pulpit: nic nie gra – włączam radio w tle");
            if (launch(app, cn)) h.postDelayed(() -> backToPulpit(app), 2500);
        }, 3000);
    }

    static String delayLabel(int d) {
        return d == 0 ? "zostań w Android Auto" : "po " + d + " s wróć na Pulpit";
    }
}
