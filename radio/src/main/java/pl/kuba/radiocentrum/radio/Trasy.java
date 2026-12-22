package pl.kuba.radiocentrum.radio;

import android.app.Activity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Okienko „Trasy”: obecna jazda i historia z ostatniego miesiąca (start, koniec, km, czas). */
final class Trasy {
    static void show(final Activity a) {
        SimpleDateFormat day = new SimpleDateFormat("EEE dd.MM.yyyy", new Locale("pl", "PL"));
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.ROOT);
        long now = System.currentTimeMillis();

        StringBuilder cur = new StringBuilder("Obecna trasa:\n");
        long ms = Fotoradary.tripMs();
        cur.append(String.format(Locale.US, "%.1f km  ·  %s", Fotoradary.tripM / 1000.0, dur(ms / 60000)));
        if (ms > 0) cur.append("  ·  od ").append(hm.format(new Date(now - ms)));
        if (Fotoradary.maxKmh > 0) cur.append("  ·  maks. ").append(Fotoradary.maxKmh).append(" km/h");

        JSONArray t = Auto.allTrips(a);
        StringBuilder sb = new StringBuilder();
        double sumKm = 0;
        long sumMin = 0;
        int n = 0;
        String lastDay = "";
        for (int i = t.length() - 1; i >= 0; i--) {
            JSONObject e = t.optJSONObject(i);
            if (e == null) continue;
            long st = e.optLong("start"), en = e.optLong("end");
            if (now - en > 31L * 24 * 3600 * 1000) continue;
            String d = day.format(new Date(st));
            if (!d.equals(lastDay)) {
                sb.append(sb.length() > 0 ? "\n" : "").append("📅 ").append(d).append("\n");
                lastDay = d;
            }
            sb.append("   ").append(hm.format(new Date(st))).append(" → ").append(hm.format(new Date(en)));
            String endDay = day.format(new Date(en));
            if (!endDay.equals(d)) sb.append(" (").append(endDay).append(")");
            sb.append(String.format(Locale.US, "   ·   %.1f km   ·   %s", e.optDouble("km"), dur(e.optLong("min"))));
            if (e.optInt("max") > 0) sb.append("   ·   maks. ").append(e.optInt("max")).append(" km/h");
            sb.append("\n");
            sumKm += e.optDouble("km");
            sumMin += e.optLong("min");
            n++;
        }
        Okno o = new Okno(a, "🛣 Trasy – ostatni miesiąc", null);
        o.message(cur.toString(), 20);
        if (n == 0) {
            o.message("Historia jest jeszcze pusta. Każda jazda zapisze się sama po zgaszeniu silnika "
                    + "(start i koniec, kilometry, czas). Historia trzyma ostatnie 31 dni.", 18);
        } else {
            o.message(String.format(Locale.US, "Razem: %d tras  ·  %.1f km  ·  %s", n, sumKm, dur(sumMin)), 19);
            o.message(sb.toString().trim(), 17);
        }
        o.row(o.btn("🔄 Wyzeruj obecną trasę", 0xFF6D4C41, true, () -> {
            Fotoradary.resetTrip();
            android.widget.Toast.makeText(a, "Trasa wyzerowana", android.widget.Toast.LENGTH_SHORT).show();
        }));
        o.cancel("✖ Zamknij");
        o.show();
    }

    private static String dur(long min) {
        return min >= 60 ? (min / 60) + " h " + (min % 60) + " min" : min + " min";
    }

    private Trasy() {
    }
}
