package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.io.FileInputStream;

/**
 * Podpowiedź biegu głosem: „dwa”, „cztery”… zamiast pikania.
 * Słowa są nagrywane syntezatorem RAZ (do plików), potem wzmacniane do pełnej głośności
 * i trzymane w pamięci – odtworzenie jest natychmiastowe i tak głośne jak pikanie (ten sam kanał).
 */
final class BiegGlos {
    private BiegGlos() {
    }

    private static final String[] WORDS = {"", "jeden", "dwa", "trzy", "cztery", "pięć", "sześć"};
    private static final byte[][] pcm = new byte[WORDS.length][];
    private static final int[] rate = new int[WORDS.length];
    private static AudioManager am;
    private static boolean preparing;
    private static File dir;
    private static TextToSpeech ttsRef;
    private static int yanSeq;
    /** Do kiedy trwa ostrzeżenie Yanosika (przygotowanie + mówienie) – wtedy bieg czeka. */
    private static volatile long yanUntil;
    private static final Object PLAY_LOCK = new Object();

    /** Czy radio właśnie czyta (albo zaraz przeczyta) ostrzeżenie Yanosika – ma pierwszeństwo przed biegiem. */
    static boolean yanBusy() {
        return System.currentTimeMillis() < yanUntil;
    }

    /** Wywoływane, gdy syntezator radia jest gotowy (z polskim głosem). */
    static void prepare(Context c, TextToSpeech tts) {
        if (preparing || tts == null) return;
        preparing = true;
        Context app = c.getApplicationContext();
        am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        dir = new File(app.getFilesDir(), "biegi");
        dir.mkdirs();
        ttsRef = tts;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String id) {
            }

            @Override
            public void onDone(String id) {
                if (id != null && id.startsWith("yan")) {
                    Object[] r = decode(new File(dir, id + ".wav"));
                    new File(dir, id + ".wav").delete();
                    if (r != null) {
                        byte[] pc = (byte[]) r[0];
                        int sr = (Integer) r[1];
                        yanUntil = System.currentTimeMillis() + pc.length * 1000L / (2L * Math.max(sr, 1)) + 1500;
                        AccWatch.log(String.format(java.util.Locale.US, "Głos ostrzeżenia gotowy po %.1f s",
                                (System.currentTimeMillis() - yanAskedAt) / 1000.0));
                        play(pc, sr, "rc-yan");
                    } else yanUntil = 0;
                } else if (id != null && id.startsWith("bieg")) {
                    try {
                        load(Integer.parseInt(id.substring(4)));
                    } catch (Exception ignored) {
                    }
                }
                Mowa.done();
            }

            @Override
            public void onError(String id) {
                if (id != null && id.startsWith("yan")) yanUntil = 0;
                Mowa.done();
            }
        });
        for (int i = 1; i < WORDS.length; i++) {
            File f = new File(dir, "bieg" + i + ".wav");
            if (f.length() > 1000) {
                load(i); // już nagrane wcześniej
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

    private static void load(int n) {
        Object[] r = decode(new File(dir, "bieg" + n + ".wav"));
        if (r == null) return;
        rate[n] = (Integer) r[1];
        pcm[n] = (byte[]) r[0];
    }

    /**
     * Powiedz dowolny tekst tak głośno jak biegi (ostrzeżenia Yanosika): syntezator nagrywa do pliku,
     * potem wzmacniamy i puszczamy tym samym kanałem co biegi – bez zabierania dźwięku radiu.
     */
    /** Kiedy radio zdecydowało, że powie ostrzeżenie – do dziennika: ile minęło, zanim było słychać. */
    static volatile long yanAskedAt;

    static boolean sayText(String text) {
        yanAskedAt = System.currentTimeMillis();
        TextToSpeech t = ttsRef;
        if (t == null || dir == null || text == null || text.isEmpty()) return false;
        String id = "yan" + (++yanSeq % 5);
        Bundle b = new Bundle();
        b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f);
        try {
            boolean ok = t.synthesizeToFile(text, b, new File(dir, id + ".wav"), id) == TextToSpeech.SUCCESS;
            if (ok) yanUntil = System.currentTimeMillis() + 8000; // przygotowanie nagrania – bieg poczeka
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    /** Wczytaj WAV, wytnij ciszę na początku i końcu, wzmocnij do pełnej głośności. @return {pcm, rate} */
    private static Object[] decode(File f) {
        try {
            byte[] all = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, r;
                while (off < all.length && (r = in.read(all, off, all.length - off)) > 0) off += r;
            }
            int sr = le32(all, 24), ch = le16(all, 22), bits = le16(all, 34);
            if (bits != 16) return null;
            int p = 12, dataOff = -1, dataLen = 0;
            while (p + 8 <= all.length) {
                int len = le32(all, p + 4);
                if (all[p] == 'd' && all[p + 1] == 'a' && all[p + 2] == 't' && all[p + 3] == 'a') {
                    dataOff = p + 8;
                    dataLen = Math.min(len, all.length - dataOff);
                    break;
                }
                p += 8 + len + (len & 1);
            }
            if (dataOff < 0) return null;
            int samples = dataLen / 2 / ch;
            short[] mono = new short[samples];
            for (int i = 0; i < samples; i++) mono[i] = (short) le16(all, dataOff + i * 2 * ch);
            // cisza na początku/końcu – precz (żeby mówiło od razu)
            int a = 0, b = samples - 1;
            while (a < b && Math.abs(mono[a]) < 600) a++;
            while (b > a && Math.abs(mono[b]) < 600) b--;
            int peak = 1;
            for (int i = a; i <= b; i++) peak = Math.max(peak, Math.abs(mono[i]));
            double g = Math.min(8.0, 32000.0 / peak); // do pełnej głośności (max ×8)
            int len = b - a + 1 + sr / 20;             // + 50 ms ogonka
            byte[] out = new byte[len * 2];
            for (int i = 0; i < len; i++) {
                double x = a + i <= b ? mono[a + i] * g / 32767.0 : 0; // -1..1
                // „miękkie” podbicie: cichsze głoski głośniej, bez trzasków przesterowania
                int v = (int) Math.round(32767 * Math.tanh(2.2 * x) / Math.tanh(2.2));
                v = Math.max(-32767, Math.min(32767, v));
                out[i * 2] = (byte) v;
                out[i * 2 + 1] = (byte) (v >> 8);
            }
            return new Object[]{out, sr};
        } catch (Exception ignored) {
            return null;
        }
    }

    private static int le16(byte[] b, int o) {
        return (short) ((b[o] & 0xFF) | (b[o + 1] << 8));
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    /** Powiedz numer biegu. @return false = nie ma nagrania (wtedy pikamy jak dawniej). */
    @SuppressWarnings("deprecation")
    static boolean say(int gear) {
        if (gear < 1 || gear >= WORDS.length || pcm[gear] == null) return false;
        play(pcm[gear], rate[gear], "rc-bieg");
        return true;
    }

    @SuppressWarnings("deprecation")
    private static void play(final byte[] word, final int sr, String name) {
        new Thread(() -> {
            // NIE zabieramy dźwięku radiu (bez „audio focus”) – fabryczne radio FM nie dostaje sygnału
            // „przestań grać”, więc nic go nie wyłącza; słowo jest po prostu dokładane do tego, co gra.
            // Na początku 0,15 s ciszy: radio w tym czasie przełącza tor dźwięku i nie ucina początku słowa.
            int lead = sr * 3 / 20 * 2; // 0,15 s
            byte[] d = new byte[lead + word.length];
            System.arraycopy(word, 0, d, lead, word.length);
            int frames = d.length / 2;
            synchronized (PLAY_LOCK) { // jedno po drugim – bieg i ostrzeżenie nigdy nie mówią naraz
            AudioTrack t = null;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    t = new AudioTrack.Builder()
                            .setAudioAttributes(new android.media.AudioAttributes.Builder()
                                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build())
                            .setAudioFormat(new AudioFormat.Builder()
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .setSampleRate(sr)
                                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                    .build())
                            .setTransferMode(AudioTrack.MODE_STATIC)
                            .setBufferSizeInBytes(d.length)
                            .build();
                } else {
                    t = new AudioTrack(AudioManager.STREAM_MUSIC, sr, AudioFormat.CHANNEL_OUT_MONO,
                            AudioFormat.ENCODING_PCM_16BIT, d.length, AudioTrack.MODE_STATIC);
                }
                t.write(d, 0, d.length);
                t.setStereoVolume(Glosnosci.gain, Glosnosci.gain); // suwak „Głos Radio Centrum”
                Glosnosci.duckOn();
                FmGuard.own();
                if ("rc-yan".equals(name))
                    AccWatch.log(String.format(java.util.Locale.US, "🔊 Ostrzeżenie słychać – %.1f s od pojawienia się okienka Yanosika",
                            (System.currentTimeMillis() - yanAskedAt) / 1000.0));
                t.play();
                // czekaj, aż naprawdę doodtwarza do końca (nie „na oko”) – wtedy nie ucina końcówki
                long limit = System.currentTimeMillis() + frames * 1000L / sr + 2500;
                while (System.currentTimeMillis() < limit) {
                    if (t.getPlaybackHeadPosition() >= frames) break;
                    Thread.sleep(30);
                }
                Thread.sleep(150);
            } catch (Throwable ignored) {
            } finally {
                Glosnosci.duckOff();
                if (t != null) {
                    try {
                        t.stop();
                    } catch (Throwable ignored) {
                    }
                    t.release();
                }
            }
            }
        }, name).start();
    }
}
