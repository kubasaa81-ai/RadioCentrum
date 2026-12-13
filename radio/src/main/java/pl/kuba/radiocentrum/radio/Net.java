package pl.kuba.radiocentrum.radio;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Czy radio ma naprawdę internet. Samo „połączono z Wi-Fi” nie wystarcza – sieć może być bez internetu
 * (np. telefon bez danych). Po każdej zmianie sieci i co jakiś czas sprawdzamy prawdziwe połączenie.
 * Pobieranie (pogoda, fotoradary, aktualizacje) rusza tylko, gdy internet jest.
 */
final class Net {
    private Net() {
    }

    /** null = jeszcze nie wiadomo, TRUE = jest internet, FALSE = brak internetu. */
    static volatile Boolean online;
    static volatile boolean wifi;
    static volatile String ssid = "";
    static volatile long checkedAt;
    /** Zmierzona prędkość pobierania (Mb/s); -1 = jeszcze nie mierzono. */
    static volatile double speedMbps = -1;
    static volatile long speedAt;

    private static Context app;
    private static final Handler h = new Handler(Looper.getMainLooper());
    private static volatile boolean checking;
    /** Pokaż wynik na Pulpicie (po starcie radia i po każdym nowym połączeniu z Wi-Fi). */
    private static volatile boolean announce = true;
    private static boolean lastWifi;
    private static boolean started;

    /** Brak internetu na pewno (sprawdzone). Gdy nie wiadomo – próbujemy normalnie. */
    static boolean offline() {
        return Boolean.FALSE.equals(online);
    }

    static void start(Context c) {
        if (started) return;
        started = true;
        app = c.getApplicationContext();
        IntentFilter f = new IntentFilter();
        f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent i) {
                    soon(3000);
                }
            }, f);
        } catch (Exception ignored) {
        }
        soon(2000);
        h.postDelayed(periodic, 60000);
    }

    private static final Runnable later = Net::check;

    private static final Runnable periodic = new Runnable() {
        @Override
        public void run() {
            // bez internetu – sprawdzaj co minutę, z internetem – co 5 minut
            long every = Boolean.TRUE.equals(online) ? 5 * 60000L : 60000L;
            if (System.currentTimeMillis() - checkedAt >= every - 1000) check();
            h.postDelayed(this, 60000);
        }
    };

    /** Sprawdź za chwilę (po zmianie sieci – zbiera kilka zdarzeń w jedno). */
    static void soon(long ms) {
        h.removeCallbacks(later);
        h.postDelayed(later, ms);
    }

    /** Sprawdź teraz (w tle). */
    static void check() {
        if (app == null || checking) return;
        checking = true;
        new Thread(() -> {
            try {
                readWifi();
                if (wifi && !lastWifi) announce = true; // nowe połączenie z Wi-Fi
                lastWifi = wifi;
                boolean net = anyNetwork();
                boolean ok = net && reach("https://www.google.com/generate_204")
                        || net && reach("https://cloudflare.com/cdn-cgi/trace")
                        || net && reach("http://connectivitycheck.gstatic.com/generate_204");
                Boolean before = online;
                online = ok;
                checkedAt = System.currentTimeMillis();
                boolean fresh = announce;
                if (ok && (fresh || System.currentTimeMillis() - speedAt > 10 * 60000L)) {
                    double sp = speedTest();
                    speedAt = System.currentTimeMillis();
                    speedMbps = sp;
                    h.post(Store::changed);
                } else if (!ok) speedMbps = -1;
                boolean say = announce || before == null || before != ok;
                announce = false;
                if (say) h.post(() -> changed(before, ok));
            } finally {
                checking = false;
            }
        }, "rc-net").start();
    }

    private static void changed(Boolean before, boolean ok) {
        String where = wifi ? "Wi-Fi" + (ssid.isEmpty() ? "" : " „" + ssid + "”") : "sieć";
        // stan internetu widać na Pulpicie po lewej na dole – bez okienka w czarnym polu
        if (ok && !Boolean.TRUE.equals(before)) Pogoda.refresh(); // pobierz od razu to, co czekało
        Store.changed();
    }

    private static void readWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
            wifi = ni != null && ni.isConnected();
            String s = "";
            if (wifi) {
                WifiManager wm = (WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
                if (wi != null && wi.getSSID() != null) s = wi.getSSID().replace("\"", "");
                if ("<unknown ssid>".equals(s)) s = "";
            }
            ssid = s;
        } catch (Exception e) {
            wifi = false;
            ssid = "";
        }
    }

    private static boolean anyNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true; // nie wiadomo – i tak spróbuj
        }
    }

    /** Krótki test: pobiera ok. 0,5 MB i liczy Mb/s (co 10 min ≈ 3 MB na godzinę z pakietu LTE). */
    private static double speedTest() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://speed.cloudflare.com/__down?bytes=500000").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setUseCaches(false);
            java.io.InputStream in = c.getInputStream();
            byte[] buf = new byte[16384];
            long t0 = System.nanoTime(), n = 0;
            int r;
            while ((r = in.read(buf)) > 0) {
                n += r;
                if (System.nanoTime() - t0 > 12_000_000_000L) break;
            }
            in.close();
            double sec = (System.nanoTime() - t0) / 1e9;
            return n < 50000 || sec <= 0 ? -1 : n * 8 / sec / 1e6;
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String speedText() {
        double s = speedMbps;
        if (s < 0) return "";
        return " · ↓ " + (s >= 10 ? String.valueOf(Math.round(s)) : String.format(java.util.Locale.US, "%.1f", s)) + " Mb/s";
    }

    private static boolean reach(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            int code = c.getResponseCode();
            return code == 204 || code == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Krótko na Pulpit. */
    static String shortInfo() {
        if (!wifi && !Boolean.TRUE.equals(online)) return "📶 Wi-Fi: brak połączenia";
        String w = wifi ? "Wi-Fi" + (ssid.isEmpty() ? "" : " „" + ssid + "”") : "Sieć";
        return online == null ? "🌐 " + w + " – sprawdzam internet…"
                : online ? "🌐 " + w + " – internet jest" + speedText() : "❌ " + w + " – BRAK internetu";
    }

    static int shortColor() {
        return Boolean.TRUE.equals(online) ? 0xFF81C784 : online == null ? 0xFFB0BEC5 : 0xFFEF9A9A;
    }

    /** Linijka do Ustawień. */
    static String info() {
        String w = wifi ? "Wi-Fi" + (ssid.isEmpty() ? "" : " „" + ssid + "”") : "Wi-Fi: nie połączone";
        String s = online == null ? "sprawdzam…" : online ? "✅ internet jest" + speedText() : "❌ BRAK internetu";
        long ago = checkedAt == 0 ? -1 : (System.currentTimeMillis() - checkedAt) / 1000;
        return "Internet: " + w + " – " + s + (ago >= 0 ? " (sprawdzono " + ago + " s temu)" : "");
    }
}
