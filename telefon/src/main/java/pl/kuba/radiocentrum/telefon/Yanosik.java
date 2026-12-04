package pl.kuba.radiocentrum.telefon;

import android.app.ActivityManager;
import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/**
 * Yanosik: włącza się w tle, gdy telefon połączy się z radiem, wyłącza po rozłączeniu,
 * a jego ostrzeżenia (policja, fotoradar, zagrożenia) idą na radio.
 */
final class Yanosik {
    private Yanosik() {
    }

    private static String pkgCache;
    private static long pkgAt;
    private static final LinkedList<String> log = new LinkedList<>();
    private static String lastAlert = "";
    private static String lastWazeNotif = "";
    private static long lastAlertAt;
    static volatile boolean startedByUs;

    /**
     * TEST: zamiast Yanosika obserwujemy Waze – zapisujemy do dziennika wszystko, co Waze pokazuje
     * (teksty na ekranie + powiadomienia), żeby sprawdzić, czy podaje rodzaj zagrożenia słowami.
     */
    static final boolean WAZE = false;
    /** Yanosik działa teraz NA RADIU – telefon niczego nie włącza ani nie wyłącza. */
    static final boolean NA_RADIU = true;
    static final String WAZE_PKG = "com.waze";

    /** Nazwa obserwowanej aplikacji do komunikatów. */
    static String name() {
        return WAZE ? "Waze" : "Yanosik";
    }

    private static String nm(String s) {
        return WAZE && s != null ? s.replace("Yanosika", "Waze").replace("Yanosik", "Waze") : s;
    }

    /** Nazwa pakietu zainstalowanego Yanosika (albo Waze w trybie testu; null = brak). */
    static String pkg(Context c) {
        if (pkgCache != null && System.currentTimeMillis() - pkgAt < 60000) return pkgCache;
        String found = null;
        if (WAZE) {
            try {
                c.getPackageManager().getPackageInfo(WAZE_PKG, 0);
                found = WAZE_PKG;
            } catch (Exception ignored) {
            }
            pkgCache = found;
            pkgAt = System.currentTimeMillis();
            return found;
        }
        try {
            PackageManager pm = c.getPackageManager();
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
                String p = ri.activityInfo.packageName;
                String low = p.toLowerCase(Locale.ROOT);
                String label = String.valueOf(ri.loadLabel(pm)).toLowerCase(Locale.ROOT);
                if (low.contains("yanosik") || low.contains("neptis") || label.contains("yanosik")) {
                    found = p;
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        pkgCache = found;
        pkgAt = System.currentTimeMillis();
        return found;
    }

    static boolean isYanosik(Context c, String p) {
        if (WAZE) return WAZE_PKG.equals(p);
        String y = pkg(c);
        return p != null && (p.equals(y) || p.toLowerCase(Locale.ROOT).contains("yanosik")
                || p.toLowerCase(Locale.ROOT).contains("neptis"));
    }

    static boolean running(PhoneService s) {
        String y = pkg(s);
        if (y == null) return false;
        try {
            StatusBarNotification[] act = s.getActiveNotifications();
            if (act != null) for (StatusBarNotification n : act) if (y.equals(n.getPackageName())) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ włącz / wyłącz

    /** Telefon połączył się z radiem – uruchom Yanosika i schowaj go w tło. */
    static String start(final PhoneService s) {
        if (NA_RADIU) return null;
        if (!Prefs.yanAuto(s)) return null;
        final String y = pkg(s);
        if (y == null) return null;
        if (running(s)) {
            add("Połączono z radiem – Yanosik już działa");
            return null;
        }
        if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(s)) {
            add("Nie mogę włączyć Yanosika – brak kroku 5 (wyświetlanie nad aplikacjami)");
            return nm("Yanosik: w aplikacji na telefonie zrób krok 5, wtedy włączy się sam");
        }
        try {
            Intent i = s.getPackageManager().getLaunchIntentForPackage(y);
            if (i == null) return null;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            s.startActivity(i);
            startedByUs = true;
            add("Połączono z radiem – włączam Yanosika");
            if (WAZE) return "🗺 Waze włączony na telefonie – zostaw go na ekranie (test)";
            // po chwili schowaj go (ekran główny telefonu), Yanosik działa dalej w tle
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                try {
                    Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                    home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    s.startActivity(home);
                } catch (Exception ignored) {
                }
            }, 8000);
            return "🚓 Yanosik włączony w tle telefonu";
        } catch (Exception e) {
            add("Nie udało się włączyć Yanosika: " + e.getMessage());
            return null;
        }
    }

    /** Radio rozłączone na dłużej – wyłącz Yanosika. force = test z przycisku. */
    static String stop(PhoneService s, boolean force) {
        if (NA_RADIU) return "Yanosik działa na radiu – telefon go nie wyłącza";
        if (!force && !Prefs.yanAuto(s)) return "Wyłączanie Yanosika jest wyłączone w ustawieniach";
        String y = pkg(s);
        if (y == null) return "Nie znalazłem Yanosika w telefonie";
        add((force ? "TEST: " : "Rozłączono z radiem – ") + "próbuję wyłączyć Yanosika");
        String used = null;
        int notifs = 0;
        List<String> seen = new ArrayList<>();
        try {
            StatusBarNotification[] act = s.getActiveNotifications();
            if (act != null) {
                for (StatusBarNotification sbn : act) {
                    if (!y.equals(sbn.getPackageName())) continue;
                    notifs++;
                    Notification n = sbn.getNotification();
                    List<Notification.Action> as = new ArrayList<>();
                    if (n.actions != null) for (Notification.Action a : n.actions) as.add(a);
                    try {
                        as.addAll(new Notification.WearableExtender(n).getActions());
                    } catch (Exception ignored) {
                    }
                    for (Notification.Action a : as) {
                        String t = String.valueOf(a.title).toLowerCase(Locale.ROOT);
                        seen.add(String.valueOf(a.title));
                        if (used == null && t.matches(".*(zako|wyłącz|wylacz|zamknij|wyjd|wyjś|wyjsc|koniec|zatrzymaj|exit|quit|stop|close|off).*")) {
                            try {
                                a.actionIntent.send();
                                used = String.valueOf(a.title);
                            } catch (Exception e) {
                                add("Przycisk „" + a.title + "” nie zadziałał: " + e.getMessage());
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            add("Błąd odczytu powiadomień: " + e.getMessage());
        }
        try {
            ActivityManager am = (ActivityManager) s.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.killBackgroundProcesses(y);
        } catch (Exception ignored) {
        }
        startedByUs = false;
        String res;
        if (notifs == 0) res = "Yanosik nie pokazuje żadnego powiadomienia – chyba już nie działa";
        else if (used != null) res = "Wysłano „" + used + "” do Yanosika ✅";
        else res = "Yanosik ma " + notifs + " powiadom. i przyciski " + seen + " – żaden nie wyłącza aplikacji";
        add(res);
        return res;
    }

    /** Otwiera na chwilę aplikację „Koniec jazdy” – uruchamia procedurę Samsunga, która zamyka Yanosika. */
    static String koniec(Context c) {
        if (NA_RADIU) return null;
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage("pl.kuba.radiocentrum.koniec");
            if (i == null) {
                add("Brak aplikacji „Koniec jazdy” – zainstaluj ją, żeby procedura Samsunga mogła zamykać Yanosika");
                return "Zainstaluj aplikację „Koniec jazdy”";
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            c.startActivity(i);
            add("Otwieram „Koniec jazdy” (procedura Samsunga zamknie Yanosika)");
            return "Otworzono „Koniec jazdy”";
        } catch (Exception e) {
            add("Nie udało się otworzyć „Koniec jazdy”: " + e.getMessage());
            return "Błąd: " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ ostrzeżenia

    /**
     * Powiadomienie Yanosika → ostrzeżenie dla radia (albo null, gdy to nic ważnego).
     */
    static JSONObject alert(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        if (ex == null) return null;
        CharSequence ti = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence tx = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (tx == null) tx = ex.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence sub = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);
        String title = ti == null ? "" : ti.toString().trim();
        String text = tx == null ? "" : tx.toString().trim();
        if (sub != null && !sub.toString().trim().isEmpty()) text = (text + " " + sub).trim();
        List<String> acts = new ArrayList<>();
        if (n.actions != null) for (Notification.Action a : n.actions) acts.add(String.valueOf(a.title));
        if (WAZE) { // Waze odświeża powiadomienie co chwilę (odległości) – zapisuj tylko, gdy zmienią się słowa
            String sig = (title + "|" + text).replaceAll("\\d+", "#");
            if (sig.equals(lastWazeNotif)) return null;
            lastWazeNotif = sig;
        }
        add((WAZE ? "[Waze powiadomienie] " : "") + (sbn.isOngoing() ? "[stałe] " : "") + title + " | " + text + (acts.isEmpty() ? "" : " | przyciski: " + acts));

        String all = (title + " " + text).toLowerCase(Locale.ROOT);
        String kind;
        if (all.matches(".*(policj|kontrol|patrol|nieoznakow|radiowóz|radiowoz|drogówk|drogowk).*")) {
            kind = "police";
        } else if (all.matches(".*(fotoradar|radar|odcinkow|pomiar prędk|pomiar predk|suszark|laser).*")) {
            kind = "cam";
        } else if (all.matches(".*(wypadek|kolizj|zagroż|zagroz|przeszkod|roboty|korek|utrudnien|uwaga|zwierz|zatrzyman|pobocz|awari|unieruchom|stoi na).*")) {
            kind = "danger";
        } else {
            return null;
        }
        String key = kind + "|" + title + "|" + text;
        long now = System.currentTimeMillis();
        if (lastAlert.equals(kind + "|okienko|") && now - lastAlertAt < 30000) return null; // już z okienka
        if (key.equals(lastAlert) && now - lastAlertAt < 90000) return null; // to samo – nie powtarzaj
        lastAlert = key;
        lastAlertAt = now;
        return J.obj("t", "alert", "kind", kind, "title", title, "text", text);
    }

    /** Czy niedawno poszło już takie ostrzeżenie (z powiadomienia) – żeby okienko go nie dublowało. */
    static boolean recentAlert(String kind, long ms) {
        return lastAlert.startsWith(kind + "|") && !lastAlert.endsWith("|okienko|")
                && System.currentTimeMillis() - lastAlertAt < ms;
    }

    /** Okienko wysłało ostrzeżenie – powiadomienie z tym samym rodzajem nie powtórzy go od razu. */
    static void markAlert(String kind) {
        lastAlert = kind + "|okienko|";
        lastAlertAt = System.currentTimeMillis();
    }

    // ------------------------------------------------------------------ pytania „czy nadal jest?”

    private static android.app.PendingIntent yesPi, noPi;
    private static String askKey;
    private static long askAt;

    /** Powiadomienie Yanosika z przyciskami potwierdź / odrzuć → pytanie na radio (albo null). */
    static JSONObject ask(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n.actions == null || n.actions.length < 2) return null;
        android.app.PendingIntent y = null, no = null;
        for (Notification.Action a : n.actions) {
            int v = YanOkno.vote(String.valueOf(a.title));
            if (v == 1 && y == null) y = a.actionIntent;
            else if (v == -1 && no == null) no = a.actionIntent;
        }
        if (y == null || no == null) return null;
        boolean fresh = !sbn.getKey().equals(askKey) || System.currentTimeMillis() - askAt > 120000;
        yesPi = y;
        noPi = no;
        askKey = sbn.getKey();
        askAt = System.currentTimeMillis();
        if (!fresh) return null;
        Bundle ex = n.extras;
        CharSequence ti = ex == null ? null : ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence tx = ex == null ? null : ex.getCharSequence(Notification.EXTRA_TEXT);
        String q = ((ti == null ? "" : ti) + " " + (tx == null ? "" : tx)).trim();
        String all = q.toLowerCase(Locale.ROOT);
        String kind = all.matches(".*(policj|kontrol|patrol|radiow).*") ? "police"
                : all.matches(".*(radar|fotorad|odcinkow|pomiar).*") ? "cam" : "danger";
        add("Pytanie Yanosika w powiadomieniu: " + q);
        return J.obj("t", "yan_ask", "kind", kind, "q", q);
    }

    /** Powiadomienie z pytaniem zniknęło. */
    static boolean askGone(String key) {
        if (key == null || !key.equals(askKey)) return false;
        askKey = null;
        yesPi = noPi = null;
        return true;
    }

    /** Odpowiedź z radia: najpierw przyciskiem w powiadomieniu, inaczej kliknięciem w okienku. */
    static String vote(boolean yes) {
        String res;
        android.app.PendingIntent pi = yes ? yesPi : noPi;
        if (pi != null && System.currentTimeMillis() - askAt < 180000) {
            try {
                pi.send();
                res = "wysłano przyciskiem w powiadomieniu";
            } catch (Exception e) {
                res = "przycisk w powiadomieniu nie zadziałał: " + e.getMessage();
            }
            yesPi = noPi = null;
        } else if (YanOkno.instance != null) {
            res = YanOkno.instance.click(yes);
        } else {
            res = "nie mam jak kliknąć – włącz krok 6 (okienko Yanosika)";
        }
        add("Odpowiedź z radia " + (yes ? "👍 potwierdzam" : "👎 już nie ma") + ": " + res);
        return res;
    }

    // ------------------------------------------------------------------ podgląd

    private static Context appCtx;

    /** Podaj kontekst (usługa telefonu / okienko) – wtedy dziennik zapisuje się też do plików dziennych. */
    static void init(Context c) {
        if (appCtx == null && c != null) {
            appCtx = c.getApplicationContext();
            cleanOld();
        }
    }

    static java.io.File logDir(Context c) {
        java.io.File d = new java.io.File(c.getFilesDir(), "yanosik-dziennik");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** Pliki dni, najnowszy pierwszy (rrrr-mm-dd.txt). */
    static java.io.File[] days(Context c) {
        java.io.File[] f = logDir(c).listFiles((d, n) -> n.endsWith(".txt"));
        if (f == null) return new java.io.File[0];
        java.util.Arrays.sort(f, (a, b) -> b.getName().compareTo(a.getName()));
        return f;
    }

    /** Zawartość dnia – najnowsze wpisy na górze; onlyAlerts = tylko to, co poszło na radio. */
    static String dayText(java.io.File f, boolean onlyAlerts) {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                if (l.trim().isEmpty()) continue;
                if (onlyAlerts && !(l.contains("➡ na radio") || l.contains("Ikonka:") || l.contains("Odpowiedź z radia")))
                    continue;
                lines.add(l);
            }
        } catch (Exception e) {
            return "Nie udało się odczytać: " + e.getMessage();
        }
        if (lines.isEmpty()) return onlyAlerts ? "Tego dnia nic nie poszło na radio." : "Pusto.";
        java.util.Collections.reverse(lines);
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append("\n\n");
        return sb.toString();
    }

    private static void cleanOld() {
        try {
            java.io.File[] f = days(appCtx);
            for (int i = 14; i < f.length; i++) //noinspection ResultOfMethodCallIgnored
                f[i].delete();
        } catch (Exception ignored) {
        }
    }

    static synchronized void add(String s) {
        s = nm(s);
        Date now = new Date();
        String t = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(now);
        log.addFirst(t + "  " + s);
        while (log.size() > 40) log.removeLast();
        if (appCtx != null) {
            try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(
                    new java.io.File(logDir(appCtx), new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now) + ".txt"),
                    true), java.nio.charset.StandardCharsets.UTF_8)) {
                w.write(t + "  " + s.replace('\n', ' ') + "\n");
            } catch (Exception ignored) {
            }
        }
    }

    static synchronized String logText() {
        if (log.isEmpty()) return "Na razie nic. Włącz Yanosika, przejedź się, a tu pojawi się wszystko, co Yanosik wysyła w powiadomieniach.";
        StringBuilder sb = new StringBuilder();
        for (String s : log) sb.append(s).append("\n\n");
        return sb.toString();
    }
}
