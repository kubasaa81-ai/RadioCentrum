package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Rozpoznawanie biegu z prędkości (CAN) i obrotów: na każdym biegu km/h na 1000 obr/min jest stałe.
 * Podpowiedzi: „⬆ wrzuć N” przy wysokich obrotach (nie na najwyższym biegu)
 * i „⬇ redukuj na N” przy zbyt niskich. Przełożenia dopasowują się same podczas jazdy.
 */
final class Biegi {
    private Biegi() {
    }

    /** km/h przy 1000 obr/min dla biegów 1–6 – zmierzone w Touranie Kuby (6. bieg szacowany). */
    private static final double[] DEF = {8.5, 15.4, 21.9, 28.8, 36.3, 44.0};
    private static final int VER = 2; // zmiana wersji = wyrzuć stare, źle dopasowane przełożenia
    private static double[] ratio;
    private static Context ctx;
    private static long savedAt;

    static volatile int gear;      // aktualny bieg (0 = nie wiadomo / sprzęgło / luz)
    private static int candGear, candCnt;
    private static int upHinted = -1, downHinted = -1;
    private static long downAt, upAt;
    private static long lowSince, saidAt;
    static volatile int upCount, downCount;
    static volatile String last = "jeszcze nie było";
    /** Ostatni stosunek km/h na 1000 obr/min (do podglądu na Pulpicie, gdy bieg nierozpoznany). */
    static volatile double lastR;
    private static long logAt;

    private static void init(Context c) {
        if (ratio != null) return;
        ctx = c.getApplicationContext();
        SharedPreferences p = ctx.getSharedPreferences("rc_gears", Context.MODE_PRIVATE);
        ratio = new double[6];
        boolean old = p.getInt("ver", 1) != VER;
        for (int i = 0; i < 6; i++) ratio[i] = old ? DEF[i] : p.getFloat("r" + i, (float) DEF[i]);
        if (old) p.edit().putInt("ver", VER).apply();
    }

    private static void save() {
        long t = android.os.SystemClock.elapsedRealtime();
        if (ctx == null || t - savedAt < 30000) return;
        savedAt = t;
        SharedPreferences.Editor ed = ctx.getSharedPreferences("rc_gears", Context.MODE_PRIVATE).edit();
        for (int i = 0; i < 6; i++) ed.putFloat("r" + i, (float) ratio[i]);
        ed.apply();
    }

    /** Wołane przy każdym odczycie obrotów (ok. 2–3 razy na sekundę). */
    static void onRpm(Context c, int rpm) {
        if (c == null) return;
        init(c);
        int up = Prefs.shiftRpm(c);
        int spd = Auto.speed();
        // poniżej 950 obr/min to bieg jałowy: sprzęgło wciśnięte albo luz – wtedy biegu nie da się policzyć
        if (rpm < 950 || spd < 5 || !Auto.canSpeedFresh()) {
            gear = 0;
            candCnt = 0;
            lowSince = 0;
            return;
        }
        double r = Auto.canKmh / rpm * 1000.0;
        // najbliższy bieg w granicach ±9%
        int g = 0;
        double best = 0.09;
        for (int i = 0; i < 6; i++) {
            double d = Math.abs(r / ratio[i] - 1);
            if (d < best) {
                best = d;
                g = i + 1;
            }
        }
        lastR = r;
        if (g == candGear) candCnt++;
        else {
            candGear = g;
            candCnt = 1;
        }
        if (candCnt < 2) return;             // ten sam bieg 2 odczyty z rzędu
        if (g != gear) {
            gear = g;
            upHinted = -1;                   // nowy bieg – można znowu podpowiedzieć
            downHinted = -1;
            lowSince = 0;
        }
        if (g == 0) return;
        if (candCnt >= 4) {                  // stabilna jazda – dopasuj przełożenie
            double nr = ratio[g - 1] * 0.97 + r * 0.03;
            double d0 = DEF[g - 1];
            ratio[g - 1] = Math.max(d0 * 0.95, Math.min(d0 * 1.05, nr)); // nie odjeżdża dalej niż ±5% od zmierzonego
            save();
        }
        if (up <= 0) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - saidAt < 2500) return;

        // ⬆ wyższy: obroty ≥ próg, nie najwyższy bieg, po zmianie obroty nie spadną poniżej 1250 – raz na bieg
        // wyższy bieg: podpowiedz, a jeśli dalej jedziesz na tym samym biegu na wysokich obrotach – powtórz co 8 s
        if ((upHinted != g || now - upAt >= 8000) && g < 6 && rpm >= up && rpm * ratio[g - 1] / ratio[g] >= 1250) {
            upHinted = g;
            upAt = now;
            hint(c, true, g, g + 1, rpm);
            return;
        }
        // ⬇ niższy: obroty < 1200 przez 1 s, prędkość ≥ 15 km/h.
        // Zawsze o jeden bieg w dół (np. z 4 na 3) – po redukcji, jeśli obroty dalej za niskie, podpowie kolejny.
        // Jeśli nie zredukujesz, przypomina co 8 s.
        if (g > 1 && rpm < 1200 && spd >= 15) {
            int t = g - 1;
            if (rpm * ratio[g - 1] / ratio[t - 1] > 3000) t = 0; // po redukcji za wysokie obroty – nie podpowiadaj
            if (t < 2) t = 0; // na „jedynkę” nie podpowiadamy – przy toczeniu się na dwójce to tylko przeszkadza
            if (t == 0) {
                lowSince = 0;
                return;
            }
            if (lowSince == 0) lowSince = now;
            else if (now - lowSince >= 1000 && (downHinted != g || now - downAt >= 8000)) {
                downHinted = g;
                downAt = now;
                hint(c, false, g, t, rpm);
            }
        } else {
            lowSince = 0;
        }
    }

    private static void hint(Context c, boolean upShift, int from, int to, int rpm) {
        saidAt = android.os.SystemClock.elapsedRealtime();
        lowSince = 0;
        if (upShift) upCount++;
        else downCount++;
        last = (upShift ? "⬆ " : "⬇ ") + from + "→" + to + " przy " + rpm + " obr/min";
        Popup.showAlert(c, "shift", (upShift ? "UP|" : "DOWN|") + to + "|" + from + "|" + rpm, -1);
    }

    static String info() {
        StringBuilder sb = new StringBuilder("Bieg: ").append(gear == 0 ? "–" : String.valueOf(gear))
                .append(" · podpowiedzi ⬆").append(upCount).append(" ⬇").append(downCount)
                .append(" (ostatnio ").append(last).append(")\nPrzełożenia km/h na 1000 obr:");
        if (ratio != null) for (int i = 0; i < 6; i++) sb.append(String.format(Locale.US, " %d:%.1f", i + 1, ratio[i]));
        return sb.toString();
    }
}
