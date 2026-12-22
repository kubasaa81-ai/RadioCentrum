package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Stały dziennik CAN: każda ZMIENIONA ramka (bez identycznych powtórek) z godziną, do pliku dziennego
 * Pobrane/CAN-dziennik-RRRRMMDD.txt. Zapis paczkami co 5 s w tle, pliki starsze niż 31 dni są kasowane.
 */
final class CanDziennik {
    static volatile boolean on;
    private static final List<String> buf = new ArrayList<>();
    private static boolean scheduled;
    private static final long MAX_DAY = 30L * 1024 * 1024; // najwyżej 30 MB na dzień

    static void load(Context c) {
        on = c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("canJournal", false);
        Bg.h().post(() -> { // pliki z v211 leżały w podfolderze – przenieś je do Pobranych
            try {
                File old = new File(dir(), "RadioCentrum-CAN");
                File[] fs = old.listFiles();
                if (fs != null) for (File f : fs) f.renameTo(new File(dir(), f.getName()));
                old.delete();
            } catch (Exception ignored) {
            }
        });
    }

    static void set(Context c, boolean v) {
        on = v;
        c.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("canJournal", v).apply();
        add("===== dziennik " + (v ? "WŁĄCZONY" : "WYŁĄCZONY") + " =====");
        if (!v) flush();
    }

    static File dir() {
        // prosto w Pobranych (bez podfolderu) – tak jest widoczny w „Pliki w radiu” na telefonie
        return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
    }

    /** Zmieniona ramka (wywoływane z CanBus). */
    static void frame(String hex) {
        if (!on) return;
        add(hex);
    }

    /** Zdarzenie opisowe, np. zapłon, tankowanie. */
    static void note(String text) {
        if (!on) return;
        add("# " + text);
    }

    private static void add(String s) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date()) + "  " + s;
        synchronized (buf) {
            buf.add(line);
            if (buf.size() > 20000) buf.remove(0);
            if (!scheduled) {
                scheduled = true;
                Bg.h().postDelayed(CanDziennik::flush, 5000);
            }
        }
    }

    static void flush() {
        List<String> out;
        synchronized (buf) {
            scheduled = false;
            if (buf.isEmpty()) return;
            out = new ArrayList<>(buf);
            buf.clear();
        }
        try {
            File d = dir();
            d.mkdirs();
            File f = new File(d, "CAN-dziennik-" + new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date()) + ".txt");
            if (f.length() > MAX_DAY) return;
            boolean fresh = !f.exists();
            StringBuilder sb = new StringBuilder();
            if (fresh) {
                sb.append("Radio Centrum – dziennik CAN (tylko zmiany ramek, bez powtórek)\n")
                        .append("Godzina  ramka (2E | rodzaj | długość | dane… | suma)\n\n");
                cleanup(d);
            }
            for (String l : out) sb.append(l).append('\n');
            try (FileOutputStream o = new FileOutputStream(f, true)) {
                o.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            AccWatch.log("Dziennik CAN: nie da się zapisać (" + e.getMessage() + ")");
        }
    }

    private static void cleanup(File d) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        long cut = System.currentTimeMillis() - 31L * 24 * 3600 * 1000;
        for (File f : fs) if (f.getName().startsWith("CAN-dziennik-") && f.lastModified() < cut) f.delete();
    }

    /** Opis do okienka: ile plików i jak duże. */
    static String info() {
        File[] fs = dir().listFiles();
        long sum = 0;
        int n = 0;
        if (fs != null) for (File f : fs) if (f.getName().startsWith("CAN-dziennik-")) {
            sum += f.length();
            n++;
        }
        return (on ? "🔴 Dziennik CAN nagrywa (każda zmiana ramki, z godziną). " : "Dziennik CAN wyłączony. ")
                + "Plików: " + n + ", razem " + (sum / 1024) + " KB – Pobrane, pliki CAN-dziennik-…";
    }

    private CanDziennik() {
    }
}
