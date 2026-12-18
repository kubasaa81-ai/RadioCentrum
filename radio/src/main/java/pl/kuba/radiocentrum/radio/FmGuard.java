package pl.kuba.radiocentrum.radio;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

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

    private static final Handler h = Bg.h(); // w tle – sprawdzanie co 1 s nie blokuje ekranu
    private static final Pattern PIID = Pattern.compile("piid:(\\d+)");

    private static Context app;
    private static AudioManager am;
    private static long lastMusicAt;          // kiedy ostatnio coś grało (radio)
    private static Set<Integer> prev = new HashSet<>();
    private static final Set<Integer> intruders = new HashSet<>();
    private static boolean interrupted;
    private static long resumedAt;
    private static volatile long ownAt;
    private static volatile String lastMedia = "";
    private static String prevMp, prevMb = "";

    /** Nasz własny dźwięk (głos biegów, piknięcie) – nie traktuj go jak komunikatu Yanosika. */
    static void own() {
        ownAt = SystemClock.elapsedRealtime();
    }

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
                // które źródło gra (ustawienie systemu radia): pilnujemy tylko radia FM, nie YouTube itp.
                String mp = android.provider.Settings.System.getString(app.getContentResolver(), "mediaPkgName");
                if (mp != null && !mp.isEmpty() && !"null".equals(mp) && !mp.equals(prevMp)) lastMedia = mp;
                prevMp = mp;
                // YouTube i inne odtwarzacze widać po „media_button_receiver” (radio FM tam się nie wpisuje)
                String mb = android.provider.Settings.Secure.getString(app.getContentResolver(), "media_button_receiver");
                String mbPkg = mb == null ? "" : mb.split("/")[0].replace(",0", "").trim();
                if (!mbPkg.isEmpty() && !mbPkg.equals(prevMb)) lastMedia = mbPkg;
                prevMb = mbPkg;
                alarmLoud();
            } catch (Exception ignored) {
            }
            h.postDelayed(this, 1000);
        }
    };

    /**
     * Yanosik ustawiony na kanał „Alarmy” → trzymaj sam kanał alarmów na maksimum.
     * Bezpiecznie: jeśli w tym radiu alarm jest połączony z głośnością muzyki (jak powiadomienia),
     * od razu cofamy zmianę i więcej nie próbujemy – radio nie zagra na maksa.
     */
    private static void alarmLoud() {
        android.content.SharedPreferences sp = app.getSharedPreferences("rc", Context.MODE_PRIVATE);
        if (!sp.getBoolean("alarmLoud", true)) return;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM);
        int cur = am.getStreamVolume(AudioManager.STREAM_ALARM);
        if (cur >= max) return;
        int music = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        try {
            am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0);
        } catch (Exception e) {
            sp.edit().putBoolean("alarmLoud", false).apply();
            AccWatch.log("Głośność alarmów: nie da się zmienić (" + e.getClass().getSimpleName() + ")");
            return;
        }
        int musicNow = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (musicNow != music) { // alarm = ta sama głośność co radio → cofnij i nie ruszaj więcej
            try {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, music, 0);
                am.setStreamVolume(AudioManager.STREAM_ALARM, cur, 0);
            } catch (Exception ignored) {
            }
            sp.edit().putBoolean("alarmLoud", false).apply();
            AccWatch.log("Głośność alarmów jest w tym radiu połączona z głośnością radia – cofnięte, nie podgłaśniam");
            return;
        }
        AccWatch.log("Głośność alarmów " + cur + " → " + max + " (maks.), radio bez zmian (" + music + ")");
    }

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
                boolean mine = now - ownAt < 1500;
                // zwykłe odtwarzanie (YouTube, muzyka, reklamy) to nie komunikat – pomijamy
                if (usage == android.media.AudioAttributes.USAGE_MEDIA || usage == android.media.AudioAttributes.USAGE_GAME
                        || usage == android.media.AudioAttributes.USAGE_UNKNOWN) mine = true;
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
        if (!lastMedia.contains("fmradio")) {
            AccWatch.log("Radio: po komunikacie cisza, ale grało „" + lastMedia + "”, nie radio FM – nie przełączam");
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - resumedAt < 8000) return;
        resumedAt = now;
        AccWatch.log("Radio: po komunikacie radio milczy – wznawiam");
        relaunch();
    };

    /** Uruchom radio FM i wróć tam, gdzie byłeś (Pulpit albo Yanosik). */
    private static void relaunch() {
        if (am.isMusicActive() || busy()) {
            AccWatch.log("Radio: gra dalej ✔");
            return;
        }
        ComponentName cn = AutoStart.radioApp(app);
        if (cn == null) return;
        // na ekranie był Pulpit → wróć na Pulpit; cokolwiek innego (zwykle Yanosik, bo to on mówił) → wróć do Yanosika
        final boolean onPulpit = MainActivity.pulpitOnTop();
        if (MainActivity.inSplit()) return; // radio FM rozwaliłoby podzielony ekran
        final boolean hadYan = !YanRadio.windows(YanRadio.instance, true).isEmpty();
        AccWatch.log("Radio: włączam radio FM ponownie i wracam " + (onPulpit ? "na Pulpit" : "do Yanosika"));
        if (!AutoStart.launch(app, cn)) return;
        h.postDelayed(() -> {
            if (onPulpit) AutoStart.backToPulpit(app);
            else YanRadio.launchNow(app);
        }, 2500);
        // radio potrafi przy włączaniu FM zamknąć Yanosika – wtedy włącz go znowu (i wróć na Pulpit)
        h.postDelayed(() -> {
            if (!hadYan || YanRadio.instance == null || !YanRadio.windows(YanRadio.instance, true).isEmpty()) return;
            AccWatch.log("Radio zamknęło Yanosika przy włączaniu FM – włączam go ponownie");
            YanRadio.launchNow(app);
            if (onPulpit) h.postDelayed(() -> AutoStart.backToPulpit(app), 9000);
        }, 5000);
    }
}
