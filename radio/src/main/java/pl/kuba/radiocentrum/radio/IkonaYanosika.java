package pl.kuba.radiocentrum.radio;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Rozpoznawanie obrazka w okienku ostrzeżenia Yanosika (gdy Yanosik nie pisze, co to jest).
 * Na Androidzie 9 jedyna droga to zgoda na „nagrywanie ekranu” (MediaProjection) – raz, z zaznaczonym
 * „Nie pokazuj ponownie”. Robimy jedno zdjęcie ekranu, wycinamy ikonę i porównujemy z zapamiętanymi wzorami.
 * Wzory uczą się same: gdy baza fotoradarów/kamer potwierdzi, co to było, wygląd ikony zostaje zapamiętany.
 * Każda ikona jest też zapisywana do Pobrane/RadioCentrum-ikony (żeby można było dopisać wzory ręcznie).
 */
final class IkonaYanosika {
    private IkonaYanosika() {
    }

    interface Done {
        void done(String label, int[] sig);
    }

    static final int REQ = 7711;
    private static final int N = 12; // podpis ikony: 12×12 pól RGB
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static MediaProjection proj;
    private static boolean asked;

    static boolean enabled(Context c) {
        return c.getSharedPreferences("rc", Context.MODE_PRIVATE).getBoolean("ikony", false);
    }

    static boolean ready() {
        return proj != null;
    }

    /** Poproś o zgodę (przy starcie Pulpitu; z „Nie pokazuj ponownie” Android odpowiada sam, bez okienka). */
    static void ask(Activity a, boolean force) {
        if (proj != null || (!force && (asked || !enabled(a)))) return;
        asked = true;
        try {
            MediaProjectionManager m = (MediaProjectionManager) a.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            a.startActivityForResult(m.createScreenCaptureIntent(), REQ);
        } catch (Exception e) {
            AccWatch.log("Ikony Yanosika: nie mogę poprosić o zgodę (" + e.getClass().getSimpleName() + ")");
        }
    }

    static void onResult(Context c, int res, Intent data) {
        if (res != Activity.RESULT_OK || data == null) {
            AccWatch.log("Ikony Yanosika: brak zgody na zdjęcie ekranu");
            return;
        }
        try {
            MediaProjectionManager m = (MediaProjectionManager) c.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            proj = m.getMediaProjection(res, data);
            proj.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    proj = null;
                }
            }, h);
            AccWatch.log("Ikony Yanosika: zgoda na zdjęcie ekranu ✔");
        } catch (Exception e) {
            proj = null;
        }
    }

    /** Zrób zdjęcie, wytnij ikonę, rozpoznaj. Zawsze woła done (najpóźniej po ~1,5 s). */
    static void capture(Context c, Rect r, Done done0) {
        final Done done = (l, sg) -> h.post(() -> done0.done(l, sg)); // wynik na ekran, obróbka zdjęcia w tle
        final Handler bg = Bg.h();
        final MediaProjection p = proj;
        if (p == null || r == null || r.width() < 8 || r.height() < 8 || !enabled(c)) {
            done.done(null, null);
            return;
        }
        final boolean[] fin = {false};
        try {
            DisplayMetrics dm = new DisplayMetrics();
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            final int w = dm.widthPixels, hh = dm.heightPixels;
            final ImageReader ir = ImageReader.newInstance(w, hh, PixelFormat.RGBA_8888, 2);
            final VirtualDisplay[] vd = new VirtualDisplay[1];
            final Runnable end = () -> {
                try {
                    if (vd[0] != null) vd[0].release();
                    ir.close();
                } catch (Exception ignored) {
                }
            };
            ir.setOnImageAvailableListener(rd -> {
                if (fin[0]) return;
                Image img = null;
                try {
                    img = rd.acquireLatestImage();
                    if (img == null) return;
                    fin[0] = true;
                    Image.Plane pl = img.getPlanes()[0];
                    ByteBuffer buf = pl.getBuffer();
                    int ps = pl.getPixelStride(), rs = pl.getRowStride();
                    Bitmap full = Bitmap.createBitmap(rs / ps, hh, Bitmap.Config.ARGB_8888);
                    full.copyPixelsFromBuffer(buf);
                    Rect cr = new Rect(Math.max(0, r.left), Math.max(0, r.top), Math.min(w, r.right), Math.min(hh, r.bottom));
                    Bitmap icon = Bitmap.createBitmap(full, cr.left, cr.top, cr.width(), cr.height());
                    full.recycle();
                    int[] sig = sign(icon);
                    String label = match(c, sig);
                    save(icon, label);
                    icon.recycle();
                    done.done(label, sig);
                } catch (Exception e) {
                    done.done(null, null);
                } finally {
                    if (img != null) img.close();
                    bg.post(end);
                }
            }, bg);
            vd[0] = p.createVirtualDisplay("rc-ikona", w, hh, dm.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.getSurface(), null, bg);
            bg.postDelayed(() -> {
                if (fin[0]) return;
                fin[0] = true;
                end.run();
                done.done(null, null);
            }, 1500);
        } catch (Exception e) {
            if (!fin[0]) {
                fin[0] = true;
                done.done(null, null);
            }
        }
    }

    /**
     * Podpis ikony: środek obrazka (bez 15% brzegu – tam bywa tło mapy i ramka okienka, które za każdym razem
     * wyglądają inaczej), zmniejszony do 12×12.
     */
    static int[] sign(Bitmap b) {
        int mx = b.getWidth() * 15 / 100, my = b.getHeight() * 15 / 100;
        Bitmap mid = Bitmap.createBitmap(b, mx, my, Math.max(1, b.getWidth() - 2 * mx), Math.max(1, b.getHeight() - 2 * my));
        Bitmap s = Bitmap.createScaledBitmap(mid, N, N, true);
        if (mid != b) mid.recycle();
        int[] out = new int[N * N * 3];
        for (int y = 0; y < N; y++)
            for (int x = 0; x < N; x++) {
                int px = s.getPixel(x, y), i = (y * N + x) * 3;
                out[i] = (px >> 16) & 0xff;
                out[i + 1] = (px >> 8) & 0xff;
                out[i + 2] = px & 0xff;
            }
        s.recycle();
        return out;
    }

    private static double diff(int[] a, JSONArray b) {
        if (b == null || b.length() != a.length) return 1e9;
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b.optInt(i));
        return sum / a.length;
    }

    private static File store(Context c) {
        return new File(c.getFilesDir(), "ikony.json");
    }

    private static JSONArray load(Context c) {
        try {
            File f = store(c);
            if (!f.exists()) return new JSONArray();
            byte[] b = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0, n;
                while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            }
            return new JSONArray(new String(b, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Najbliższy zapamiętany wzór (średnia różnica kolorów < 22). */
    private static String match(Context c, int[] sig) {
        rebuild(c);
        JSONArray t = load(c);
        double best = 1e9;
        String lab = null;
        for (int i = 0; i < t.length(); i++) {
            JSONObject o = t.optJSONObject(i);
            if (o == null) continue;
            double d = diff(sig, o.optJSONArray("s"));
            if (d < best) {
                best = d;
                lab = o.optString("l");
            }
        }
        boolean ok = lab != null && best < LIMIT;
        AccWatch.log("Ikony Yanosika: " + (lab == null ? "brak nauczonych wzorów"
                : (ok ? "rozpoznano „" : "nie pasuje – najbliżej „") + lab + "” (różnica "
                + Math.round(best) + ", próg " + LIMIT + ", wzorów " + t.length() + ")"));
        return ok ? lab : null;
    }

    private static final int LIMIT = 28;

    /**
     * Raz po zmianie sposobu liczenia podpisu: zbuduj bazę wzorów od nowa z nazwanych obrazków
     * w Pobrane/RadioCentrum-ikony (np. „20261217-081530-Roboty_drogowe.png”) – nauka nie przepada.
     */
    static synchronized void rebuild(Context c) {
        android.content.SharedPreferences sp = c.getSharedPreferences("rc", Context.MODE_PRIVATE);
        if (sp.getInt("ikonyVer", 1) >= 2) return;
        sp.edit().putInt("ikonyVer", 2).apply();
        store(c).delete();
        File[] fs = dir().listFiles((d, n) -> n.matches("\\d{8}-\\d{6}-.+\\.png"));
        if (fs == null) return;
        java.util.Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName())); // najnowsze na końcu wygrywają
        int n = 0;
        for (File f : fs) {
            String label = f.getName().substring(16, f.getName().length() - 4).replace('_', ' ').trim();
            if (label.isEmpty() || label.equals("nieznany")) continue;
            Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b == null) continue;
            int[] sig = sign(b);
            b.recycle();
            forget(c, sig);
            learn(c, label, sig);
            n++;
        }
        AccWatch.log("Ikony Yanosika: baza wzorów odbudowana z " + n + " obrazków");
    }

    /** Zapamiętaj wygląd ikony z nazwą potwierdzoną przez bazę (np. „Kamera na światłach”). */
    static void learn(Context c, String label, int[] sig) {
        String l = label.startsWith("Fotoradar") ? "Fotoradar" : label;
        JSONArray t = load(c);
        for (int i = 0; i < t.length(); i++) { // podobny już jest – nie dubluj
            JSONObject o = t.optJSONObject(i);
            if (o != null && diff(sig, o.optJSONArray("s")) < 10) return;
        }
        JSONArray s = new JSONArray();
        for (int v : sig) s.put(v);
        try {
            t.put(new JSONObject().put("l", l).put("s", s));
            try (FileOutputStream out = new FileOutputStream(store(c))) {
                out.write(t.toString().getBytes(StandardCharsets.UTF_8));
            }
            AccWatch.log("Ikony Yanosika: zapamiętałem wygląd „" + l + "” (wzorów: " + t.length() + ")");
        } catch (Exception ignored) {
        }
    }

    static File dir() {
        return new File(android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS), "RadioCentrum-ikony");
    }

    /** Ikony jeszcze bez nazwy (do nauczenia ręcznie), najnowsze pierwsze. */
    static File[] unknown() {
        File[] fs = dir().listFiles((d, n) -> n.matches("\\d{8}-\\d{6}\\.png"));
        if (fs == null) return new File[0];
        java.util.Arrays.sort(fs, (a, b) -> b.getName().compareTo(a.getName()));
        return fs;
    }

    /** Nauczenie ręczne: użytkownik mówi, co było na obrazku – zapamiętaj wzór i dopisz nazwę do pliku. */
    static void teach(Context c, File f, String label) {
        try {
            Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b == null) return;
            int[] sig = sign(b);
            b.recycle();
            forget(c, sig);
            learn(c, label, sig);
            f.renameTo(new File(f.getParentFile(), f.getName().replace(".png",
                    "-" + label.replaceAll("[^A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+", "_") + ".png")));
        } catch (Exception ignored) {
        }
    }

    /** Usuń bardzo podobny wzór (np. błędnie nauczony z bazy), żeby ręczna nazwa wygrała. */
    private static void forget(Context c, int[] sig) {
        JSONArray t = load(c), out = new JSONArray();
        for (int i = 0; i < t.length(); i++) {
            JSONObject o = t.optJSONObject(i);
            if (o != null && diff(sig, o.optJSONArray("s")) >= 10) out.put(o);
        }
        if (out.length() == t.length()) return;
        try (FileOutputStream os = new FileOutputStream(store(c))) {
            os.write(out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static void save(Bitmap icon, String label) {
        try {
            File dir = dir();
            dir.mkdirs();
            String n = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                    + (label == null ? "" : "-" + label.replaceAll("[^A-Za-z0-9ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+", "_")) + ".png";
            try (FileOutputStream out = new FileOutputStream(new File(dir, n))) {
                icon.compress(Bitmap.CompressFormat.PNG, 100, out);
            }
        } catch (Exception ignored) {
        }
    }
}
