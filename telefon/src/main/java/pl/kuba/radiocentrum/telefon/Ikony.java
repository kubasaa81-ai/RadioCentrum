package pl.kuba.radiocentrum.telefon;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Build;
import android.view.Display;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * Rozpoznawanie ikonki w pływającym okienku Yanosika (Yanosik nie opisuje jej tekstem).
 * Robi zrzut ekranu, wycina ikonkę i porównuje z ikonkami, którym nadałeś nazwę
 * („🎓 Ikony Yanosika”). Nieznana ikonka – zgadujemy po kolorze i zapisujemy do nauczenia.
 */
final class Ikony {
    private Ikony() {
    }

    interface Cb {
        void on(String kind, String text, String how);
    }

    /** Nazwy do wyboru: [nazwa, rodzaj dla radia, tekst dla radia]. */
    static final String[][] LABELS = {
            {"🚓 Kontrola policji / suszarka", "police", "kontrola"},
            {"🚔 Nieoznakowany radiowóz", "police", "nieoznakowany"},
            {"👮 Patrol policji", "police", "patrol"},
            {"🔍 Inspekcja (ITD)", "police", "inspekcja"},
            {"📷 Fotoradar", "cam", "fotoradar"},
            {"🚦 Radar na światłach", "cam", "światła"},
            {"📏 Odcinkowy pomiar", "cam", "odcinkowy"},
            {"💥 Wypadek / kolizja", "danger", "wypadek"},
            {"🚧 Roboty drogowe", "danger", "roboty"},
            {"🚗 Korek", "danger", "korek"},
            {"🚙 Pojazd na poboczu", "danger", "pobocze"},
            {"🦌 Zwierzę na drodze", "danger", "zwierzę"},
            {"⚠ Przeszkoda / zagrożenie", "danger", "przeszkoda"},
            {"❓ Inne", "danger", ""},
            {"🚫 Reklama / punkt – pomijaj", "ignore", "reklama"},
    };

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "ikony2"); // nowe wycinanie – stare ikonki pomijamy
        d.mkdirs();
        return d;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("yan_icons", Context.MODE_PRIVATE);
    }

    static File[] files(Context c) {
        File[] f = dir(c).listFiles((d, n) -> n.endsWith(".png"));
        if (f == null) return new File[0];
        Arrays.sort(f, (a, b) -> b.getName().compareTo(a.getName())); // najnowsze najpierw
        return f;
    }

    static int labelIndex(Context c, File f) {
        return prefs(c).getInt(f.getName(), -1);
    }

    static void setLabel(Context c, File f, int idx) {
        if (idx < 0) prefs(c).edit().remove(f.getName()).apply();
        else prefs(c).edit().putInt(f.getName(), idx).apply();
    }

    static void delete(Context c, File f) {
        prefs(c).edit().remove(f.getName()).apply();
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Zrzut ekranu → ikonka z okienka (wb = granice okienka Yanosika na ekranie) → rodzaj ostrzeżenia. */
    static void classify(final YanOkno s, final Rect wb, final Rect dr, final Cb cb) {
        if (Build.VERSION.SDK_INT < 30 || wb == null || wb.width() < 20) {
            cb.on("danger", "", "brak zrzutu");
            return;
        }
        try {
            s.takeScreenshot(Display.DEFAULT_DISPLAY, s.getMainExecutor(),
                    new android.accessibilityservice.AccessibilityService.TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(android.accessibilityservice.AccessibilityService.ScreenshotResult r) {
                            String[] res = {"danger", "", "błąd"};
                            try {
                                Bitmap hw = Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace());
                                Bitmap full = hw == null ? null : hw.copy(Bitmap.Config.ARGB_8888, false);
                                r.getHardwareBuffer().close();
                                if (full != null) res = analyze(s, full, wb, dr);
                            } catch (Throwable e) {
                                res[2] = "błąd zrzutu: " + e.getMessage();
                            }
                            cb.on(res[0], res[1], res[2]);
                        }

                        @Override
                        public void onFailure(int code) {
                            cb.on("danger", "", "zrzut nieudany (" + code + ")");
                        }
                    });
        } catch (Throwable e) {
            cb.on("danger", "", "zrzut niedostępny: " + e.getMessage());
        }
    }

    /** Wbudowane wzory ikonek Yanosika (assets/ikony/rodzaj__tekst__nazwa.png), zmniejszone do 24×24. */
    private static java.util.List<Object[]> refs;

    private static synchronized java.util.List<Object[]> refs(Context c) {
        if (refs != null) return refs;
        refs = new java.util.ArrayList<>();
        try {
            String[] names = c.getAssets().list("ikony");
            if (names != null) for (String n : names) {
                if (!n.endsWith(".png")) continue;
                String[] p = n.substring(0, n.length() - 4).split("__");
                if (p.length < 3) continue;
                try (java.io.InputStream in = c.getAssets().open("ikony/" + n)) {
                    Bitmap b = BitmapFactory.decodeStream(in);
                    if (b != null) refs.add(new Object[]{p[0], p[1].replace('_', ' '), p[2],
                            Bitmap.createScaledBitmap(b, 24, 24, true)});
                }
            }
        } catch (Exception ignored) {
        }
        return refs;
    }

    /**
     * Znajdź kółko ikonki w okienku: obszar odróżniający się od tła panelu, poniżej czerwonego łuku
     * i powyżej odległości. Zwraca [środekX, środekY, średnica] albo null.
     */
    private static int[] circle(Bitmap full, Rect wb) {
        int w = wb.width();
        int bx = clamp(wb.left + Math.round(w * 0.07f), full.getWidth()), by = clamp(wb.top + Math.round(w * 0.6f), full.getHeight());
        int bg = full.getPixel(bx, by);
        int x0 = clamp(wb.left + Math.round(w * 0.05f), full.getWidth()), x1 = clamp(wb.right - Math.round(w * 0.05f), full.getWidth());
        int y0 = clamp(wb.top + Math.round(w * 0.18f), full.getHeight()), y1 = clamp(wb.top + Math.round(w * 1.05f), full.getHeight());
        int minX = Integer.MAX_VALUE, maxX = -1, maxY = -1;
        for (int y = y0; y < y1; y += 1)
            for (int x = x0; x < x1; x += 1) {
                int p = full.getPixel(x, y);
                int d = Math.abs(Color.red(p) - Color.red(bg)) + Math.abs(Color.green(p) - Color.green(bg))
                        + Math.abs(Color.blue(p) - Color.blue(bg));
                if (d < 90) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
            }
        int diam = maxX - minX;
        if (maxX < 0 || diam < w * 0.4f) return null;
        return new int[]{(minX + maxX) / 2, maxY - diam / 2, diam};
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max - 1, v));
    }

    /** Wytnij ikonkę, porównaj ze wzorami i nauczonymi, w razie czego zgadnij po kolorze. [kind, text, opis] */
    /** Rozpoznaj i zawsze zapisz zrzut okienka do Pobranych – do porównania z dziennikiem. */
    private static String[] analyze(Context c, Bitmap full, Rect wb, Rect dr) {
        String[] r = analyze0(c, full, wb, dr);
        String tag = (r[1] == null || r[1].isEmpty() ? r[0] : r[1]).replaceAll("[^\\p{L}0-9]+", "_");
        String f = snapshot(c, full, wb, tag);
        if (f != null) r[2] = r[2] + " · 📸 Pobrane/" + f;
        return r;
    }

    /** Wycinek ekranu: kwadrat o boku 1,11 × średnica kółka, zmniejszony do 64×64 (jak wzory). */
    private static Bitmap cut(Bitmap full, int cx, int cy, int diam) {
        int half = Math.round(diam * 1.11f) / 2;
        Rect cr = new Rect(cx - half, cy - half, cx + half, cy + half);
        if (cr.left < 0 || cr.top < 0 || cr.right > full.getWidth() || cr.bottom > full.getHeight() || half < 8)
            return null;
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(full, cr.left, cr.top, cr.width(), cr.height()), 64, 64, true);
    }

    /** Najlepszy wzór dla wycinka: [indeks wzoru, różnica, różnica najbliższego wzoru innego rodzaju]. */
    private static double[] bestRef(Context c, Bitmap icon) {
        java.util.List<Object[]> rs = refs(c);
        int bi = -1;
        double bd = 1e9;
        double[] d = new double[rs.size()];
        for (int k = 0; k < rs.size(); k++) {
            d[k] = diff(icon, (Bitmap) rs.get(k)[3]);
            if (d[k] < bd) {
                bd = d[k];
                bi = k;
            }
        }
        double second = 1e9;
        if (bi >= 0) {
            String key = rs.get(bi)[0] + "|" + rs.get(bi)[1];
            for (int k = 0; k < rs.size(); k++)
                if (!(rs.get(k)[0] + "|" + rs.get(k)[1]).equals(key) && d[k] < second) second = d[k];
        }
        return new double[]{bi, bd, second};
    }

    private static String[] analyze0(Context c, Bitmap full, Rect wb, Rect dr) {
        String geo = "okno " + wb.left + "," + wb.top + " " + wb.width() + "×" + wb.height();
        // kandydaci na położenie ikonki: [cx, cy, średnica]
        java.util.List<int[]> cand = new java.util.ArrayList<>();
        int w = wb.width();
        if (w >= 120 && w <= 260) { // pływające okienko: ikonka zawsze w tym samym miejscu
            int bcx = wb.centerX(), bcy = wb.top + Math.round(w * 0.515f), bd = Math.round(w * 0.595f);
            for (int dx = -2; dx <= 2; dx += 2)
                for (int dy = -4; dy <= 4; dy += 4)
                    for (int dd = -4; dd <= 4; dd += 4) cand.add(new int[]{bcx + dx, bcy + dy, bd + dd});
        }
        if (dr != null && dr.height() > 5) { // inne układy: ikonka nad tekstem z odległością
            int h = dr.height();
            for (int k = 0; k <= 8; k++) {
                int diam = Math.round(h * (1.2f + 0.2f * k));
                for (float g : new float[]{-0.1f, 0f, 0.15f, 0.3f, 0.5f})
                    for (float fx : new float[]{-0.1f, 0f, 0.1f})
                        cand.add(new int[]{dr.centerX() + Math.round(fx * h), dr.top - Math.round(g * h) - diam / 2, diam});
            }
        }
        if (cand.isEmpty()) cand.add(new int[]{wb.centerX(), wb.top + Math.round(w * 0.515f), Math.round(w * 0.595f)});

        Bitmap icon = null;
        double[] br = {-1, 1e9, 1e9};
        int[] bc = null;
        for (int[] k : cand) {
            Bitmap b = cut(full, k[0], k[1], k[2]);
            if (b == null) continue;
            double[] r = bestRef(c, b);
            if (icon == null || r[1] < br[1]) {
                br = r;
                icon = b;
                bc = k;
            }
        }
        if (icon == null) return new String[]{"danger", "", "ikonka poza ekranem · " + geo};
        geo += ", ikonka " + bc[0] + "," + bc[1] + " ⌀" + bc[2];
        int hue = hue(icon);
        String col = hue < 0 ? (lightGrey(icon) ? "szara" : "brak") : colorName(hue);

        // 1) Twoje nauczone ikonki (mają pierwszeństwo przy wyraźnym podobieństwie)
        File best = null;
        double bestD = 1e9, nearAny = 1e9;
        for (File f : files(c)) {
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (b == null) continue;
            double d = diff(icon, b);
            if (d < nearAny) nearAny = d;
            if (labelIndex(c, f) >= 0 && d < bestD) {
                bestD = d;
                best = f;
            }
        }
        Object[] bestRef = br[0] >= 0 ? refs(c).get((int) br[0]) : null;
        double refD = br[1];
        boolean refOk = bestRef != null && (refD < 10 || (refD < 22 && br[2] - refD >= 6));
        if (nearAny > 12 && !refOk) save(c, icon, col); // nieznana – do nauczenia

        if (best != null && bestD < 12 && bestD <= refD) {
            String[] l = LABELS[labelIndex(c, best)];
            return new String[]{l[1], l[2], "nauczona: " + l[0] + String.format(Locale.US, " (różnica %.0f)", bestD) + " · " + geo};
        }
        if (refOk) {
            return new String[]{(String) bestRef[0], (String) bestRef[1],
                    "wzór: " + bestRef[2] + String.format(Locale.US, " (różnica %.0f, następny %.0f)", refD, br[2]) + " · " + geo};
        }
        // 3) kolory jak w menu zgłoszeń Yanosika
        String how = "kolor " + col + (bestRef == null ? "" : String.format(Locale.US,
                " (najbliższy wzór %s, różnica %.0f)", bestRef[2], refD)) + " · " + geo + ";";
        switch (col) {
            case "niebieska":
                return new String[]{"police", "kontrola", how + " → kontrola"};
            case "szara":
                return new String[]{"police", "nieoznakowany", how + " → nieoznakowani"};
            case "żółta":
                return new String[]{"cam", "fotoradar", how + " → fotoradar"};
            case "zielona":
                return new String[]{"police", "inspekcja", how + " → inspekcja"};
            case "czerwona":
                return new String[]{"danger", "zagrożenie", how + " → zagrożenie"};
            case "bursztynowa":
                return new String[]{"danger", "utrudnienie", how + " → korek / roboty / zwierzyna"};
            case "pomarańczowa":
                return new String[]{"danger", "zatrzymany pojazd", how + " → zatrzymany pojazd / utrudnienie"};
            default:
                return new String[]{"danger", "", how + " → nieznane"};
        }
    }

    /** Zrzut okienka Yanosika (albo całego ekranu, gdy wb == null) do Pobrane/Yanosik-….png. Zwraca nazwę pliku. */
    static String snapshot(Context c, Bitmap full, Rect wb, String tag) {
        if (Build.VERSION.SDK_INT < 29) return null;
        try {
            Rect r = wb == null ? new Rect(0, 0, full.getWidth(), full.getHeight())
                    : new Rect(wb.left - 20, wb.top - 20, wb.right + 20, wb.bottom + 20);
            if (!r.intersect(0, 0, full.getWidth(), full.getHeight())) return null;
            Bitmap part = Bitmap.createBitmap(full, r.left, r.top, r.width(), r.height());
            String n = "Yanosik-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date())
                    + "-" + tag + ".png";
            android.content.ContentValues v = new android.content.ContentValues();
            v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, n);
            v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png");
            v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
            android.net.Uri u = c.getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) return null;
            try (java.io.OutputStream o = c.getContentResolver().openOutputStream(u)) {
                part.compress(Bitmap.CompressFormat.PNG, 100, o);
            }
            return n;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void save(Context c, Bitmap icon, String col) {
        try {
            File[] all = files(c);
            // nie zbieraj w nieskończoność nienazwanych
            int unl = 0;
            for (File f : all) if (labelIndex(c, f) < 0 && ++unl > 25) delete(c, f);
            String n = "ikona-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + "-" + col + ".png";
            try (FileOutputStream o = new FileOutputStream(new File(dir(c), n))) {
                icon.compress(Bitmap.CompressFormat.PNG, 100, o);
            }
            Yanosik.add("Nowa ikonka zapisana do nauczenia (" + col + ") – nazwij ją w „🎓 Ikony Yanosika”");
        } catch (Exception ignored) {
        }
    }

    /** Średnia różnica kolorów (0–255) po zmniejszeniu do 24×24. */
    private static double diff(Bitmap a, Bitmap b) {
        Bitmap x = a.getWidth() == 24 ? a : Bitmap.createScaledBitmap(a, 24, 24, true);
        Bitmap y = b.getWidth() == 24 ? b : Bitmap.createScaledBitmap(b, 24, 24, true);
        long sum = 0;
        int n = 0;
        for (int i = 0; i < 24; i++)
            for (int j = 0; j < 24; j++) {
                float di = i - 11.5f, dj = j - 11.5f;
                if (di * di + dj * dj > 121) continue; // tylko kółko – bez rogów i czerwonego łuku
                n++;
                int p = x.getPixel(i, j), q = y.getPixel(i, j);
                sum += Math.abs(Color.red(p) - Color.red(q)) + Math.abs(Color.green(p) - Color.green(q))
                        + Math.abs(Color.blue(p) - Color.blue(q));
            }
        return sum / (n * 3.0);
    }

    /** Dominujący odcień nasyconych pikseli w środku ikonki (−1 = brak koloru). */
    private static int hue(Bitmap b) {
        int[] bins = new int[36];
        float[] hsv = new float[3];
        int n = b.getWidth(), cnt = 0;
        for (int i = 0; i < n; i++)
            for (int j = 0; j < n; j++) {
                float dx = i - n / 2f, dy = j - n / 2f;
                if (dx * dx + dy * dy > (n * 0.4f) * (n * 0.4f)) continue;
                Color.colorToHSV(b.getPixel(i, j), hsv);
                if (hsv[1] < 0.4f || hsv[2] < 0.3f) continue;
                bins[(int) (hsv[0] / 10) % 36]++;
                cnt++;
            }
        if (cnt < 20) return -1;
        int bi = 0;
        for (int i = 1; i < 36; i++) if (bins[i] > bins[bi]) bi = i;
        return bi * 10 + 5;
    }

    /** Jasnoszare kółko (ikonka „Nieoznakowani”). */
    private static boolean lightGrey(Bitmap b) {
        float[] hsv = new float[3];
        int n = b.getWidth(), grey = 0, all = 0;
        for (int i = 0; i < n; i++)
            for (int j = 0; j < n; j++) {
                float dx = i - n / 2f, dy = j - n / 2f;
                if (dx * dx + dy * dy > (n * 0.4f) * (n * 0.4f)) continue;
                all++;
                Color.colorToHSV(b.getPixel(i, j), hsv);
                if (hsv[1] < 0.15f && hsv[2] > 0.7f) grey++;
            }
        return all > 0 && grey * 100 / all > 30;
    }

    static String colorName(int h) {
        if (h < 0) return "brak";
        if (h < 20 || h >= 330) return "czerwona";
        if (h < 40) return "pomarańczowa";
        if (h < 50) return "bursztynowa";
        if (h < 75) return "żółta";
        if (h < 170) return "zielona";
        if (h < 260) return "niebieska";
        return "fioletowa";
    }
}
