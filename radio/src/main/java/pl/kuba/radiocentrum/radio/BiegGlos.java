package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.SoundPool;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;

/**
 * Podpowiedź biegu głosem: „dwa”, „cztery”… zamiast pikania.
 * Słowa są nagrywane syntezatorem RAZ (do plików) i trzymane w pamięci (SoundPool),
 * więc odtworzenie jest natychmiastowe – bez czekania, aż syntezator „się rozgada”.
 */
final class BiegGlos {
    private BiegGlos() {
    }

    private static final String[] WORDS = {"", "jeden", "dwa", "trzy", "cztery", "pięć", "sześć"};
    private static SoundPool pool;
    private static final int[] ids = new int[WORDS.length];
    private static final boolean[] loaded = new boolean[WORDS.length];
    private static AudioManager am;
    private static final AudioManager.OnAudioFocusChangeListener focus = f -> {
    };
    private static boolean preparing;

    /** Wywoływane, gdy syntezator radia jest gotowy (z polskim głosem). */
    static void prepare(Context c, TextToSpeech tts) {
        if (preparing || tts == null) return;
        preparing = true;
        Context app = c.getApplicationContext();
        am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        pool = new SoundPool.Builder().setMaxStreams(2).setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()).build();
        pool.setOnLoadCompleteListener((p, sid, st) -> {
            for (int i = 1; i < WORDS.length; i++) if (ids[i] == sid && st == 0) loaded[i] = true;
        });
        File dir = new File(app.getFilesDir(), "biegi");
        dir.mkdirs();
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String id) {
            }

            @Override
            public void onDone(String id) {
                if (id != null && id.startsWith("bieg")) {
                    try {
                        int n = Integer.parseInt(id.substring(4));
                        ids[n] = pool.load(new File(dir, "bieg" + n + ".wav").getPath(), 1);
                    } catch (Exception ignored) {
                    }
                }
                Mowa.done();
            }

            @Override
            public void onError(String id) {
                Mowa.done();
            }
        });
        for (int i = 1; i < WORDS.length; i++) {
            File f = new File(dir, "bieg" + i + ".wav");
            if (f.length() > 1000 && f.getName().equals("bieg" + i + ".wav")) {
                ids[i] = pool.load(f.getPath(), 1); // już nagrane wcześniej
                continue;
            }
            Bundle b = new Bundle();
            b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
            try {
                tts.synthesizeToFile(WORDS[i], b, f, "bieg" + i);
            } catch (Exception ignored) {
            }
        }
    }

    /** Powiedz numer biegu. @return false = nie ma nagrania (wtedy pikamy jak dawniej). */
    @SuppressWarnings("deprecation")
    static boolean say(int gear) {
        if (pool == null || gear < 1 || gear >= WORDS.length || !loaded[gear]) return false;
        if (am != null) {
            am.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK);
        }
        pool.play(ids[gear], 1f, 1f, 1, 0, 1.1f); // trochę szybciej – krócej trwa
        Popup.h.postDelayed(() -> {
            if (am != null) am.abandonAudioFocus(focus);
        }, 1500);
        return true;
    }
}
