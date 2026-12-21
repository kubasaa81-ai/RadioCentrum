package pl.kuba.radiocentrum.radio;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Osobne głośności kanałów Androida w radiu (media, Yanosik/alarm, powiadomienia, rozmowa…).
 * Przyciski VOL± na radiu zmieniają głośność główną (wzmacniacz) – kanały to proporcje między dźwiękami.
 * Wybrane wartości radio przywraca po każdym włączeniu.
 */
final class Glosnosci {
    static final int[] STREAMS = {AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM,
            AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_RING,
            AudioManager.STREAM_SYSTEM};
    static final String[] NAMES = {"🎵 Media – radio, muzyka, YouTube, głos Radio Centrum",
            "⚠ Yanosik (kanał Alarm)", "🔔 Powiadomienia", "📞 Rozmowa", "📳 Dzwonek", "🖱 System – kliknięcia"};
    private static final int[] COLORS = {0xFFE65100, 0xFFC62828, 0xFF6A1B9A, 0xFF1565C0, 0xFF00838F, 0xFF455A64};

    /** Głośność głosu Radio Centrum względem muzyki (0,2–1). Do maksimum dźwięk jest już wzmocniony. */
    static volatile float gain = 1f;
    /** Ściszaj muzykę na czas głosu Radio Centrum (biegi, ostrzeżenia czytane przez radio). */
    static volatile boolean duck = false;
    private static AudioManager amS;

    static void load(Context c) {
        gain = p(c).getInt("glos", 100) / 100f;
        duck = p(c).getBoolean("duck", false);
        if (amS == null) amS = (AudioManager) c.getApplicationContext().getSystemService(Context.AUDIO_SERVICE);
    }

    private static final android.media.AudioManager.OnAudioFocusChangeListener NOFL = f -> {
    };

    /** Przed naszym głosem: poproś system o ściszenie muzyki (jeśli włączone). */
    @SuppressWarnings("deprecation")
    static void duckOn() {
        if (duck && amS != null) {
            try {
                amS.requestAudioFocus(NOFL, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
            } catch (Exception ignored) {
            }
        }
    }

    @SuppressWarnings("deprecation")
    static void duckOff() {
        if (amS != null) {
            try {
                amS.abandonAudioFocus(NOFL);
            } catch (Exception ignored) {
            }
        }
    }

    /** Media, alarm, powiadomienia, dzwonek i system mają tę samą wartość → w tym radiu są połączone. */
    static boolean linked(AudioManager am) {
        try {
            int m = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            return am.getStreamVolume(AudioManager.STREAM_ALARM) == m
                    && am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == m
                    && am.getStreamVolume(AudioManager.STREAM_RING) == m
                    && am.getStreamVolume(AudioManager.STREAM_SYSTEM) == m;
        } catch (Exception e) {
            return false;
        }
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("glosnosci", Context.MODE_PRIVATE);
    }

    /** Po włączeniu radia: ustaw zapamiętane głośności (w tle). */
    static void restore(Context c) {
        load(c);
        final Context app = c.getApplicationContext();
        Bg.h().postDelayed(() -> {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < STREAMS.length; i++) {
                int v = p(app).getInt("s" + STREAMS[i], -1);
                if (v < 0) continue;
                try {
                    if (am.getStreamVolume(STREAMS[i]) != v) {
                        am.setStreamVolume(STREAMS[i], v, 0);
                        sb.append(NAMES[i].split(" ")[1]).append('=').append(v).append(' ');
                    }
                } catch (Exception ignored) {
                }
            }
            if (sb.length() > 0) AccWatch.log("Głośności przywrócone: " + sb.toString().trim());
        }, 6000);
    }

    static void show(final Activity a) {
        final AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        load(a);
        final boolean link = linked(am);
        Okno o = new Okno(a, "🔊 Głośności",
                link ? "W tym radiu producent połączył kanały: media, Yanosik, powiadomienia, dzwonek i system "
                        + "zmieniają się razem (nie da się tego rozdzielić bez roota). Osobno: rozmowa i głos Radio Centrum."
                        : "Przyciski VOL± zmieniają głośność całego radia. Tu ustawiasz, co ma być głośniej, a co ciszej.");
        final int[] streams = link ? new int[]{AudioManager.STREAM_MUSIC, AudioManager.STREAM_VOICE_CALL} : STREAMS;
        final String[] names = link ? new String[]{"🎵 Wszystko razem – radio, muzyka, Yanosik, powiadomienia", NAMES[3]} : NAMES;
        final int[] colors = link ? new int[]{COLORS[0], COLORS[3]} : COLORS;
        final TextView[] vals = new TextView[streams.length];
        final SeekBar[] bars = new SeekBar[streams.length];
        for (int i = 0; i < streams.length; i++) {
            final int k = i, st = streams[i];
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(a);
            top.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = new TextView(a);
            name.setText(names[i]);
            name.setTextColor(Color.WHITE);
            name.setTextSize(18);
            top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            vals[i] = new TextView(a);
            vals[i].setTextColor(colors[i] | 0xFF000000);
            vals[i].setTextSize(18);
            vals[i].setGravity(Gravity.END);
            top.addView(vals[i], new LinearLayout.LayoutParams(-2, -2));
            box.addView(top);
            bars[i] = new SeekBar(a);
            int max = 15;
            try {
                max = am.getStreamMaxVolume(st);
            } catch (Exception ignored) {
            }
            bars[i].setMax(max);
            try {
                bars[i].getProgressDrawable().setTint(colors[i]);
                bars[i].getThumb().setTint(colors[i]);
            } catch (Exception ignored) {
            }
            bars[i].setMinimumHeight(Ui.dp(a, 40));
            bars[i].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar s, int v, boolean user) {
                    if (user) vals[k].setText(pct(v, s.getMax()));
                }

                @Override
                public void onStartTrackingTouch(SeekBar s) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar s) {
                    final int v = s.getProgress();
                    SharedPreferences.Editor ed = p(a).edit().putInt("s" + st, v);
                    if (link && st == AudioManager.STREAM_MUSIC)
                        for (int x : STREAMS) if (x != AudioManager.STREAM_VOICE_CALL && x != st) ed.remove("s" + x);
                    ed.apply();
                    // ręcznie ustawiony Yanosik – nie podgłaśniaj go już sam do maksimum
                    if (st == AudioManager.STREAM_ALARM)
                        a.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("alarmLoud", false).apply();
                    Bg.h().post(() -> {
                        try {
                            am.setStreamVolume(st, v, 0);
                        } catch (Exception e) {
                            AccWatch.log("Głośność " + names[k] + ": nie da się zmienić (" + e.getClass().getSimpleName() + ")");
                        }
                        beep(st);
                        a.runOnUiThread(() -> refresh(am, streams, bars, vals));
                    });
                }
            });
            box.addView(bars[i], new LinearLayout.LayoutParams(-1, Ui.dp(a, 44)));
            o.view(box);
        }
        // głos Radio Centrum – własna głośność (działa niezależnie od połączonych kanałów)
        LinearLayout vb = new LinearLayout(a);
        vb.setOrientation(LinearLayout.VERTICAL);
        final TextView vt = new TextView(a);
        vt.setTextColor(Color.WHITE);
        vt.setTextSize(18);
        vt.setText("🗣 Głos Radio Centrum (biegi, ostrzeżenia, wiadomości):  " + Math.round(gain * 100) + "%");
        vb.addView(vt);
        SeekBar vs = new SeekBar(a);
        vs.setMax(8); // 20%..100% co 10
        vs.setProgress(Math.max(0, Math.round(gain * 10) - 2));
        try {
            vs.getProgressDrawable().setTint(0xFF2E7D32);
            vs.getThumb().setTint(0xFF2E7D32);
        } catch (Exception ignored) {
        }
        vs.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int v, boolean u) {
                vt.setText("🗣 Głos Radio Centrum (biegi, ostrzeżenia, wiadomości):  " + (v + 2) * 10 + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                int pc = (s.getProgress() + 2) * 10;
                p(a).edit().putInt("glos", pc).apply();
                gain = pc / 100f;
                Mowa.speakRadio(a, "Test głosu, " + pc + " procent");
            }
        });
        vb.addView(vs, new LinearLayout.LayoutParams(-1, Ui.dp(a, 44)));
        o.view(vb);
        final android.widget.Button[] db = new android.widget.Button[1];
        db[0] = o.btn(duckLabel(), 0xFF2E7D32, false, () -> {
            duck = !duck;
            p(a).edit().putBoolean("duck", duck).apply();
            db[0].setText(duckLabel());
        });
        o.row(db[0]);
        refresh(am, streams, bars, vals);
        o.row(o.btn("🔄 Odśwież", Ui.BLUE, false, () -> refresh(am, streams, bars, vals)),
                o.btn("↩ Nie pilnuj (zapomnij)", 0xFF6D4C41, false, () -> {
                    p(a).edit().clear().apply();
                    toast(a, "Radio nie będzie już przywracać głośności kanałów");
                }));
        o.cancel("✖ Zamknij");
        o.show();
    }

    /** Pokaż faktyczne głośności – w niektórych radiach kanały są połączone i zmieniają się razem. */
    private static void refresh(AudioManager am, int[] streams, SeekBar[] bars, TextView[] vals) {
        for (int i = 0; i < streams.length; i++) {
            try {
                int v = am.getStreamVolume(streams[i]);
                bars[i].setProgress(v);
                vals[i].setText(pct(v, bars[i].getMax()));
            } catch (Exception ignored) {
            }
        }
    }

    private static String duckLabel() {
        return duck ? "🔉 Ściszaj muzykę, gdy mówi Radio Centrum: TAK" : "🔊 Ściszaj muzykę, gdy mówi Radio Centrum: NIE";
    }

    private static String pct(int v, int max) {
        return "  " + (max > 0 ? Math.round(v * 100f / max) : 0) + "%  (" + v + "/" + max + ")";
    }

    private static void beep(int stream) {
        try {
            ToneGenerator t = new ToneGenerator(stream, 100);
            t.startTone(ToneGenerator.TONE_PROP_BEEP, 250);
            Thread.sleep(400);
            t.release();
        } catch (Exception ignored) {
        }
    }

    private static void toast(Activity a, String s) {
        android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show();
    }

    private Glosnosci() {
    }
}
