package pl.kuba.radiocentrum.telefon;

import android.accessibilityservice.AccessibilityService;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Czyta pływające okienko Yanosika (np. ikona policji + „900 m”), którego Yanosik
 * nie wysyła w powiadomieniach, i przekazuje ostrzeżenie na radio.
 * Patrzy wyłącznie na okna Yanosika – inne aplikacje są pomijane.
 */
public class YanOkno extends AccessibilityService {
    static volatile YanOkno instance;

    private final Handler h = new Handler(Looper.getMainLooper());
    private long lastScan;
    private String lastDump = "";
    private String activeKind = null;   // aktualnie pokazywane ostrzeżenie (null = brak)
    private long goneSince;
    private boolean askActive;
    private int lastDistM = -1;
    private String sentKind;
    private long sentAt;
    private int sentDistM;
    private long lastDistAt;
    private android.graphics.Rect overlay, distRect;

    /** Odpowiedź z radia: „kliknij” w okienku Yanosika przycisk potwierdź / odrzuć. */
    String click(boolean yes) {
        List<AccessibilityWindowInfo> ws;
        try {
            ws = getWindows();
        } catch (Exception e) {
            return "brak dostępu do okien";
        }
        if (ws == null) return "brak okien";
        String res = null;
        for (AccessibilityWindowInfo w : ws) {
            AccessibilityNodeInfo r = null;
            try {
                r = w.getRoot();
            } catch (Exception ignored) {
            }
            if (r == null) continue;
            CharSequence pk = r.getPackageName();
            if (res == null && pk != null && Yanosik.isYanosik(this, pk.toString())) {
                AccessibilityNodeInfo b = find(r, yes ? 1 : -1, 0);
                if (b != null) {
                    boolean ok = b.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    res = (ok ? "kliknięto „" : "nie udało się kliknąć „") + label(b) + "”";
                    b.recycle();
                }
            }
            r.recycle();
        }
        if (res != null) askActive = false;
        return res == null ? "nie znalazłem przycisku w okienku Yanosika" : res;
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo n, int want, int depth) {
        if (n == null || depth > 30) return null;
        if (n.isClickable() && vote(label(n)) == want) return AccessibilityNodeInfo.obtain(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = n.getChild(i);
            } catch (Exception ignored) {
            }
            if (c == null) continue;
            AccessibilityNodeInfo f = find(c, want, depth + 1);
            c.recycle();
            if (f != null) return f;
        }
        return null;
    }

    @Override
    protected void onServiceConnected() {
        instance = this;
        Yanosik.init(this);
        Yanosik.add("Czytanie okienka Yanosika: WŁĄCZONE");
        h.postDelayed(tick, 1500);
    }

    @Override
    public void onDestroy() {
        instance = null;
        h.removeCallbacks(tick);
        super.onDestroy();
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        h.removeCallbacks(tick);
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                PhoneService ps = PhoneService.instance;
                if (ps != null && ps.isConnected()) scan();
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, 1500);
        }
    };

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getPackageName() == null) return;
        PhoneService ps0 = PhoneService.instance;
        if (ps0 == null || !ps0.isConnected()) return; // poza autem nic nie robimy – oszczędzamy baterię
        if (!Yanosik.isYanosik(this, e.getPackageName().toString())) return;
        long now = System.currentTimeMillis();
        if (now - lastScan < 400) return;
        try {
            scan();
        } catch (Throwable ignored) {
        }
    }

    /** Przegląda wszystkie okna Yanosika na ekranie i szuka ostrzeżenia z odległością. */
    private void scan() {
        if (Yanosik.NA_RADIU) return; // ostrzeżenia czyta teraz samo radio
        lastScan = System.currentTimeMillis();
        idText.clear();
        List<String> texts = new ArrayList<>();
        textRects.clear();
        StringBuilder hay = new StringBuilder();
        boolean found = false;
        List<int[]> spans = new ArrayList<>();             // [od, do] tekstów każdego okna Yanosika
        List<android.graphics.Rect> rects = new ArrayList<>();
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
                CharSequence pk = r.getPackageName();
                if (pk != null && Yanosik.isYanosik(this, pk.toString())) {
                    found = true;
                    int before = texts.size();
                    walk(r, texts, hay, 0, new int[]{0});
                    android.graphics.Rect b = new android.graphics.Rect();
                    w.getBoundsInScreen(b);
                    spans.add(new int[]{before, texts.size()});
                    rects.add(b);
                }
                r.recycle();
            }
        }
        if (!found) {
            onGone();
            return;
        }

        // odległość: „900” + „m”, albo „1,2” + „km”, albo „900 m” w jednym polu (nie „km/h”)
        String dist = null;
        for (int i = 0; i < texts.size() && dist == null; i++) {
            String t = texts.get(i);
            if (t.matches("\\d+([.,]\\d+)?\\s?(m|km)")) dist = t;
            else if (t.matches("\\d+([.,]\\d+)?") && i + 1 < texts.size()
                    && texts.get(i + 1).matches("(?i)(m|km)")) dist = t + " " + texts.get(i + 1);
        }

        // okienko = to okno Yanosika, w którym jest odległość; distRect = położenie liczby z odległością
        distRect = null;
        if (dist != null) {
            for (int k = 0; k < spans.size() && distRect == null; k++) {
                int[] sp = spans.get(k);
                for (int i = sp[0]; i < sp[1]; i++)
                    if (dist.startsWith(texts.get(i))) {
                        overlay = rects.get(k);
                        if (i < textRects.size()) distRect = textRects.get(i);
                        break;
                    }
            }
        }

        String dump = android.text.TextUtils.join(" | ", texts);
        String ids = hay.toString();
        if (Yanosik.WAZE) {
            wazeLog(dump, ids);
            wazeAlerts(texts);
            return;
        }
        String sig = dump + " #" + ids;
        if (!sig.equals(lastDump)) {
            lastDump = sig;
            Yanosik.add("[okienko] " + dump + (ids.isEmpty() ? "" : "  ·  " + cut(ids, 300)));
        }

        // pytanie Yanosika: przyciski „potwierdź” i „odrzuć” jednocześnie
        boolean ask = ids.contains("〔TAK〕") && ids.contains("〔NIE〕");
        if (ask && !askActive) {
            askActive = true;
            String q = "";
            for (String t : texts) if (t.contains("?")) q = t;
            String k = activeKind != null ? activeKind : "danger";
            PhoneService ps = PhoneService.instance;
            if (ps != null && ps.isConnected()) {
                ps.sendRaw(J.obj("t", "yan_ask", "kind", k, "q", q));
                Yanosik.add("➡ na radio: pytanie Yanosika " + (q.isEmpty() ? "" : "„" + q + "”"));
            }
        } else if (!ask && askActive) {
            askActive = false;
            PhoneService ps = PhoneService.instance;
            if (ps != null && ps.isConnected()) ps.sendRaw(J.obj("t", "yan_ask_end"));
        }

        if (dist == null) {
            onGone();
            return;
        }
        goneSince = 0;
        final String d = dist;
        final int distM = meters(dist);
        long now = System.currentTimeMillis();
        if (activeKind != null) {
            // nowe ostrzeżenie bez przerwy? – odległość skoczyła bardziej, niż dało się przejechać
            double dt = Math.max(1, (now - lastDistAt) / 1000.0);
            boolean jump = lastDistM > 0 && distM > 0
                    && (distM > lastDistM + 200 || lastDistM - distM > 250 + dt * 45);
            lastDistM = distM;
            lastDistAt = now;
            if (!jump) return; // to samo ostrzeżenie – już obsłużone
            Yanosik.add("Nowe ostrzeżenie w okienku (odległość zmieniła się skokiem)");
        }
        lastDistM = distM;
        lastDistAt = now;
        activeKind = "?";
        classifyNow(d, distM, false);
    }

    private long wazeShotAt;
    private final java.util.Map<String, Long> wazeSent = new java.util.HashMap<>();

    /**
     * Waze pisze ostrzeżenia słowami:
     *  - duże okno zgłoszenia: „Zator” / „1.1 km stąd” / „Piotrkowska, Łódź”,
     *  - pasek na dole: „Progi zwalniające za 30 m”.
     * Każde nowe ostrzeżenie idzie raz na radio (to samo – ponownie dopiero po 3 min).
     */
    private String lastFields = "";

    /** Waze wstawia twarde spacje między liczbą a „m” – zamień na zwykłe, inaczej wzorce nie łapią. */
    private static String nz(String s) {
        return s == null ? null : s.replaceAll("[\\u00A0\\u202F\\u2007\\u2009]", " ").trim();
    }

    private static final java.util.regex.Pattern ZA = java.util.regex.Pattern
            .compile("(?i)^(.+?)\\s+za\\s+(\\d+(?:[.,]\\d+)?\\s*k?m)\\b.*$");
    private static final java.util.regex.Pattern STAD = java.util.regex.Pattern
            .compile("(?i)^\\d+(?:[.,]\\d+)?\\s*k?m\\s+stąd.*$");

    private void wazeAlerts(List<String> texts) {
        String l1 = nz(idText.get("genTakeOverLine1")), l2 = nz(idText.get("genTakeOverLine2"));
        String l3 = nz(idText.get("genTakeOverLine3"));
        String ins = nz(idText.get("INSIGHT_TITLE"));
        // zapasowo – szukaj po samych tekstach, gdyby pola nie miały nazw
        for (int i = 0; i < texts.size(); i++) {
            String t = nz(texts.get(i));
            if (ins == null && ZA.matcher(t).matches()) ins = t;
            if (l2 == null && i > 0 && STAD.matcher(t).matches()) {
                l2 = t;
                l1 = nz(texts.get(i - 1));
                if (i + 1 < texts.size()) l3 = nz(texts.get(i + 1));
            }
        }
        String f = (l1 == null ? "" : "zgłoszenie: " + l1 + " / " + l2 + "  ") + (ins == null ? "" : "pasek: " + ins);
        String fsig = f.replaceAll("\\d+", "#");
        if (!f.isEmpty() && !fsig.equals(lastFields)) Yanosik.add("[Waze pola] " + f);
        lastFields = fsig;
        if (l1 != null && l2 != null && l2.matches("(?s).*\\d.*")) wazeSend(l1, distOf(l2), l3);
        if (ins != null) {
            java.util.regex.Matcher m = ZA.matcher(ins);
            if (m.matches()) wazeSend(m.group(1).trim(), distOf(m.group(2)), null);
        }
    }

    private static int distOf(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(km|m)\\b").matcher(s);
        if (!m.find()) return -1;
        double v = Double.parseDouble(m.group(1).replace(',', '.'));
        return (int) Math.round("km".equals(m.group(2)) ? v * 1000 : v);
    }

    private void wazeSend(String what, int distM, String where) {
        String low = what.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Long at = wazeSent.get(low);
        if (at != null && now - at < 3 * 60000L) return;
        wazeSent.put(low, now);
        String kind = low.matches(".*(policj|patrol|kontrol|radiow|nieoznak|inspekc).*") ? "police"
                : low.matches(".*(fotoradar|radar|kamer|pomiar|odcink).*") ? "cam"
                : low.matches(".*(prog|strefa szkol|połączenie pas|polaczenie pas|przejście|przejscie|rondo|zwęż|zwez).*") ? "info"
                : "danger";
        String txt = (where == null ? "" : where) + (distM > 0 ? " · " + distM + " m" : "");
        Yanosik.add("➡ na radio (Waze): " + what + (distM > 0 ? " za " + distM + " m" : "") + "  [" + kind + "]");
        PhoneService ps = PhoneService.instance;
        if (ps != null && ps.isConnected()) {
            ps.sendRaw(J.obj("t", "alert", "kind", kind, "title", what, "text", txt, "distM", distM, "label", what));
        } else {
            Yanosik.add("   (radio niepołączone – nie wysłano)");
        }
    }

    /**
     * TEST Waze: zapisuje do dziennika, co Waze ma na ekranie. Liczby (odległości, godziny) nie liczą się
     * jako zmiana – inaczej dziennik zapełniłby się co sekundę; zapis jest, gdy zmienią się słowa.
     * Gdy w tekście jest coś o policji / radarze / zagrożeniu – oznacza to i robi zrzut ekranu (max co 15 s).
     */
    private void wazeLog(String dump, String ids) {
        String sig = (dump + " #" + ids).replaceAll("\\d+", "#");
        if (sig.equals(lastDump)) return;
        lastDump = sig;
        String all = (dump + " " + ids).toLowerCase(Locale.ROOT);
        String kind = null;
        if (all.matches("(?s).*(policj|police|patrol|kontrol|radiow|nieoznak).*")) kind = "POLICJA";
        else if (all.matches("(?s).*(fotoradar|radar|kamer|camera|pomiar|odcink).*")) kind = "RADAR";
        else if (all.matches("(?s).*(wypad|kolizj|zagroż|zagroz|hazard|niebezp|przeszk|obiekt na|pojazd na|zatrzym|roboty|prace drog|korek|zwierz|dziur|zamkni|oblodz|mgł|mgl).*")) kind = "ZAGROŻENIE";
        Yanosik.add("[Waze] " + (kind != null ? "⚠ wygląda na: " + kind + " ⇒ " : "")
                + cut(dump, 600) + (ids.isEmpty() ? "" : "  ·  " + cut(ids, 400)));
        long now = System.currentTimeMillis();
        if (kind != null && now - wazeShotAt > 15000) {
            wazeShotAt = now;
            overlay = null; // cały ekran
            shot("waze_" + kind.toLowerCase(Locale.ROOT).replace("ż", "z"));
        }
    }

    /** Rozpoznaj ikonkę; gdy wyszło tylko „po kolorze” (np. ikonki się przenikały) – spróbuj jeszcze raz po 1,5 s. */
    private void classifyNow(final String d, final int distM, final boolean retry) {
        Ikony.classify(this, overlay, distRect, (kind, text, how) -> {
            if (activeKind == null) return; // zdążyło zniknąć
            if (!retry && how.startsWith("kolor")) {
                Yanosik.add("Ikonka niepewna (" + how.split(" · ")[0] + ") – sprawdzam ponownie za 1,5 s");
                h.postDelayed(() -> {
                    if (activeKind != null) classifyNow(d, distM, true);
                }, 1500);
                return;
            }
            activeKind = kind;
            Yanosik.add("Ikonka: " + how);
            if ("ignore".equals(kind)) {
                Yanosik.add("Pomijam – to reklama/punkt (np. stacja, sklep), nie ostrzeżenie");
                return;
            }
            if (Yanosik.recentAlert(kind, 30000)) return; // przyszło już z powiadomienia
            long tn = System.currentTimeMillis();
            if (kind.equals(sentKind) && tn - sentAt < 120000 && distM > 0 && distM <= sentDistM + 300) {
                Yanosik.add("Pomijam powtórkę (to samo ostrzeżenie co przed chwilą)");
                return;
            }
            sentKind = kind;
            sentAt = tn;
            sentDistM = distM;
            String title = "police".equals(kind) ? "Kontrola policji" : "cam".equals(kind) ? "Fotoradar" : "Ostrzeżenie Yanosika";
            JSONObject a = J.obj("t", "alert", "kind", kind, "title", title, "text", text, "distM", distM);
            PhoneService ps = PhoneService.instance;
            if (ps != null && ps.isConnected()) {
                ps.sendRaw(a);
                Yanosik.markAlert(kind);
                Yanosik.add("➡ na radio: " + title + (text.isEmpty() ? "" : " (" + text + ")") + " za " + d);
            }
        });
    }

    /** Zrzut przy ostrzeżeniu z powiadomienia: okienko Yanosika (albo cały ekran) do Pobranych. */
    void shot(final String tag) {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        final android.graphics.Rect wb = overlay;
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult r) {
                    try {
                        android.graphics.Bitmap hw = android.graphics.Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace());
                        android.graphics.Bitmap full = hw == null ? null : hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
                        r.getHardwareBuffer().close();
                        if (full == null) return;
                        String f = Ikony.snapshot(YanOkno.this, full, wb, tag);
                        if (f != null) Yanosik.add("📸 Zrzut przy powiadomieniu: Pobrane/" + f);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onFailure(int code) {
                    Yanosik.add("📸 Zrzut nieudany (" + code + ") – ekran wygaszony?");
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** „2,2 km” → 2200, „400 m” → 400. */
    private static int meters(String d) {
        try {
            String[] p = d.trim().split("\\s+");
            double v = Double.parseDouble(p[0].replace(',', '.'));
            return (int) Math.round(p.length > 1 && p[1].equalsIgnoreCase("km") ? v * 1000 : v);
        } catch (Exception e) {
            return -1;
        }
    }

    /** Ostrzeżenie zniknęło z okienka (po 3 s uznajemy, że minęło). */
    private void onGone() {
        if (activeKind == null) return;
        long now = System.currentTimeMillis();
        if (goneSince == 0) goneSince = now;
        else if (now - goneSince > 3000) {
            activeKind = null;
            goneSince = 0;
            lastDistM = -1;
        }
    }

    /** Etykieta węzła: tekst + opis + nazwa id (to, po czym rozpoznajemy przyciski). */
    private static String label(AccessibilityNodeInfo n) {
        StringBuilder b = new StringBuilder();
        CharSequence t = n.getText();
        if (t != null) b.append(t).append(' ');
        CharSequence d = n.getContentDescription();
        if (d != null) b.append(d).append(' ');
        String id = n.getViewIdResourceName();
        if (id != null) {
            int k = id.indexOf(":id/");
            b.append(k >= 0 ? id.substring(k + 4) : id);
        }
        return b.toString().trim();
    }

    private static final String NO = "(?s).*(odrzu|reject|nie ma|już nie|juz nie|\\bnie\\b|\\bno\\b|dislike|thumb.?down|down.?vote|vote.?down|negative|brak|false|cancel_?report|\\bx\\b).*";
    private static final String YES = "(?s).*(potwierd|confirm|nadal|wciąż|wciaz|\\btak\\b|\\byes\\b|like|thumb.?up|kciuk|up.?vote|vote.?up|positive|hand|rącz|racz|true|\\bjest\\b).*";

    /** 1 = przycisk „potwierdzam”, -1 = „odrzuć / już nie ma”, 0 = inny. */
    static int vote(String label) {
        String l = label.toLowerCase(Locale.ROOT);
        if (l.isEmpty()) return 0;
        if (l.matches(NO)) return -1;
        if (l.matches(YES)) return 1;
        return 0;
    }

    private final List<android.graphics.Rect> textRects = new ArrayList<>();

    /** Teksty z wybranych pól Waze (po nazwie pola), zbierane przy każdym przejściu ekranu. */
    private final java.util.Map<String, String> idText = new java.util.HashMap<>();
    private static final String[] WAZE_IDS = {"INSIGHT_TITLE", "genTakeOverLine1", "genTakeOverLine2", "genTakeOverLine3"};

    private void walk(AccessibilityNodeInfo n, List<String> texts, StringBuilder hay, int depth, int[] cnt) {
        if (n == null || depth > 30 || cnt[0]++ > 300) return;
        int start = texts.size();
        String key = null;
        String vid = n.getViewIdResourceName();
        if (vid != null) for (String k : WAZE_IDS) if (vid.endsWith(k)) key = k;
        CharSequence t = n.getText();
        if (t != null && t.toString().trim().length() > 0) {
            texts.add(t.toString().trim());
            android.graphics.Rect rb = new android.graphics.Rect();
            n.getBoundsInScreen(rb);
            textRects.add(rb);
        }
        CharSequence d = n.getContentDescription();
        if (d != null && d.toString().trim().length() > 0) hay.append(d.toString().trim()).append(' ');
        String id = n.getViewIdResourceName();
        if (id != null) {
            int k = id.indexOf(":id/");
            hay.append(k >= 0 ? id.substring(k + 4) : id).append(' ');
        }
        if (n.isClickable()) {
            String lb = label(n);
            int v = vote(lb);
            if (v == 1) hay.append("〔TAK〕 ");
            else if (v == -1) hay.append("〔NIE〕 ");
            else if (!lb.isEmpty()) hay.append("〔przycisk: ").append(lb).append("〕 ");
            else hay.append("〔przycisk〕 ");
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
        if (key != null && texts.size() > start) {
            idText.put(key, android.text.TextUtils.join(" ", texts.subList(start, texts.size())));
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
