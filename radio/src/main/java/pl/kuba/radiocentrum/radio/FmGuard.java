package pl.kuba.radiocentrum.radio;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Yanosik (albo inna aplikacja) mówi komunikat → fabryczne radio FM się wycisza i samo już nie wraca.
 * Pilnujemy tego: gdy podczas grania radia odezwie się inna aplikacja, a po jej komunikacie radio milczy,
 * wznawiamy je (najpierw klawiszem „Play”, a jeśli to nie pomoże – uruchamiając radio FM i wracając na ekran).
 */
final class FmGuard {
    private FmGuard() {
    }

    private static final Handler h = new Handler(Looper.getMainLooper());
    private static final Pattern PIID = Pattern.compile("piid:(\\d+)");
    private static final Pattern UID = Pattern.compile("u/pid:(\\d+)");

    private static Context app;
    private static AudioManager am;
    private static long lastMusicAt;          // kiedy ostatnio coś grało (radio)
    private static Set<Integer> prev = new HashSet<>();
    private static final Set<Integer> intruders = new HashSet<>();
    private static boolean interrupted;
    private static long resumedAt;

    static void start(Context c) {
        if (app != null || Build.VERSION.SDK_INT < 26) return;
        app = c.getApplicationContext();
        am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            am.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    changed(configs);
                }
            }, h);
        } catch (Exception e) {
            AccWatch.log("Pilnowanie radia: nie działa (" + e.getClass().getSimpleName() + ")");
            return;
        }
        h.post(poll);
    }

    /** Co 1 s: czy radio gra. */
    private static final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try {
                if (am.isMusicActive()) lastMusicAt = SystemClock.elapsedRealtime();
            } catch (Exception ignored) {
            }
            h.postDelayed(this, 1000);
        }
    };

    private static int piid(AudioPlaybackConfiguration c) {
        Matcher m = PIID.matcher(String.valueOf(c));
        return m.find() ? Integer.parseInt(m.group(1)) : c.hashCode();
    }

    private static void changed(List<AudioPlaybackConfiguration> configs) {
        if (!Prefs.fmAuto(app)) return;
        long now = SystemClock.elapsedRealtime();
        Set<Integer> cur = new HashSet<>();
        StringBuilder who = new StringBuilder();
        for (AudioPlaybackConfiguration c : configs) {
            int id = piid(c);
            cur.add(id);
            if (!prev.contains(id)) {
                int usage = c.getAudioAttributes() == null ? -1 : c.getAudioAttributes().getUsage();
                who.append(usage).append(' ');
                // nowy dźwięk, gdy przed chwilą grało radio → może je wyciszyć (nasze piknięcia/głos biegów pomijamy)
                Matcher mu = UID.matcher(String.valueOf(c));
                boolean mine = mu.find() && Integer.parseInt(mu.group(1)) == android.os.Process.myUid();
                if (!mine && now - lastMusicAt < 3000) intruders.add(id);
            }
        }
        prev = cur;
        if (!intruders.isEmpty() && !interrupted) {
            interrupted = true;
            AccWatch.log("Radio: inna aplikacja mówi komunikat (dźwięk " + who.toString().trim() + ") – pilnuję, żeby radio wróciło");
        }
        if (!interrupted) return;
        intruders.retainAll(cur);
        if (!intruders.isEmpty()) return;
        // komunikat się skończył – za chwilę sprawdź, czy radio gra dalej
        interrupted = false;
        h.removeCallbacks(check);
        h.postDelayed(check, 2500);
    }

    private static boolean busy() {
        int mode = am.getMode();
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                || mode == AudioManager.MODE_RINGTONE;
    }

    private static final Runnable check = () -> {
        if (am.isMusicActive() || busy() || !intruders.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - resumedAt < 8000) return;
        resumedAt = now;
        AccWatch.log("Radio: po komunikacie radio milczy – wznawiam (klawisz Play)");
        try {
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY));
        } catch (Exception ignored) {
        }
        h.postDelayed(FmGuard::relaunch, 2000);
    };

    /** Klawisz nie pomógł – uruchom radio FM i wróć tam, gdzie byłeś (Pulpit albo Yanosik). */
    private static void relaunch() {
        if (am.isMusicActive() || busy()) {
            AccWatch.log("Radio: gra dalej ✔");
            return;
        }
        ComponentName cn = AutoStart.radioApp(app);
        if (cn == null) return;
        final boolean onPulpit = MainActivity.pulpitOnTop();
        final boolean onYan = Boolean.TRUE.equals(YanRadio.yanOnTop());
        if (MainActivity.inSplit()) return; // radio FM rozwaliłoby podzielony ekran
        AccWatch.log("Radio: włączam radio FM ponownie" + (onYan ? " i wracam do Yanosika" : " i wracam na Pulpit"));
        if (!AutoStart.launch(app, cn)) return;
        h.postDelayed(() -> {
            if (onYan && !onPulpit) YanRadio.launchNow(app);
            else AutoStart.backToPulpit(app);
        }, 2500);
    }
}
