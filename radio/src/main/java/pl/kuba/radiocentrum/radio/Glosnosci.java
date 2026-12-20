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

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("glosnosci", Context.MODE_PRIVATE);
    }

    /** Po włączeniu radia: ustaw zapamiętane głośności (w tle). */
    static void restore(Context c) {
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
        Okno o = new Okno(a, "🔊 Głośności kanałów",
                "Przyciski VOL± zmieniają głośność całego radia. Tu ustawiasz, co ma być głośniej, a co ciszej. "
                        + "Po puszczeniu suwaka usłyszysz krótki dźwięk w tym kanale. Radio pamięta ustawienia.");
        final TextView[] vals = new TextView[STREAMS.length];
        final SeekBar[] bars = new SeekBar[STREAMS.length];
        for (int i = 0; i < STREAMS.length; i++) {
            final int k = i, st = STREAMS[i];
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(LinearLayout.VERTICAL);
            LinearLayout top = new LinearLayout(a);
            top.setOrientation(LinearLayout.HORIZONTAL);
            TextView name = new TextView(a);
            name.setText(NAMES[i]);
            name.setTextColor(Color.WHITE);
            name.setTextSize(18);
            top.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            vals[i] = new TextView(a);
            vals[i].setTextColor(COLORS[i] | 0xFF000000);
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
                bars[i].getProgressDrawable().setTint(COLORS[i]);
                bars[i].getThumb().setTint(COLORS[i]);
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
                    p(a).edit().putInt("s" + st, v).apply();
                    // ręcznie ustawiony Yanosik – nie podgłaśniaj go już sam do maksimum
                    if (st == AudioManager.STREAM_ALARM)
                        a.getSharedPreferences("rc", Context.MODE_PRIVATE).edit().putBoolean("alarmLoud", false).apply();
                    Bg.h().post(() -> {
                        try {
                            am.setStreamVolume(st, v, 0);
                        } catch (Exception e) {
                            AccWatch.log("Głośność " + NAMES[k] + ": nie da się zmienić (" + e.getClass().getSimpleName() + ")");
                        }
                        beep(st);
                        a.runOnUiThread(() -> refresh(am, bars, vals));
                    });
                }
            });
            box.addView(bars[i], new LinearLayout.LayoutParams(-1, Ui.dp(a, 44)));
            o.view(box);
        }
        refresh(am, bars, vals);
        o.row(o.btn("🔄 Odśwież", Ui.BLUE, false, () -> refresh(am, bars, vals)),
                o.btn("↩ Nie pilnuj (zapomnij)", 0xFF6D4C41, false, () -> {
                    p(a).edit().clear().apply();
                    toast(a, "Radio nie będzie już przywracać głośności kanałów");
                }));
        o.cancel("✖ Zamknij");
        o.show();
    }

    /** Pokaż faktyczne głośności – w niektórych radiach kanały są połączone i zmieniają się razem. */
    private static void refresh(AudioManager am, SeekBar[] bars, TextView[] vals) {
        for (int i = 0; i < STREAMS.length; i++) {
            try {
                int v = am.getStreamVolume(STREAMS[i]);
                bars[i].setProgress(v);
                vals[i].setText(pct(v, bars[i].getMax()));
            } catch (Exception ignored) {
            }
        }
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
