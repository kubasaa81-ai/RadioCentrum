package pl.kuba.radiocentrum.radio;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Gdy aplikacja się wywali – zapisuje opis błędu do Pobranych w radiu
 * (RadioCentrum-blad-RRRRMMDD-GGMMSS.txt). Plik można pobrać telefonem i wysłać do sprawdzenia.
 */
final class Bledy {
    private Bledy() {
    }

    private static boolean on;

    static synchronized void install() {
        if (on) return;
        on = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                File dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                dir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
                try (PrintWriter w = new PrintWriter(new FileWriter(new File(dir, "RadioCentrum-blad-" + ts + ".txt")))) {
                    w.println("Radio Centrum – błąd " + ts + " (wątek: " + t.getName() + ")");
                    w.println("Wersja Androida: " + android.os.Build.VERSION.SDK_INT + ", model: " + android.os.Build.MODEL);
                    w.println();
                    e.printStackTrace(w);
                }
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }
}
