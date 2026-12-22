package pl.kuba.radiocentrum.radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;

import java.util.Locale;

/**
 * Odbiór danych z modułu CAN (Raise VW PQ) przez systemową usługę radia „canbus_service”.
 * Usługa ma DWIE listy słuchaczy i dane dostaje ostatni z każdej listy. Fabryczna aplikacja CAN
 * jest na pierwszej (setCanbusInterface = 3), my dopisujemy się do drugiej (setCanbusInterface_other = 5),
 * więc obie aplikacje dostają dane naraz. Nic nie wysyłamy do auta.
 * Ramka 0x41 (informacje o aucie): paliwo [12] w litrach, przebieg [9..11], temperatura [7..8].
 */
final class CanBus {
    private CanBus() {
    }

    private static final String SVC = "android.os.ICanbusService";
    private static final String CB = "android.os.ICanbusInterface";
    private static final int TX_SET_OTHER = 5;       // setCanbusInterface_other (druga lista)
    private static final int TX_REMOVE_OTHER = 6;    // removeCanbusInterface_other
    private static final int TX_SET_VALUE = 1;       // setValue(byte[]) – wysyłka do modułu CAN
    /**
     * Zapytanie „podaj dane auta” (paliwo, obroty, przebieg, temp.) – dokładnie to samo, co fabryczna
     * aplikacja wysyła co 1,5 s przy otwartym ekranie „car information”: 2E 90 02 41 02 + suma.
     * To tylko prośba o dane do modułu CAN, nic nie zmienia w aucie.
     */
    private static final byte[] REQ_CARINFO = {0x2E, (byte) 0x90, 0x02, 0x41, 0x02, 0x2A};
    static volatile int requests;
    private static int pollN;
    private static final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!wanted || !registered) return;
            // gdy fabryczny ekran jest otwarty, on już pyta – nie dublujemy
            if (System.currentTimeMillis() - at > 300) request(); // obroty na bieżąco (ok. 2–3 razy na sekundę)
            // stany (ręczny, pasy, spryskiwacze) – po aktualizacji modułu przychodzą tylko na prośbę
            if (++pollN % 5 == 0) ask(0x41, 0x01);
            if (driverBelt == null && pollN % 10 == 3) ask(0x7D, 0x06); // stan pasa kierowcy, gdy jeszcze nieznany
            io.postDelayed(this, rpm > 0 ? 400 : 2000); // przy pracującym silniku częściej – do podpowiedzi biegu
        }
    };

    private static void request() {
        send(REQ_CARINFO);
    }

    private static void send(byte[] q) {
        IBinder svc = svcRef;
        if (svc == null) return;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(SVC);
            d.writeByteArray(q);
            svc.transact(TX_SET_VALUE, d, r, 0);
            r.readException();
            requests++;
        } catch (Throwable e) {
            status = "zapytanie o dane nie poszło: " + e.getClass().getSimpleName();
        } finally {
            d.recycle();
            r.recycle();
        }
    }
    private static final int TX_ON_RESULT = 1;       // ICanbusInterface.onResult(byte[], int)

    static volatile int fuelL = -1;
    static volatile int mileageKm = -1;
    static volatile double outTemp = Double.NaN;
    static volatile long at;
    static volatile boolean registered;
    static volatile String status = "nie połączono";

    private static Context app;
    private static final Handler h = new Handler(Looper.getMainLooper());
    /**
     * Osobny wątek na rozmowę z usługą CAN. Gdy fabryczna aplikacja CAN się zawiesi, jej usługa przestaje
     * odpowiadać – wcześniej blokowało to główny wątek Radio Centrum i Android zamykał aplikację („nie odpowiada”).
     */
    private static final Handler io;

    static {
        android.os.HandlerThread t = new android.os.HandlerThread("rc-can");
        t.start();
        io = new Handler(t.getLooper());
    }
    private static final byte[] buf = new byte[512];
    private static int bufLen;
    private static IBinder svcRef;
    private static volatile boolean wanted;
    // podgląd surowych danych
    static volatile int chunks, frames;
    static volatile String lastChunk = "–";
    private static final java.util.TreeMap<Integer, String> lastByCmd = new java.util.TreeMap<>();

    private static final Binder callback = new Binder() {
        {
            attachInterface(null, CB);
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code == TX_ON_RESULT) {
                try {
                    data.enforceInterface(CB);
                    byte[] b = data.createByteArray();
                    int len = data.readInt();
                    if (b != null) feed(b, Math.min(Math.max(len, 0) == 0 ? b.length : len, b.length));
                } catch (Throwable ignored) {
                }
                if (reply != null) reply.writeNoException();
                return true;
            }
            try {
                return super.onTransact(code, data, reply, flags);
            } catch (Throwable t) {
                return false;
            }
        }
    };

    static void start(Context c) {
        app = c.getApplicationContext();
        Auto.init(app);
        wanted = true;
        io.post(CanBus::register);
    }

    /** Odłącz się od usługi CAN (fabryczna aplikacja nadal działa). */
    static void stop() {
        wanted = false;
        io.removeCallbacksAndMessages(null);
        io.post(CanBus::detach);
    }

    private static void detach() {
        IBinder svc = svcRef;
        if (svc != null && registered) {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(SVC);
                d.writeStrongBinder(callback);
                svc.transact(TX_REMOVE_OTHER, d, r, 0);
                r.readException();
            } catch (Throwable ignored) {
            } finally {
                d.recycle();
                r.recycle();
            }
        }
        registered = false;
        status = "wyłączone";
    }

    private static void register() {
        if (registered || !wanted) return;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder svc = (IBinder) sm.getMethod("getService", String.class).invoke(null, "canbus_service");
            if (svc == null) throw new IllegalStateException("brak usługi");
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(SVC);
                d.writeStrongBinder(callback);
                svc.transact(TX_SET_OTHER, d, r, 0);
                r.readException();
            } finally {
                d.recycle();
                r.recycle();
            }
            registered = true;
            svcRef = svc;
            status = "połączono z CAN (druga lista – obok fabrycznej)";
            io.removeCallbacks(poll);
            io.postDelayed(poll, 1500);
            try {
                svc.linkToDeath(() -> {
                    registered = false;
                    status = "usługa CAN zrestartowana";
                    if (wanted) io.postDelayed(CanBus::register, 5000);
                }, 0);
            } catch (Exception ignored) {
            }
        } catch (Throwable t) {
            status = "błąd: " + t.getClass().getSimpleName();
            if (wanted) io.postDelayed(CanBus::register, 30000);
        }
    }

    /** Surowe bajty z modułu – składamy ramki Raise: 0x2E, cmd, len, dane…, suma. */
    private static synchronized void feed(byte[] b, int n) {
        chunks++;
        lastChunk = hex(b, n);
        for (int i = 0; i < n; i++) {
            if (bufLen >= buf.length) bufLen = 0;
            buf[bufLen++] = b[i];
        }
        while (true) {
            int s = 0;
            while (s < bufLen && (buf[s] & 0xff) != 0x2E) s++;
            if (s > 0) {
                System.arraycopy(buf, s, buf, 0, bufLen - s);
                bufLen -= s;
            }
            if (bufLen < 3) return;
            int len = buf[2] & 0xff;
            int total = len + 4;
            if (total > buf.length) {
                // śmieci – przesuń o 1
                System.arraycopy(buf, 1, buf, 0, bufLen - 1);
                bufLen--;
                continue;
            }
            if (bufLen < total) return;
            byte[] f = new byte[total];
            System.arraycopy(buf, 0, f, 0, total);
            System.arraycopy(buf, total, buf, 0, bufLen - total);
            bufLen -= total;
            frame(f);
        }
    }

    static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n && i < 64; i++) sb.append(String.format("%02X ", b[i] & 0xff));
        return sb.toString().trim();
    }

    /** Podgląd do porównania z fabrycznym ekranem „Informacje o aucie”. */
    private static final java.util.TreeMap<Integer, Integer> countByCmd = new java.util.TreeMap<>();
    private static final java.util.HashMap<Integer, String> lastLogged = new java.util.HashMap<>();
    private static final java.util.ArrayDeque<String> frameLog = new java.util.ArrayDeque<>();

    /**
     * Zapis podglądu do pliku w Pobranych: stan, wszystkie rodzaje ramek z licznikami
     * i dziennik ostatnich zmian ramek (do 3000 wpisów, z godziną).
     */
    static java.io.File saveToFile(Context c) throws java.io.IOException {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date());
        java.io.File dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
        dir.mkdirs();
        java.io.File f = new java.io.File(dir, "CAN-podglad-" + ts + ".txt");
        StringBuilder sb = new StringBuilder();
        sb.append("Radio Centrum – podgląd CAN ").append(ts).append("\n\n").append(dump()).append("\n");
        synchronized (CanBus.class) {
            sb.append("=== Rodzaje ramek (ile razy przyszły) ===\n");
            for (java.util.Map.Entry<Integer, Integer> e : countByCmd.entrySet()) {
                sb.append(keyName(e.getKey())).append("  ×").append(e.getValue()).append("\n");
            }
            sb.append("\n=== Dziennik zmian ramek (najstarsze na górze) ===\n");
            for (String l : frameLog) sb.append(l).append("\n");
        }
        java.io.FileOutputStream out = new java.io.FileOutputStream(f);
        try {
            out.write(sb.toString().getBytes("UTF-8"));
        } finally {
            out.close();
        }
        return f;
    }

    // ---------------------------------------------------------------- szukanie zmian (np. klima)

    private static java.util.Map<Integer, String> snap;
    private static final java.util.TreeMap<Integer, String> newKinds = new java.util.TreeMap<>();
    private static final java.util.TreeMap<Integer, Integer> changedCnt = new java.util.TreeMap<>();
    private static final java.util.TreeMap<Integer, String> changedLast = new java.util.TreeMap<>();
    private static long snapAt;

    /** Zapamiętaj wszystkie ramki – potem dump() pokaże, co się zmieniło albo pojawiło nowego. */
    static synchronized void startSearch() {
        snap = new java.util.HashMap<>(lastByCmd);
        newKinds.clear();
        changedCnt.clear();
        changedLast.clear();
        snapAt = System.currentTimeMillis();
    }

    static synchronized void stopSearch() {
        snap = null;
    }

    static boolean searching() {
        return snap != null;
    }

    private static String keyName(int k) {
        return k > 0xff ? String.format("0x%02X/%02X", k >> 8, k & 0xff) : String.format("0x%02X", k);
    }

    /** Zapytanie modułu CAN o dany rodzaj danych (2E 90 02 cmd sub + suma) – tylko prośba o dane. */
    static void ask(final int cmd, final int sub) {
        io.post(() -> {
            byte[] q = {0x2E, (byte) 0x90, 0x02, (byte) cmd, (byte) sub, 0};
            q[5] = (byte) ((0x90 + 0x02 + cmd + sub) & 0xff ^ 0xff);
            send(q);
        });
    }

    static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        sb.append("Stan: ").append(status).append("\n");
        sb.append("Odebrane paczki: ").append(chunks).append(", ramki: ").append(frames)
                .append(", zapytania o dane: ").append(requests).append("\n");
        long age = at == 0 ? -1 : (System.currentTimeMillis() - at) / 1000;
        sb.append("Dane auta (paliwo, obroty): ").append(age < 0 ? "jeszcze nie przyszły" : "sprzed " + age + " s").append("\n");
        sb.append("Ostatnia paczka: ").append(lastChunk).append("\n");
        if (app != null) sb.append(Auto.shiftInfo(app)).append("\n");
        sb.append("\n");
        sb.append("Odczytane: paliwo ").append(fuelText()).append(", przebieg ")
                .append(mileageKm < 0 ? "–" : mileageKm + " km").append(", temp. ")
                .append(Double.isNaN(outTemp) ? "–" : String.format(Locale.US, "%.1f°C", outTemp))
                .append(", obroty ").append(rpm < 0 ? "–" : rpm + "/min").append(", akumulator ")
                .append(Double.isNaN(volts) ? "–" : String.format(Locale.US, "%.1f V", volts))
                .append(", prędkość z auta ").append(Auto.canKmh < 0 ? "–" : String.format(Locale.US, "%.1f km/h", Auto.canKmh))
                .append(" [skala ").append(Auto.scaleText()).append("]")
                .append(" (GPS ").append(Fotoradary.last != null ? Fotoradary.speedKmh + " km/h" : "–").append(")")
                .append(", ręczny ").append(handbrakeUp == null ? "–" : handbrakeUp ? "ZACIĄGNIĘTY" : "opuszczony")
                .append(", lampka pasów ").append(beltOff == null ? "–" : beltOff ? "ŚWIECI" : "zgaszona")
                .append(", pas kierowcy ").append(driverBelt == null ? "–" : driverBelt ? "zapięty" : "ODPIĘTY")
                .append(passengerUnbelted() ? " → PASAŻER BEZ PASA" : "")
                .append(", światła ").append(lightsCan == null ? "–" : lightsCan ? "włączone" : "WYŁĄCZONE")
                .append("\n\n");
        if (snap != null) {
            sb.append("🔍 SZUKANIE ZMIAN – od ").append((System.currentTimeMillis() - snapAt) / 1000).append(" s\n");
            sb.append("NOWE rodzaje ramek:\n");
            if (newKinds.isEmpty()) sb.append("  brak\n");
            for (java.util.Map.Entry<Integer, String> e : newKinds.entrySet()) {
                sb.append("  ★ ").append(keyName(e.getKey())).append(": ").append(e.getValue()).append("\n");
            }
            sb.append("ZMIENIONE (bez paliwa/obrotów 0x41/02):\n");
            int shown = 0;
            for (java.util.Map.Entry<Integer, Integer> e : changedCnt.entrySet()) {
                int k = e.getKey();
                if (k == 0x4102) continue;
                shown++;
                sb.append("  ").append(keyName(k)).append(" ×").append(e.getValue()).append("\n")
                        .append("     było: ").append(snap.get(k)).append("\n")
                        .append("     jest: ").append(changedLast.get(k)).append("\n");
            }
            if (shown == 0) sb.append("  brak\n");
            sb.append("\n");
        }
        sb.append("Ostatnia ramka każdego rodzaju (rodzaj: bajty):\n");
        if (lastByCmd.isEmpty()) sb.append("  brak – nic nie przyszło\n");
        for (java.util.Map.Entry<Integer, String> e : lastByCmd.entrySet()) {
            int k = e.getKey();
            sb.append(k > 0xff ? String.format("0x%02X/%02X: ", k >> 8, k & 0xff) : String.format("0x%02X: ", k))
                    .append(e.getValue()).append("\n");
        }
        return sb.toString();
    }

    static volatile int rpm = -1;
    static volatile Boolean handbrakeUp, beltOff, driverBelt;
    private static long beltSince, beltWarnAt;
    static volatile int speedRaw = -1;
    private static int hbCount;
    private static boolean hbWarned;

    // ---------------------------------------------------------------- kierunkowskazy

    /** Kierunkowskaz teraz zapalony (miga – zmienia się co 0,4 s). */
    static volatile boolean blinkL, blinkR;
    private static long blinkLastOn, blinkSince, blinkWarnAt;
    private static int blinkSide; // -1 lewy, 1 prawy

    private static final Runnable blinkOff = () -> {
        blinkL = blinkR = false;
        blinkSince = 0;
        MainActivity.blink(false, false);
        Popup.hideAlertIf("blinker");
    };

    private static void blinker(boolean l, boolean r) {
        long now = android.os.SystemClock.elapsedRealtime();
        blinkL = l;
        blinkR = r;
        MainActivity.blink(l, r);
        if (l || r) {
            int side = l && r ? 0 : l ? -1 : 1;
            if (blinkSince == 0 || now - blinkLastOn > 1500 || side != blinkSide) blinkSince = now;
            blinkSide = side;
            blinkLastOn = now;
        }
        h.removeCallbacks(blinkOff);
        h.postDelayed(blinkOff, 1500); // brak kolejnego mignięcia = wyłączony
        // zapomniany kierunkowskaz: miga > 20 s przy ≥ 50 km/h (nie awaryjne – oba naraz to światła awaryjne)
        if (blinkSide != 0 && blinkSince > 0 && now - blinkSince > 20000 && Auto.speed() >= 50
                && now - blinkWarnAt > 30000 && app != null) {
            blinkWarnAt = now;
            AccWatch.log("Kierunkowskaz " + (blinkSide < 0 ? "lewy" : "prawy") + " miga od " + (now - blinkSince) / 1000
                    + " s przy " + Auto.speed() + " km/h – przypominam");
            Popup.showAlert(app, "blinker", blinkSide < 0 ? "lewy" : "prawy", -1);
        }
    }

    /** Pasażer bez pasa: świeci lampka pasów, a pas kierowcy jest zapięty → to pas pasażera. */
    static boolean passengerUnbelted() {
        return Boolean.TRUE.equals(beltOff) && !Boolean.FALSE.equals(driverBelt);
    }

    /** Jazda (≥ 10 km/h przez 5 s) z odpiętym pasem PASAŻERA → znak „Pasażer: zapnij pas”, powtarzany co minutę. */
    private static void checkBelt() {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean pas = passengerUnbelted();
        if (!pas || Auto.speed() < 10) {
            beltSince = 0;
            if (!pas) Popup.hideAlertIf("belt");
            return;
        }
        if (beltSince == 0) beltSince = now;
        if (now - beltSince >= 5000 && now - beltWarnAt > 60000 && app != null) {
            beltWarnAt = now;
            Popup.showAlert(app, "belt", driverBelt == null ? "?" : "", -1); // „?” = nie wiem, czyj pas
        }
    }

    /** Ruszasz z zaciągniętym ręcznym → duży znak i sygnał (raz, do opuszczenia ręcznego). */
    static volatile Boolean lightsCan;
    static volatile long lightsAt;
    private static long noLightsSince;
    private static boolean lightsWarned;

    /** Jazda bez świateł (w Polsce obowiązkowe przez całą dobę) → okienko i sygnał, raz do włączenia świateł. */
    private static void checkLights() {
        if (!Boolean.FALSE.equals(lightsCan)) {
            noLightsSince = 0;
            lightsWarned = false;
            Popup.hideAlertIf("lights");
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (Auto.speed() < 20) {
            noLightsSince = 0;
            return;
        }
        if (noLightsSince == 0) noLightsSince = now;
        if (now - noLightsSince >= 10000 && !lightsWarned && app != null) {
            lightsWarned = true;
            AccWatch.log("💡 Jazda bez świateł – przypomnienie");
            Popup.showAlert(app, "lights", "", -1);
        }
    }

    private static void checkHandbrake() {
        if (!Boolean.TRUE.equals(handbrakeUp)) {
            hbCount = 0;
            hbWarned = false;
            Popup.hideAlertIf("hand");
            return;
        }
        boolean moving = Auto.speed() >= 6;
        hbCount = moving ? hbCount + 1 : 0;
        if (hbCount >= 2 && !hbWarned && app != null) {
            hbWarned = true;
            Popup.showAlert(app, "hand", "", -1);
        }
    }
    static volatile double volts = Double.NaN;

    /**
     * Ramka 0x41, podtyp 02 (sprawdzone z fabrycznym ekranem „car information”):
     * 2E 41 0D | 02 | obroty[2] | prędkość[2] | napięcie×100[2] | temp×10[2, ze znakiem] | przebieg[3] | paliwo L | suma
     */
    private static void frame(byte[] f) {
        int cmd = f[1] & 0xff;
        frames++;
        synchronized (CanBus.class) {
            // 0x41 ma podtypy (01 = stany: ręczny itd., 02 = silnik/paliwo) – trzymamy osobno
            int key = cmd == 0x41 && f.length > 3 ? 0x4100 | (f[3] & 0xff) : cmd;
            String hx = hex(f, f.length);
            lastByCmd.put(key, hx);
            Integer cn = countByCmd.get(key);
            countByCmd.put(key, cn == null ? 1 : cn + 1);
            // dziennik ramek do pliku – pomijamy powtórki identycznej ramki (oszczędza miejsce)
            if (!hx.equals(lastLogged.get(key))) {
                lastLogged.put(key, hx);
                frameLog.add(new java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new java.util.Date())
                        + "  " + hx);
                while (frameLog.size() > 3000) frameLog.removeFirst();
                CanDziennik.frame(hx); // stały dziennik do pliku (jeśli włączony)
            }
            if (snap != null) {
                String was = snap.get(key);
                if (was == null) newKinds.put(key, hx);
                else if (!was.equals(hx)) {
                    Integer n = changedCnt.get(key);
                    changedCnt.put(key, n == null ? 1 : n + 1);
                    changedLast.put(key, hx);
                }
            }
        }
        if (cmd == 0x7D && f.length >= 6 && (f[2] & 0xff) == 0x02 && (f[3] & 0xff) == 0x01) {
            // sprawdzone w aucie: miga co 0,4 s – bit 0x10 = lewy, bit 0x08 = prawy kierunkowskaz
            final boolean l = (f[4] & 0x10) != 0, r = (f[4] & 0x08) != 0;
            h.post(() -> blinker(l, r));
            // sprawdzone w aucie 22.12: zgaszenie świateł → bity 0xC0 znikają (C0 → 00), zapalenie → wracają
            boolean li = (f[4] & 0xC0) != 0;
            if (!Boolean.valueOf(li).equals(lightsCan)) {
                if (lightsCan != null) AccWatch.log("💡 Światła (CAN): " + (li ? "włączone" : "WYŁĄCZONE"));
                lightsCan = li;
                lightsAt = android.os.SystemClock.elapsedRealtime();
                h.post(CanBus::checkLights);
            }
            return;
        }
        if (cmd == 0x7D && f.length >= 6 && (f[2] & 0xff) == 0x02 && (f[3] & 0xff) == 0x06) {
            // sprawdzone w aucie: 0x7D/06 bit 0x20 = 1 → pas KIEROWCY zapięty
            driverBelt = (f[4] & 0x20) != 0;
            h.post(CanBus::checkBelt);
            return;
        }
        if (cmd == 0x41 && f.length >= 6 && (f[3] & 0xff) == 0x01) {
            // sprawdzone w aucie: bit 0x20 = 1 → ręczny opuszczony, 0 → zaciągnięty
            final boolean up = (f[4] & 0x20) == 0;
            handbrakeUp = up;
            // sprawdzone w aucie: bit 0x80 = 1 → lampka pasów: ktoś na ZAJĘTYM przednim fotelu ma odpięty pas
            // (bity 0x01 / 0x02 = otwarte drzwi kierowcy / pasażera – na razie tylko w podglądzie)
            beltOff = (f[4] & 0x80) != 0;
            // lampka zgaszona przy pracującym silniku = wszyscy z przodu zapięci, więc kierowca też
            // (ramka o pasie kierowcy przychodzi tylko przy zmianie – po starcie radia mogło jej nie być)
            if (!beltOff && rpm > 300) driverBelt = true;
            h.post(CanBus::checkHandbrake);
            return;
        }
        if (cmd != 0x41 || f.length < 17 || (f[3] & 0xff) != 0x02) return;
        speedRaw = ((f[6] & 0xff) << 8) | (f[7] & 0xff);
        Auto.onSpeedRaw(speedRaw);
        int r = ((f[4] & 0xff) << 8) | (f[5] & 0xff);
        int v = ((f[8] & 0xff) << 8) | (f[9] & 0xff);
        int raw = ((f[10] & 0xff) << 8) | (f[11] & 0xff);
        int km = ((f[12] & 0xff) << 16) | ((f[13] & 0xff) << 8) | (f[14] & 0xff);
        int fuel = f[15] & 0xff;
        double t = (raw >= 0x8000 ? raw - 0x10000 : raw) / 10.0;
        if (r < 10000) rpm = r;
        if (Boolean.FALSE.equals(lightsCan)) h.post(CanBus::checkLights);
        // zaraz po włączeniu moduł przez chwilę podaje zera (paliwo 0 L, przebieg 0) – takie ramki pomijamy
        boolean valid = fuel > 0 && fuel < 120 && km > 0 && km < 2000000;
        if (!valid) {
            final int r0 = r < 10000 ? r : -1;
            h.post(() -> AccWatch.onRpm(r0));
            return;
        }
        if (v > 500 && v < 2000) volts = v / 100.0;
        fuelL = fuel;
        mileageKm = km;
        if (t > -45 && t < 65) {
            outTemp = t;
            Pogoda.fromCan(t);
        }
        at = System.currentTimeMillis();
        learn(fuelL, mileageKm);
        final int rr = r < 10000 ? r : -1, ff = fuelL, kk = mileageKm;
        h.post(CanBus::checkHandbrake);
        h.post(CanBus::checkBelt);
        h.post(() -> {
            AccWatch.onRpm(rr);              // silnik pracuje / zgaszony → Yanosik
            Paliwo.onFuel(app, ff, kk, rr);  // rezerwa, tankowania
            Auto.onEngine(app, rr, volts);   // akumulator, przypomnienie o serwisie
            Auto.onShift(app, rr);           // „zmień bieg na wyższy”
        });
    }

    // ---------------------------------------------------------------- spalanie i zasięg

    private static SharedPreferences p() {
        return app.getSharedPreferences("rc_can", Context.MODE_PRIVATE);
    }

    /**
     * Uczy się średniego spalania z ubytku paliwa – odświeża co 100 km.
     * Liczy od ostatniego tankowania (czujnik podaje pełne litry, więc im dłuższy odcinek, tym dokładniej):
     * na początku wynik waży mało i miesza się z poprzednią średnią, po 100 km liczy się już tylko bieżący bak.
     */
    private static void learn(int fuel, int km) {
        if (app == null || fuel < 0 || km < 0) return;
        SharedPreferences sp = p();
        int bKm = sp.getInt("baseKm", -1), bFuel = sp.getInt("baseFuel", -1);
        if (bKm < 0 || km < bKm || fuel > bFuel + 3) { // pierwszy raz albo tankowanie – nowy pomiar
            sp.edit().putInt("baseKm", km).putInt("baseFuel", fuel).putInt("updKm", km)
                    .putFloat("consPrev", sp.getFloat("cons", 0)).apply();
            return;
        }
        int updKm = sp.getInt("updKm", bKm);
        if (km - updKm < 100) return; // co 100 km
        int dKm = km - bKm, dF = bFuel - fuel;
        // przelicza co 100 km; zaraz po tankowaniu wskaźnik „stoi” na pełnym – wtedy wynik wychodzi
        // nierealnie mały (< 4 l/100) i jest pomijany, a wczesne wyniki ważą mniej (patrz w poniżej)
        if (dKm < 300 && dF >= 0 && dF * 100f / dKm < 4) {
            sp.edit().putInt("updKm", km).putString("consSkip", String.format(java.util.Locale.US,
                    "ostatnio pominięte: wskaźnik pokazał tylko %d L na %d km (%.1f l/100) – po tankowaniu wskaźnik długo stoi",
                    dF, dKm, dF * 100f / dKm)).apply();
            return;
        }
        SharedPreferences.Editor e = sp.edit().putInt("updKm", km);
        if (dF >= 1) {
            float c = dF * 100f / dKm;
            if (c >= 4 && c < 20) {
                float prev = sp.getFloat("consPrev", 0);
                float w = Math.min(1f, dKm / 600f);
                if (prev <= 0) prev = 7.5f; // brak wcześniejszego wyniku – mieszaj z domyślnym
                e.putFloat("cons", prev * (1 - w) + c * w).remove("consSkip");
            }
        }
        e.apply();
    }

    /** Średnie spalanie l/100 km: wyliczone z jazdy albo domyślne 7,5. */
    /**
     * Średnie spalanie (l/100 km). Najpewniejsze: z tankowań „do pełna” (ile ubyło między tankowaniami / km)
     * – średnia z ostatnich 3. Zapasowo: wyuczone z ubytku w baku, ale dopiero po 300 km od tankowania
     * (zaraz po zatankowaniu wskaźnik długo stoi na „pełnym” i spalanie wychodziło za małe, np. 5 l → zasięg 1100 km).
     */
    static float consumption() {
        if (app == null) return 7.5f;
        Paliwo.init(app);
        fixOldCons();
        float fromLog = Paliwo.consFromLog();
        if (fromLog > 0) return fromLog;
        float c = p().getFloat("cons", 0);
        return c > 0 ? c : 7.5f;
    }

    /** Za ile km średnie spalanie przeliczy się z jazdy; 0 = przy następnym tankowaniu; -1 = nie wiadomo. */
    static int kmToNextCons() {
        if (app == null || mileageKm < 0) return -1;
        Paliwo.init(app);
        if (Paliwo.consFromLog() > 0) return 0;
        SharedPreferences sp = p();
        int bKm = sp.getInt("baseKm", -1);
        if (bKm < 0 || mileageKm < bKm) return -1;
        int dKm = mileageKm - bKm;
        return Math.max(1, sp.getInt("updKm", bKm) + 100 - mileageKm); // co 100 km od ostatniego przeliczenia
    }

    /** Dlaczego ostatnio nie przeliczyło spalania (albo pusty tekst). */
    static String consSkip() {
        return app == null ? "" : p().getString("consSkip", "");
    }

    static boolean consLearned() {
        if (app != null) Paliwo.init(app);
        return app != null && (Paliwo.consFromLog() > 0 || p().getFloat("cons", 0) > 0);
    }

    /** Raz: skasuj spalanie wyuczone starym sposobem (za niskie po zmianie na 100 km). */
    private static void fixOldCons() {
        SharedPreferences sp = p();
        if (sp.getInt("consVer", 0) >= 2) return;
        sp.edit().remove("cons").remove("consPrev").putInt("consVer", 2)
                .putInt("updKm", sp.getInt("baseKm", 0)).apply();
        Paliwo.dropLastRange(); // zasięg z ostatniego tankowania policz od nowa, już z poprawnym spalaniem
    }

    static boolean fresh() {
        return fuelL >= 0 && System.currentTimeMillis() - at < 5 * 60000L;
    }

    static String fuelText() {
        return fuelL < 0 ? "–" : fuelL + " L";
    }

    static String rangeText() {
        if (fuelL < 0) return "–";
        int r = Math.round(fuelL * 100f / consumption());
        return (consLearned() ? "" : "~") + r + " km";
    }

    static String info() {
        return "⛽ " + fuelText() + " · zasięg " + rangeText() + "\n"
                + String.format(Locale.US, "Spalanie: %.1f l/100 km", consumption())
                + (consLearned() ? " (wyliczone z Twojej jazdy)" : " (domyślne – wyliczy się samo w trakcie jazdy, odświeża co 100 km)")
                + "\nPrzebieg: " + (mileageKm < 0 ? "–" : mileageKm + " km") + "\nCAN: " + status;
    }
}
