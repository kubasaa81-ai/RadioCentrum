package pl.kuba.radiocentrum.radio;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Yanosik zainstalowany NA RADIU: czyta jego okna (pływające okienko / mapę) i przenosi ostrzeżenia
 * do czarnego pola na Pulpicie. Do tego sam uruchamia Yanosika po odpaleniu silnika i wraca na Pulpit.
 * Włącza się w Ustawieniach radia → Ułatwienia dostępu → „Radio Centrum – ostrzeżenia Yanosika”.
 */
public class YanRadio extends AccessibilityService {

    static volatile YanRadio instance;
    /** Odczyt ostrzeżeń Yanosika do Pulpitu – na razie wyłączony (usługa służy tylko do dzielenia ekranu). */
    /** Czytaj ostrzeżenia Yanosika (do historii w dzienniku). Okienek nie pokazujemy – Yanosik ma swoje. */
    static final boolean READ_YAN = true;
    static final boolean YAN_POPUP = false;
    /**
     * Wszystkie odczyty okien (Yanosik, Waze) idą na osobny wątek – zapytania o okna innych aplikacji
     * potrafią czekać kilka sekund i wtedy zawieszały ekran radia.
     */
    private static Handler yanH;

    private static synchronized Handler yanH() {
        if (yanH == null) {
            android.os.HandlerThread t = new android.os.HandlerThread("rc-yanosik");
            t.start();
            yanH = new Handler(t.getLooper());
        }
        return yanH;
    }

    private final Handler h = yanH();
    private long lastScan;
    private String lastDump = "";
    private String alertKey = "";
    private android.graphics.Rect iconRect;
    private int lastDistM = -1;
    private long alertAt;
    private final java.util.HashMap<String, Long> recent = new java.util.HashMap<>();

    @Override
    protected void onServiceConnected() {
        instance = this;
        AccWatch.log("Pomocnik radia (podział ekranu): WŁĄCZONY");
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            h.removeCallbacks(yanWinCheck);
            h.postDelayed(yanWinCheck, 400);
        }
        if (LOG_WAZE) {
            long t = System.currentTimeMillis();
            h.removeCallbacks(wazeLater);
            h.postDelayed(wazeLater, t - lastWaze >= 1000 ? 0 : 1000);
        }
        if (!READ_YAN) return; // odczyt Yanosika na razie wyłączony
        long now = System.currentTimeMillis();
        // nigdy nie czytamy okien tutaj (na ekranie radia) – tylko zlecamy wątkowi w tle
        h.removeCallbacks(scanLater);
        h.postDelayed(scanLater, now - lastScan < 500 ? 500 : 0);
    }

    private final Runnable scanLater = this::scan;

    /** Test: zapisuj do dziennika, co Waze pokazuje tekstem (policja, fotoradar, zagrożenie…). */
    static final boolean LOG_WAZE = false; // test Waze skończony – czytanie okien Waze tylko obciążało radio
    private long lastWaze;
    private String lastWazeSig = "";
    private final Runnable wazeLater = this::wazeScan;

    private void wazeScan() {
        lastWaze = System.currentTimeMillis();
        List<String> texts = new ArrayList<>();
        StringBuilder hay = new StringBuilder();
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                CharSequence pk = r.getPackageName();
                if (pk != null && WAZE.contentEquals(pk)) walk(r, texts, hay, 0, new int[]{0});
                r.recycle();
            }
        } catch (Exception ignored) {
        }
        if (texts.isEmpty() && hay.length() == 0) return;
        String dump = android.text.TextUtils.join(" | ", texts).replace('\u00A0', ' ').replace('\u202F', ' ');
        // tylko gdy zmienią się słowa (same liczby – prędkość, metry, czas – nie zapychają dziennika)
        String sig = dump.replaceAll("\\d+", "#");
        if (sig.equals(lastWazeSig)) return;
        lastWazeSig = sig;
        AccWatch.log("[Waze] " + cut(dump, 500) + "  ·  " + cut(hay.toString().trim(), 250));
    }

    // ---------------------------------------------------------------- odczyt

    static boolean isYan(CharSequence pk) {
        return pk != null && pk.toString().toLowerCase(Locale.ROOT).contains("yanosik");
    }

    private void scan() {
        lastScan = System.currentTimeMillis();
        List<String> texts = new ArrayList<>();
        StringBuilder hay = new StringBuilder();
        boolean found = false;
        List<AccessibilityWindowInfo> ws = null;
        try {
            ws = getWindows();
        } catch (Exception ignored) {
        }
        if (ws != null) {
            for (AccessibilityWindowInfo w : ws) {
                AccessibilityNodeInfo r = null;
                try {
                    r = w.getRoot();
                } catch (Exception ignored) {
                }
                if (r == null) continue;
                if (isYan(r.getPackageName())) {
                    found = true;
                    walk(r, texts, hay, 0, new int[]{0});
                    try { // gdzie na ekranie jest ikona ostrzeżenia (do rozpoznania obrazka)
                        List<AccessibilityNodeInfo> ic = r.findAccessibilityNodeInfosByViewId(r.getPackageName() + ":id/overlayInformIcon");
                        if (ic != null && !ic.isEmpty()) {
                            android.graphics.Rect rc = new android.graphics.Rect();
                            ic.get(0).getBoundsInScreen(rc);
                            iconRect = rc;
                        }
                    } catch (Exception ignored) {
                    }
                }
                r.recycle();
            }
        }
        if (!found) {
            gone();
            return;
        }
        String dump = android.text.TextUtils.join(" | ", texts);
        String ids = hay.toString().trim();
        // do dziennika (na telefonie) – tylko gdy zmienią się słowa, nie same liczby
        String sig = (dump + " #" + ids).replaceAll("\\d+", "#");
        if (!sig.equals(lastDump)) {
            lastDump = sig;
            AccWatch.log("[Yanosik] " + cut(dump, 400) + (ids.isEmpty() ? "" : "  ·  " + cut(ids, 300)));
        }

        // Prawdziwe ostrzeżenia Yanosika to okienka „overlayInform…” / „overlayUndercover…”.
        // Stały mały widżet „overlayNearest…” (najbliższy punkt + prędkość) pomijamy.
        boolean inform = ids.contains("overlayInform") || ids.contains("Undercover");
        if (!inform) {
            gone();
            return;
        }
        // podziękowanie od innego kierowcy („Dzięki za pomoc!”, awatar) – to nie ostrzeżenie, nie czytamy
        if (ids.contains("overlayAvatarView") || dump.toLowerCase(Locale.ROOT).contains("dzięki za pomoc")) {
            alertKey = "";
            return;
        }
        int distM = -1;
        List<String> info = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            String t = nz(texts.get(i));
            if (distM < 0 && t.matches("(?i)\\d+([.,]\\d+)?\\s?(m|km)")) distM = dist(t);
            else if (!t.matches("[\\d\\s.,]*") && !t.matches("(?i)m|km")) info.add(t);
        }
        String all = (dump + " " + ids).toLowerCase(Locale.ROOT);
        String label = ids.contains("Undercover") ? "Nieoznakowany radiowóz" : labelOf(all);
        boolean iconOnly = label.isEmpty();
        if (iconOnly) label = ids.contains("SpeedLimit") ? "Ostrzeżenie z ograniczeniem prędkości (np. fotoradar/kontrola)"
                : ids.contains("InformConfirm") ? "Ostrzeżenie do potwierdzenia (Yanosik pyta, czy nadal jest)"
                : "Ostrzeżenie (Yanosik pokazał tylko ikonę)";
        String details = android.text.TextUtils.join(", ", info);
        String key = label + "|" + details;
        long now = System.currentTimeMillis();
        Long was = recent.get(key);
        // to samo okienko wciąż na ekranie (zmienia się tylko odległość) – nic nie mów ani nie zapisuj
        if (key.equals(alertKey)) return;
        // okienko pojawiło się znowu: z napisem nie powtarzaj przez 3 min, same ikony przez 1 min
        if (was != null && now - was < (iconOnly ? 60000 : 180000)) {
            alertKey = key;
            return;
        }
        alertKey = key;
        alertAt = now;
        recent.put(key, now);
        boolean ask = iconOnly && ids.contains("InformConfirm");
        // Yanosik pyta „czy nadal jest?” już PRZED punktem (np. prace drogowe za 250 m) – to też ostrzeżenie do
        // powiedzenia; milczymy tylko, gdy pyta po minięciu (brak odległości / 0 m)
        boolean confirm = ask && distM <= 0;
        if (ask && !confirm) {
            iconOnly = true;
            label = "Ostrzeżenie";
        }
        final String fLabel = label, fIds = ids, fAll = all;
        final int fDist = distM;
        final List<String> fInfo = info;
        // ogólny napis („Zagrożenie”, „Utrudnienie”) – ikona mówi dokładniej (np. roboty drogowe)
        boolean generic = !iconOnly && (label.equals("Zagrożenie") || label.equals("Utrudnienie"));
        if (generic && !confirm) {
            IkonaYanosika.capture(this, iconRect, (icon, isig) -> {
                if (icon != null) AccWatch.log("Yanosik: napis „" + fLabel + "”, ikona: " + icon);
                finish(icon != null ? icon : fLabel, fIds, fInfo, fDist, fAll, false);
            });
        } else if (iconOnly && !confirm) {
            // sam obrazek: 1) rozpoznaj ikonę z ekranu, 2) jak się nie da – baza fotoradarów/kamer przed autem
            IkonaYanosika.capture(this, iconRect, (icon, isig) -> {
                String g = icon, src = "ikona";
                if (g == null) {
                    g = Fotoradary.guessAhead(fDist);
                    src = "baza";
                    if (g != null && isig != null) IkonaYanosika.learn(this, g, isig); // zapamiętaj wygląd tej ikony
                }
                if (g != null) AccWatch.log("Yanosik: rozpoznano (" + src + "): " + g);
                finish(g != null ? g : fLabel, fIds, fInfo, fDist, fAll, false);
            });
        } else {
            finish(label, ids, info, distM, all, confirm);
            // pytanie „czy nadal jest?” też ma ikonę rodzaju zagrożenia – zapisz ją jako próbkę (bez mówienia)
            if (confirm) IkonaYanosika.capture(this, iconRect, (icon, isig) -> {
                if (icon != null) AccWatch.log("Yanosik: pytanie dotyczyło: " + icon);
            });
        }
    }

    private void finish(String label, String ids, List<String> info, int distM, String all, boolean confirm) {
        String details = android.text.TextUtils.join(", ", info);
        String where = distM < 0 ? "" : distM >= 1000
                ? String.format(Locale.US, " za %.1f km", distM / 1000.0).replace(".0 km", " km") : " za " + distM + " m";
        AccWatch.log("⚠ Yanosik: " + label + (details.isEmpty() ? "" : " – " + details) + where);
        // „czy nadal jest?” po minięciu punktu – tylko do dziennika, nie mówimy
        if (!confirm && getSharedPreferences("rc", MODE_PRIVATE).getBoolean("yanSay", true)) {
            String phrase = spoken(ids, label, info, distM);
            boolean ok = BiegGlos.sayText(phrase);
            AccWatch.log("Yanosik → mówię: „" + phrase + "”" + (ok ? "" : " (brak syntezatora mowy)"));
        }
        if (YAN_POPUP && !Boolean.TRUE.equals(yanOnTop())) Popup.showAlert(this, kindOf(all), all, distM, label);
    }

    private void gone() {
        alertKey = "";
        lastDistM = -1;
    }

    /** Krótko do powiedzenia na głos, np. „Nieoznakowany radiowóz, BMW, za 2 kilometry”. */
    private static String spoken(String ids, String label, List<String> info, int distM) {
        String what;
        if (ids.contains("Undercover")) {
            what = "Nieoznakowany radiowóz";
            if (!info.isEmpty() && !"inny".equalsIgnoreCase(info.get(0).trim())) what += ", " + info.get(0);
        } else if (label.startsWith("Ostrzeżenie z ograniczeniem")) what = "Uwaga, kontrola prędkości";
        else if (label.startsWith("Ostrzeżenie do potwierdzenia")) what = "Uwaga, zgłoszenie";
        else if (label.startsWith("Ostrzeżenie")) what = "Uwaga, ostrzeżenie";
        else what = label;
        return what + (distM < 0 ? "" : ", za " + distWords(distM));
    }

    private static String distWords(int m) {
        if (m < 1000) return (Math.round(m / 50.0) * 50) + " metrów";
        double km = Math.round(m / 500.0) / 2.0;
        if (km == 1.5) return "półtora kilometra";
        if (km != Math.floor(km)) return String.valueOf(km).replace('.', ',') + " kilometra";
        int k = (int) km;
        int t = k % 10, h = k % 100;
        return k == 1 ? "kilometr" : (t >= 2 && t <= 4 && (h < 12 || h > 14)) ? k + " kilometry" : k + " kilometrów";
    }

    private static String kindName(String kind) {
        return "police".equals(kind) ? "Policja" : "cam".equals(kind) ? "Fotoradar" : "Zagrożenie";
    }

    private static String kindOf(String low) {
        if (low.matches("(?s).*(policj|kontrol|patrol|radiow|nieoznak|undercover|inspekc|itd).*")) return "police";
        if (low.matches("(?s).*(fotoradar|radar|odcink|pomiar|kamer).*")) return "cam";
        return "danger";
    }

    /** Napis z Yanosika, jeśli podał rodzaj słowami; pusty = napis dobierze Pulpit po rodzaju. */
    private static String labelOf(String low) {
        String[][] w = {
                {"odcinkow", "Odcinkowy pomiar"}, {"czerwon", "Kamera na światłach"}, {"światł", "Kamera na światłach"},
                {"fotoradar", "Fotoradar"}, {"nieoznak", "Nieoznakowana policja"},
                {"kontrol", "Kontrola prędkości"}, {"inspekc", "Inspekcja"}, {"wypad", "Wypadek"},
                {"robot", "Roboty drogowe"}, {"prace drog", "Roboty drogowe"}, {"korek", "Korek"},
                {"utrudn", "Utrudnienie"}, {"zatrzyman", "Zatrzymany pojazd"}, {"zwierz", "Zwierzę na drodze"},
                {"zagroż", "Zagrożenie"}};
        for (String[] x : w) if (low.contains(x[0])) return x[1];
        return "";
    }

    private static String nz(String s) {
        return s == null ? "" : s.replaceAll("[\\u00A0\\u202F\\u2007\\u2009]", " ").trim();
    }

    private static int dist(String s) {
        Matcher m = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(km|m)", Pattern.CASE_INSENSITIVE).matcher(nz(s));
        if (!m.find()) return -1;
        double v = Double.parseDouble(m.group(1).replace(',', '.'));
        return (int) Math.round(m.group(2).equalsIgnoreCase("km") ? v * 1000 : v);
    }

    private void walk(AccessibilityNodeInfo n, List<String> texts, StringBuilder hay, int depth, int[] cnt) {
        if (n == null || depth > 30 || cnt[0]++ > 400) return;
        CharSequence t = n.getText();
        if (t != null && t.toString().trim().length() > 0) texts.add(t.toString().trim());
        CharSequence d = n.getContentDescription();
        if (d != null && d.toString().trim().length() > 0) hay.append(d.toString().trim()).append(' ');
        String id = n.getViewIdResourceName();
        if (id != null) {
            int k = id.indexOf(":id/");
            hay.append(k >= 0 ? id.substring(k + 4) : id).append(' ');
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = n.getChild(i);
            } catch (Exception ignored) {
            }
            if (c == null) continue;
            walk(c, texts, hay, depth + 1, cnt);
            c.recycle();
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    // ---------------------------------------------------------------- uruchamianie

    /** Nazwa pakietu Yanosika zainstalowanego w radiu (albo null). */
    static String pkg(Context c) {
        try {
            for (android.content.pm.ApplicationInfo ai : c.getPackageManager().getInstalledApplications(0)) {
                if (ai.packageName.toLowerCase(Locale.ROOT).contains("yanosik")
                        && c.getPackageManager().getLaunchIntentForPackage(ai.packageName) != null) return ai.packageName;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Yanosik uruchomiony już w tej jeździe – drugi raz sam go nie włączamy (dopiero po wyjęciu kluczyka). */
    private static boolean startedThisTrip;

    /** Kluczyk wyjęty – przy następnym starcie znów raz włączymy Yanosika. */
    static void newTrip() {
        startedThisTrip = false;
    }

    static boolean startedThisTrip() {
        return startedThisTrip;
    }

    /** Czy na ekranie (na wierzchu) jest teraz Yanosik. null = nie wiadomo (odczyt wyłączony). */
    static Boolean yanOnTop() {
        YanRadio y = instance;
        if (y == null) return null;
        try {
            AccessibilityNodeInfo r = y.getRootInActiveWindow();
            if (r == null) return null;
            boolean yes = isYan(r.getPackageName());
            r.recycle();
            return yes;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * RAZ na jazdę włącz Yanosika w radiu i zostaw go na wierzchu (Pulpit tylko gdy sam go wybierzesz).
     * Zwykle robi to już start radia (AutoStart: radio FM → Yanosik); tu tylko na wypadek, gdyby się nie udało.
     */
    static void start(Context c) {
        if (c == null || startedThisTrip) return;
        final Context app = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(() -> launchNow(app), 4000);
    }

    /** Otwórz Yanosika teraz (na wierzch) i zapamiętaj, że w tej jeździe już był. */
    static boolean launchNow(Context c) {
        if (c == null) return false;
        Context app = c.getApplicationContext();
        String p = pkg(app);
        if (p == null) {
            AccWatch.log("Nie ma Yanosika w radiu");
            return false;
        }
        startedThisTrip = true;
        try {
            Intent i = app.getPackageManager().getLaunchIntentForPackage(p);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
            AccWatch.log("Włączam Yanosika w radiu (zostaje na ekranie)");
            return true;
        } catch (Exception e) {
            AccWatch.log("Nie udało się włączyć Yanosika w radiu: " + e.getMessage());
            return false;
        }
    }

    private static void say(Context app, String t) {
        AccWatch.log(t);
        try {
            android.widget.Toast.makeText(app, t, android.widget.Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {
        }
    }

    /**
     * Podzielony ekran: Pulpit po lewej, Yanosik po prawej.
     * Sposób 1: Pulpit otwierany od razu „w lewej połowie” (opcja startu okna).
     * Sposób 2 (gdy 1 nie zadziała): usługa ułatwień dostępu robi to samo co przytrzymanie „ostatnich aplikacji”.
     * Na koniec Yanosik otwierany „obok” (FLAG_ACTIVITY_LAUNCH_ADJACENT) w prawej połowie.
     */
    static final String WAZE = "com.waze";

    static boolean installed(Context c, String p) {
        try {
            return c.getPackageManager().getLaunchIntentForPackage(p) != null;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- pomocnik sam się włącza

    static String myId(Context c) {
        return new android.content.ComponentName(c, YanRadio.class).flattenToString();
    }

    /** Czy pomocnik jest zaznaczony w Ułatwieniach dostępu (nawet jeśli jeszcze nie wystartował). */
    static boolean enabledInSettings(Context c) {
        try {
            String s = android.provider.Settings.Secure.getString(c.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(YanRadio.class.getName());
        } catch (Exception e) {
            return false;
        }
    }

    static boolean canWriteSecure(Context c) {
        return c.checkCallingOrSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private static boolean suTried;

    /**
     * Pomocnik wyłączony (radio wyłącza go po uśpieniu / restarcie) → włącz go z powrotem samemu.
     * Wymaga uprawnienia WRITE_SECURE_SETTINGS: radio z rootem nada je samo (su), inaczej raz przez ADB.
     * @return true = wpisane do ustawień
     */
    static boolean ensureOn(Context c) {
        final Context app = c.getApplicationContext();
        if (instance != null) return true;
        if (!canWriteSecure(app) && !suTried) {
            suTried = true;
            try { // radio z rootem: nadaj sobie uprawnienie
                Process pr = Runtime.getRuntime().exec(new String[]{"su", "-c",
                        "pm grant " + app.getPackageName() + " android.permission.WRITE_SECURE_SETTINGS"});
                pr.waitFor();
                AccWatch.log("Pomocnik: root " + (canWriteSecure(app) ? "nadał uprawnienie ✅" : "nie nadał uprawnienia"));
            } catch (Throwable t) {
                AccWatch.log("Pomocnik: radio bez roota (" + t.getMessage() + ")");
            }
        }
        if (!canWriteSecure(app)) return false;
        try {
            android.content.ContentResolver cr = app.getContentResolver();
            String key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
            String cur = android.provider.Settings.Secure.getString(cr, key);
            String me = myId(app);
            if (cur == null || !cur.contains(YanRadio.class.getName())) {
                cur = (cur == null || cur.isEmpty()) ? me : cur + ":" + me;
                android.provider.Settings.Secure.putString(cr, key, cur);
            }
            android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            AccWatch.log("Pomocnik podziału ekranu włączony automatycznie ✅");
            return true;
        } catch (Throwable t) {
            AccWatch.log("Pomocnik: nie udało się włączyć: " + t.getMessage());
            return false;
        }
    }

    /** Pulpit po lewej, wybrana aplikacja (np. Waze) po prawej. */
    static void splitWith(Context c, final String p, final String name) {
        splitWith(c, p, name, 0);
    }

    private static void splitWith(Context c, final String p, final String name, final int waited) {
        final Context app = c.getApplicationContext();
        if (!installed(app, p)) {
            say(app, "Nie ma " + name + " w radiu");
            return;
        }
        if (instance == null && !MainActivity.inSplit()) {
            if (waited == 0) {
                new Thread(() -> ensureOn(app), "rc-pomocnik").start();
            }
            if (waited < 25) { // po starcie radio podłącza pomocnika z opóźnieniem – czekamy do 25 s
                new Handler(Looper.getMainLooper()).postDelayed(() -> splitWith(app, p, name, waited + 1), 1000);
                return;
            }
            say(app, enabledInSettings(app)
                    ? "Pomocnik jest włączony, ale radio go nie uruchomiło – wyłącz go i włącz ponownie w ☰ Więcej"
                    : "Radio wyłączyło „Pomocnika podziału ekranu” – włącz w ☰ Więcej (instrukcja, jak włączać się sam, jest w menu)");
            return;
        }
        final Handler hh = new Handler(Looper.getMainLooper());
        if (MainActivity.inSplit()) { // już podzielony – tylko aplikacja obok
            openRight(app, p, name, 0);
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 24) {
            say(app, "Ten Android nie umie dzielić ekranu");
            return;
        }
        boolean way1 = false; // sposób 1 na tym radiu nie działa (przypinał złą aplikację)
        try {
            app.startActivity(new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Exception ignored) {
        }
        hh.postDelayed(() -> {
            if (MainActivity.inSplit()) {
                say(app, "Ekran podzielony – otwieram " + name + " obok");
                openRight(app, p, name, 0);
                return;
            }
            YanRadio y = instance;
            if (y == null) {
                say(app, (way1 ? "Sposób 1 nie zadziałał. " : "")
                        + "Włącz w ☰ Więcej „Pomocnik podziału ekranu” – wtedy radio podzieli ekran samo");
                return;
            }
            try {
                app.startActivity(new Intent(app, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            } catch (Exception ignored) {
            }
            hh.postDelayed(() -> {
                if (!MainActivity.pulpitOnTop()) { // na wierzchu nie Pulpit – nie dziel, bo przypiąłby inną aplikację
                    say(app, "Pulpit nie jest na wierzchu – stuknij jeszcze raz „Waze obok”");
                    return;
                }
                boolean ok = false;
                try {
                    ok = y.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
                } catch (Exception ignored) {
                }
                if (!ok) {
                    say(app, "Radio nie pozwoliło podzielić ekranu (sposób 2)");
                    return;
                }
                hh.postDelayed(() -> {
                    if (!MainActivity.inSplit()) { // przypiął coś innego niż Pulpit – cofnij
                        try {
                            y.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN);
                        } catch (Exception ignored) {
                        }
                        say(app, "Radio przypięło inną aplikację – cofam. Stuknij jeszcze raz „Waze obok” na Pulpicie");
                        return;
                    }
                    // Pulpit jest w lewej połowie, prawa czeka na aplikację – zwykłe otwarcie trafia na prawo
                    say(app, "Pulpit po lewej – otwieram " + name + " po prawej");
                    openRight(app, p, name, 0);
                }, 1500);
            }, 1500);
        }, 1500);
    }

    /** Sposób 1: otwórz Pulpit od razu jako lewą (główną) połowę podzielonego ekranu. */
    private static boolean dockPulpit(Context app) {
        try {
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            java.lang.reflect.Method m = android.app.ActivityOptions.class
                    .getMethod("setLaunchWindowingMode", int.class);
            m.invoke(o, 3); // WINDOWING_MODE_SPLIT_SCREEN_PRIMARY
            app.startActivity(new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), o.toBundle());
            return true;
        } catch (Throwable t) {
            AccWatch.log("Sposób 1 podziału niedostępny: " + t);
            try {
                app.startActivity(new Intent(app, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            } catch (Exception ignored) {
            }
            return false;
        }
    }

    // ---------------------------------------------------------------- okienko pływające Yanosika (test)

    private String lastYanWin = "";
    private final Runnable yanWinCheck = this::yanWinCheck;

    /** Zapisuje w dzienniku, kiedy okno Yanosika (pełne albo pływające) pojawia się i znika. */
    private void yanWinCheck() {
        String now = windows(this, true);
        if (now.equals(lastYanWin)) return;
        lastYanWin = now;
        AccWatch.log(now.isEmpty() ? "[Yanosik] brak okna Yanosika na ekranie" : "[Yanosik] na ekranie: " + now);
    }

    /** Lista okien na ekranie: pakiet, typ, rozmiar. onlyYan = tylko Yanosik. */
    static String windows(YanRadio y, boolean onlyYan) {
        if (y == null) return onlyYan ? "" : "(pomocnik wyłączony – nie widzę okien)";
        StringBuilder sb = new StringBuilder();
        try {
            for (AccessibilityWindowInfo w : y.getWindows()) {
                AccessibilityNodeInfo r = null;
                try {
                    r = w.getRoot();
                } catch (Exception ignored) {
                }
                CharSequence pk = r == null ? null : r.getPackageName();
                if (r != null) r.recycle();
                if (onlyYan && !isYan(pk)) continue;
                android.graphics.Rect b = new android.graphics.Rect();
                w.getBoundsInScreen(b);
                String type;
                switch (w.getType()) {
                    case AccessibilityWindowInfo.TYPE_APPLICATION: type = "aplikacja"; break;
                    case AccessibilityWindowInfo.TYPE_SYSTEM: type = "systemowe/pływające"; break;
                    case AccessibilityWindowInfo.TYPE_INPUT_METHOD: type = "klawiatura"; break;
                    case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: type = "pasek podziału"; break;
                    default: type = "typ " + w.getType();
                }
                if (sb.length() > 0) sb.append(onlyYan ? "; " : "\n");
                sb.append(pk == null ? "?" : pk).append(" · ").append(type)
                        .append(" · ").append(b.width()).append('x').append(b.height())
                        .append(" @").append(b.left).append(',').append(b.top);
            }
        } catch (Exception e) {
            sb.append("błąd: ").append(e);
        }
        return sb.toString();
    }

    /** Czy okno danej aplikacji jest teraz na ekranie (odczyt przez pomocnika). */
    static boolean visible(String p) {
        YanRadio y = instance;
        if (y == null) return false;
        try {
            for (AccessibilityWindowInfo w : y.getWindows()) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                CharSequence pk = r.getPackageName();
                r.recycle();
                if (pk != null && pk.toString().equals(p)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Otwórz aplikację w prawej połowie; sprawdź po 2,5 s, a jak jej nie ma – spróbuj innym sposobem (do 4 razy). */
    private static void openRight(final Context app, final String p, final String name, final int attempt) {
        if (attempt % 2 == 0) launchRight(app, p);
        else launchAdjacent(app, p);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (visible(p)) {
                AccWatch.log(name + " po prawej ✅ (próba " + (attempt + 1) + ")");
                new Handler(Looper.getMainLooper()).postDelayed(() -> narrowRight(app), 1200);
                return;
            }
            if (attempt < 3) openRight(app, p, name, attempt + 1);
            else say(app, name + " nie chce się otworzyć po prawej – wybierz je z listy po prawej stronie");
        }, 2500);
    }

    /**
     * Przesuń pasek podziału w prawo (jak palcem): Pulpit szerszy, Waze wąskie.
     * Android zatrzaśnie pasek w najbliższym dozwolonym miejscu (ok. 2/3 ekranu).
     */
    static void narrowRight(Context c) {
        YanRadio y = instance;
        if (y == null || android.os.Build.VERSION.SDK_INT < 24) return;
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            ((android.view.WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            float w = dm.widthPixels, h = dm.heightPixels;
            // 1) przytrzymaj pasek 0,4 s, 2) przeciągnij w prawo – jak palcem
            float x0 = w * 0.5f, y0 = h * 0.55f;
            android.graphics.Path hold = new android.graphics.Path();
            hold.moveTo(x0, y0);
            hold.lineTo(x0 + 1, y0);
            android.accessibilityservice.GestureDescription.StrokeDescription s1 =
                    new android.accessibilityservice.GestureDescription.StrokeDescription(hold, 0, 400, true);
            android.graphics.Path drag = new android.graphics.Path();
            drag.moveTo(x0 + 1, y0);
            drag.lineTo(w * 0.70f, y0);
            android.accessibilityservice.GestureDescription.StrokeDescription s2 = s1.continueStroke(drag, 0, 800, false);
            final AccessibilityService.GestureResultCallback cb = new AccessibilityService.GestureResultCallback() {
                @Override
                public void onCompleted(android.accessibilityservice.GestureDescription d) {
                    AccWatch.log("Pasek podziału: gest wykonany");
                }

                @Override
                public void onCancelled(android.accessibilityservice.GestureDescription d) {
                    AccWatch.log("Pasek podziału: gest przerwany przez system");
                }
            };
            boolean ok = y.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(s1).build(),
                    new AccessibilityService.GestureResultCallback() {
                        @Override
                        public void onCompleted(android.accessibilityservice.GestureDescription d) {
                            y.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                                    .addStroke(s2).build(), cb, null);
                        }

                        @Override
                        public void onCancelled(android.accessibilityservice.GestureDescription d) {
                            AccWatch.log("Pasek podziału: przytrzymanie przerwane");
                        }
                    }, null);
            AccWatch.log(ok ? "Przesuwam pasek podziału w prawo (Pulpit szerszy)" : "Nie udało się przesunąć paska podziału – włącz pomocnika ponownie (nowe uprawnienie: gesty)");
        } catch (Exception e) {
            AccWatch.log("Pasek podziału: " + e.getMessage());
        }
    }

    /** Pulpit już w lewej połowie: otwórz aplikację zwyczajnie (nie z Pulpitu) – Android kładzie ją w prawej połowie. */
    private static void launchRight(Context app, String p) {
        try {
            Intent i = app.getPackageManager().getLaunchIntentForPackage(p);
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            app.startActivity(i);
        } catch (Exception e) {
            AccWatch.log("Nie udało się otworzyć aplikacji po prawej: " + e.getMessage());
        }
    }

    private static void launchAdjacent(Context app, String p) {
        try {
            Intent i = app.getPackageManager().getLaunchIntentForPackage(p);
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
            // otwieramy Z Pulpitu (lewa połowa) – wtedy Android kładzie aplikację w DRUGIEJ, prawej połowie
            Context from = MainActivity.pulpit();
            (from != null ? from : app).startActivity(i);
        } catch (Exception e) {
            AccWatch.log("Nie udało się otworzyć aplikacji obok: " + e.getMessage());
        }
    }
}
