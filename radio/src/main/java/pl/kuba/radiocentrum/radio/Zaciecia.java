package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Strażnik zacięć: co 1 s sprawdza, czy ekran radia (główny wątek) odpowiada. Gdy nie odpowiada
 * dłużej niż 3 s, zapisuje, CO dokładnie go trzyma (stos wywołań) – trafia to do diagnostyki.
 */
final class Zaciecia {
    private static volatile long pong;
    private static File file;
    private static boolean started;

    static synchronized void start(Context c) {
        if (started) return;
        started = true;
        file = new File(c.getFilesDir(), "zaciecia.txt");
        final Handler main = new Handler(Looper.getMainLooper());
        pong = SystemClock.uptimeMillis();
        Thread t = new Thread(() -> {
            long reported = 0;
            while (true) {
                main.post(() -> pong = SystemClock.uptimeMillis());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
                long late = SystemClock.uptimeMillis() - pong;
                if (late > 3000 && pong != reported) {
                    reported = pong;
                    save(late, Looper.getMainLooper().getThread().getStackTrace());
                }
            }
        }, "rc-straznik");
        t.setDaemon(true);
        t.start();
    }

    private static void save(long late, StackTraceElement[] st) {
        StringBuilder sb = new StringBuilder();
        sb.append(new SimpleDateFormat("dd.MM HH:mm:ss", Locale.ROOT).format(new Date()))
                .append(" – ekran radia nie odpowiada od ").append(late / 1000).append(" s. Trzyma go:\n");
        int n = 0;
        for (StackTraceElement e : st) {
            sb.append("    ").append(e).append('\n');
            if (++n >= 30) break;
        }
        AccWatch.log("⚠ Zacięcie ekranu radia (" + late / 1000 + " s): "
                + (st.length > 0 ? st[0] + (st.length > 1 ? " ← " + st[1] : "") : "?"));
        try {
            String old = read();
            if (old.length() > 40000) old = old.substring(old.length() - 30000);
            try (FileOutputStream o = new FileOutputStream(file)) {
                o.write((old + sb + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    static String read() {
        try {
            if (file == null || !file.exists()) return "";
            byte[] b = new byte[(int) file.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                int off = 0, r;
                while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
            }
            return new String(b, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    static String read(Context c) {
        if (file == null) file = new File(c.getFilesDir(), "zaciecia.txt");
        String s = read();
        return s.isEmpty() ? "(brak zacięć zapisanych przez strażnika)\n" : s;
    }
}
