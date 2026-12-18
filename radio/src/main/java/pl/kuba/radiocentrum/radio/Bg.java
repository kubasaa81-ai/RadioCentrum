package pl.kuba.radiocentrum.radio;

import android.os.Handler;
import android.os.HandlerThread;

/** Wątek w tle na sprawdzanie co sekundę, ustawienia systemu i zdjęcia ekranu – nic z tego nie blokuje ekranu radia. */
final class Bg {
    private static Handler h;

    static synchronized Handler h() {
        if (h == null) {
            HandlerThread t = new HandlerThread("rc-tlo");
            t.start();
            h = new Handler(t.getLooper());
        }
        return h;
    }

    private Bg() {
    }
}
