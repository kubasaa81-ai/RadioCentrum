package pl.kuba.radiocentrum.radio;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Stale działa w radiu: czeka na telefon (Bluetooth) i próbuje Wi-Fi jako zapas. */
public class RadioService extends Service implements Link.Handler {

    static final UUID APP_UUID = UUID.fromString("7a3c2e10-5b1f-4c8e-9d2a-6f4b8e1c3a51");
    static final int PORT = 47800;
    static final int BEACON_PORT = 47801;

    static volatile RadioService instance;
    static volatile String btInfo = "Bluetooth: uruchamianie…";
    static volatile String wifiInfo = "Wi-Fi: nie używane";

    private volatile boolean running;
    private volatile Link link;
    private volatile BluetoothServerSocket btServer;
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor();
    private Handler main;

    static void start(Context c) {
        Intent i = new Intent(c, RadioService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** Wyślij polecenie do telefonu. false = brak połączenia. */
    static boolean sendToPhone(final JSONObject m) {
        RadioService s = instance;
        if (s == null) return false;
        final Link l = s.link;
        if (l == null || l.isClosed()) return false;
        s.sendExec.execute(() -> l.send(m));
        return true;
    }

    /** Po zapisaniu kodu: spróbuj połączyć od razu, nie czekaj. */
    static void kick() {
        final RadioService s = instance;
        if (s == null) return;
        wifiInfo = "Wi-Fi: łączę…";
        new Thread(() -> {
            String gw = s.gateway();
            if (gw != null && !s.tryTcp(gw)) {
                wifiInfo = "Wi-Fi: kod zapisany – czekam na telefon w tej samej sieci";
            }
        }, "rc-kick").start();
    }

    static boolean connected() {
        RadioService s = instance;
        return s != null && s.isConnected();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        running = true;
        main = new Handler(Looper.getMainLooper());
        Zaciecia.start(this); // zapisuje, co blokuje ekran radia (do diagnostyki)
        startForeground(1, buildNotification());
        Store.load(this);
        Bledy.install(); // zapis błędów do Pobranych
        final android.content.Context app = getApplicationContext();
        Bg.h().post(() -> Mowa.init(app)); // syntezator i baza fotoradarów – w tle (przy starcie trwało to sekundy)
        Bg.h().post(() -> {
            Fotoradary.load(app);
            main.post(() -> Fotoradary.start(app));
        });
        Net.start(this);
        Glosnosci.restore(this); // zapamiętane głośności kanałów
        CanDziennik.load(this); // stały dziennik CAN – czy nagrywać
        FmGuard.start(this); // Yanosik wycisza radio FM → po komunikacie włącz je z powrotem
        new Thread(() -> YanRadio.ensureOn(this), "rc-pomocnik").start(); // radio wyłączyło pomocnika → włącz
        // start radia: Android Auto (ZLink), potem Pulpit
        AutoStart.run(this);
        AccWatch.start(this); // zgaszenie / włączenie zapłonu → Yanosik
        // CAN: dopisujemy się do DRUGIEJ listy słuchaczy, fabryczna aplikacja zostaje na pierwszej
        if (Prefs.canOn(this)) CanBus.start(this);
        // wybudzenie radia (zapłon) – ekran się włącza
        android.content.IntentFilter sf = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
        sf.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) AutoStart.run(c);
            }
        }, sf);
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                Fotoradary.start(RadioService.this); // gdy zgoda na lokalizację przyjdzie później
                if (!Fotoradary.started()) main.postDelayed(this, 15000);
            }
        }, 15000);
        new Thread(this::btLoop, "rc-bt").start();
        new Thread(this::wifiLoop, "rc-wifi").start();
        new Thread(this::beaconLoop, "rc-beacon").start();
        new Thread(this::watchLoop, "rc-watch").start();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        Link l = link;
        if (l != null) l.close();
        try {
            BluetoothServerSocket s = btServer;
            if (s != null) s.close();
        } catch (IOException ignored) {
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel("rc", "Radio Centrum",
                    NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, "rc");
        } else {
            b = new Notification.Builder(this);
        }
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags);
        return b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Radio Centrum")
                .setContentText("Odbiera powiadomienia z telefonu")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    boolean isConnected() {
        Link l = link;
        return l != null && !l.isClosed();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    // ------------------------------------------------------------------ Bluetooth (telefon łączy się do radia)

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void btLoop() {
        while (running) {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad == null) {
                btInfo = "Bluetooth: Android radia nie udostępnia Bluetootha – użyj Wi-Fi";
                return;
            }
            if (!ad.isEnabled()) {
                btInfo = "Bluetooth: wyłączony w ustawieniach Androida radia";
                sleep(5000);
                continue;
            }
            BluetoothServerSocket ss = null;
            try {
                ss = ad.listenUsingInsecureRfcommWithServiceRecord("RadioCentrum", APP_UUID);
                btServer = ss;
                btInfo = "Bluetooth: gotowe – nazwa radia „" + ad.getName() + "”";
                while (running) {
                    BluetoothSocket s = ss.accept();
                    startLink(new Link(s, s.getInputStream(), s.getOutputStream(), "Bluetooth"));
                }
            } catch (IOException e) {
                btInfo = "Bluetooth: ponawiam…";
                sleep(3000);
            } finally {
                try {
                    if (ss != null) ss.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------ Wi-Fi (radio na hotspocie telefonu)

    /** Radio na hotspocie telefonu: telefon jest bramą sieci. */
    private void wifiLoop() {
        while (running) {
            if (!isConnected()) {
                String gw = gateway();
                if (Prefs.code(this).isEmpty()) {
                    wifiInfo = "Wi-Fi: nie wpisano kodu (⚙ Ustawienia)";
                } else if (gw == null) {
                    wifiInfo = "Wi-Fi: radio nie jest połączone z Wi-Fi";
                } else if (!tryTcp(gw)) {
                    wifiInfo = "Wi-Fi: kod zapisany – czekam na telefon w tej samej sieci (router w aucie lub hotspot)";
                }
            }
            sleep(8000);
        }
    }

    /** Router w aucie: telefon ogłasza się w sieci, radio łączy się pod jego adres. */
    private void beaconLoop() {
        WifiManager.MulticastLock lock = null;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                lock = wm.createMulticastLock("rc");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
        } catch (Exception ignored) {
        }
        while (running) {
            try (DatagramSocket ds = new DatagramSocket(BEACON_PORT)) {
                ds.setBroadcast(true);
                byte[] buf = new byte[256];
                while (running) {
                    DatagramPacket pk = new DatagramPacket(buf, buf.length);
                    ds.receive(pk);
                    String s = new String(pk.getData(), 0, pk.getLength(), java.nio.charset.StandardCharsets.UTF_8);
                    if (s.startsWith("RADIOCENTRUM")) Store.wifiSeenAt = System.currentTimeMillis();
                    if (s.startsWith("RADIOCENTRUM") && !isConnected() && !Prefs.code(this).isEmpty()) {
                        tryTcp(pk.getAddress().getHostAddress());
                    } else if (s.startsWith("RADIOCENTRUM") && !Prefs.code(this).isEmpty()) {
                        // dane idą przez Bluetooth, a telefon jest w Wi-Fi → przejdź na Wi-Fi (Bluetooth zostaje w zapasie)
                        Link cur = link;
                        long now = System.currentTimeMillis();
                        if (cur != null && "Bluetooth".equals(cur.kind) && now - upgradeAt > 20000) {
                            upgradeAt = now;
                            upgradeTcp(pk.getAddress().getHostAddress());
                        }
                    }
                }
            } catch (Exception e) {
                sleep(5000);
            }
        }
        try {
            if (lock != null) lock.release();
        } catch (Exception ignored) {
        }
    }

    private long upgradeAt;

    private synchronized void upgradeTcp(String host) {
        Link cur = link;
        if (cur == null || !"Bluetooth".equals(cur.kind)) return;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, PORT), 3000);
            s.setSoTimeout(70000);
            Link l = new Link(s, s.getInputStream(), s.getOutputStream(), "Wi-Fi");
            l.send(J.obj("t", "auth", "code", Prefs.code(this)));
            wifiInfo = "Wi-Fi: połączono z telefonem " + host;
            AccWatch.log("Połączenie z telefonem: przechodzę z Bluetooth na Wi-Fi");
            startLink(l); // stare połączenie Bluetooth zostanie zamknięte
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private synchronized boolean tryTcp(String host) {
        if (isConnected()) return true;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, PORT), 3000);
            s.setSoTimeout(70000);
            Link l = new Link(s, s.getInputStream(), s.getOutputStream(), "Wi-Fi");
            l.send(J.obj("t", "auth", "code", Prefs.code(this)));
            wifiInfo = "Wi-Fi: połączono z telefonem " + host;
            startLink(l);
            return true;
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            return false;
        }
    }

    private String gateway() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null || !wm.isWifiEnabled()) return null;
            DhcpInfo d = wm.getDhcpInfo();
            if (d == null || d.gateway == 0) return null;
            int g = d.gateway;
            return (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
        } catch (Exception e) {
            return null;
        }
    }

    /** Telefon pinguje co 3 s: cisza > 30 s = telefon zniknął → od razu „Telefon niepołączony”. */
    private void watchLoop() {
        while (running) {
            Link l = link;
            if (l != null && !l.isClosed() && l.hb && System.currentTimeMillis() - l.lastRx > 30000) l.close(); // 30 s: krótkie zacięcia Wi-Fi/telefonu nie zrywają połączenia
            sleep(1000);
        }
    }

    // ------------------------------------------------------------------ obsługa połączenia

    private void startLink(final Link l) {
        Link old;
        synchronized (this) {
            old = link;
            link = l;
        }
        if (old != null) old.close();
        main.post(() -> {
            Store.linkKind = l.kind;
            Store.changed();
        });
        new Thread(() -> l.runReader(this), "rc-read").start();
    }

    @Override
    public void onClosed(Link l) {
        boolean current;
        synchronized (this) {
            current = link == l;
            if (current) link = null;
        }
        if (current) {
            main.post(() -> {
                Store.linkKind = null;
                Store.phoneBt = false;
                Popup.hideCall();
                Store.changed();
            });
        }
    }

    @Override
    public void onMessage(Link l, final JSONObject m) {
        if ("ping".equals(m.optString("t"))) {
            // odpowiedź od razu z wątku odczytu – telefon po ciszy > 9 s uznaje połączenie za zerwane
            if (m.has("hb")) l.hb = true;
            l.send(J.obj("t", "pong"));
            return;
        }
        main.post(() -> handle(m));
    }

    // ------------------------------------------------------------------ pliki z Pobranych radia → telefon

    private static java.io.File downloadsDir() {
        return android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
    }

    private boolean sendNow(JSONObject m) {
        Link l = link;
        return l != null && !l.isClosed() && l.send(m);
    }

    private final ExecutorService fileExec = Executors.newSingleThreadExecutor();
    private final java.util.Map<String, java.io.OutputStream> incoming = new java.util.HashMap<>();
    private final java.util.Map<String, long[]> incomingGot = new java.util.HashMap<>(); // [bajty, paczki]

    /** Plik z telefonu → Pobrane w radiu. */
    private void receiveFile(JSONObject m) {
        String name = m.optString("name").replace("/", "_");
        try {
            switch (m.optString("t")) {
                case "file_begin": {
                    java.io.File dir = downloadsDir();
                    dir.mkdirs();
                    long need = m.optLong("size", -1);
                    if (need > 0 && dir.getUsableSpace() < need + 50L * 1024 * 1024) {
                        incoming.remove(name);
                        sendNow(J.obj("t", "toast", "text", "Za mało miejsca w radiu na " + name + " ("
                                + (need / (1024 * 1024)) + " MB, wolne " + (dir.getUsableSpace() / (1024 * 1024)) + " MB)"));
                        break;
                    }
                    java.io.File f = new java.io.File(dir, name);
                    java.io.OutputStream old = incoming.remove(name);
                    if (old != null) old.close();
                    // wznowienie po zerwanym połączeniu: dopisz od miejsca, w którym skończyło się poprzednio
                    long off = m.optLong("offset", 0);
                    boolean resume = m.optBoolean("resume") && off > 0 && f.length() >= off;
                    if (resume && f.length() > off) {
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) {
                            raf.setLength(off);
                        }
                    }
                    if (!resume) off = 0;
                    incoming.put(name, new java.io.FileOutputStream(f, resume));
                    incomingGot.put(name, new long[]{off, 0});
                    sendNow(J.obj("t", "file_ack", "name", name, "got", off, "start", true));
                    break;
                }
                case "file_chunk": {
                    java.io.OutputStream out = incoming.get(name);
                    if (out != null) {
                        byte[] d = android.util.Base64.decode(m.optString("data"), android.util.Base64.NO_WRAP);
                        out.write(d);
                        long[] g = incomingGot.get(name);
                        if (g != null) {
                            g[0] += d.length;
                            if (++g[1] % 8 == 0) { // potwierdzenie co ~400 kB – telefon nie zasypie radia
                                out.flush();
                                sendNow(J.obj("t", "file_ack", "name", name, "got", g[0]));
                            }
                        }
                    }
                    break;
                }
                default: {
                    java.io.OutputStream out = incoming.remove(name);
                    if (out == null) break; // odrzucony (np. brak miejsca) – już o tym napisaliśmy
                    out.close();
                    incomingGot.remove(name);
                    long got = new java.io.File(downloadsDir(), name).length();
                    sendNow(J.obj("t", "file_saved", "name", name, "size", got)); // potwierdzenie z rozmiarem
                    final String msg = "✅ Odebrano z telefonu: Pobrane/" + name;
                    main.post(() -> android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show());
                    sendNow(J.obj("t", "toast", "text", "✅ Plik " + name + " jest w radiu (Pobrane)"));
                }
            }
        } catch (Exception e) {
            incoming.remove(name);
            sendNow(J.obj("t", "toast", "text", "Radio nie mogło zapisać pliku – w Radio Centrum na radiu zezwól na dostęp do plików"));
        }
    }

    /** Ścieżka w Pobranych (np. „RadioCentrum-ikony/a.png”) – bez wychodzenia poza Pobrane. */
    private java.io.File inDownloads(String rel) {
        if (rel == null) rel = "";
        rel = rel.replace('\\', '/');
        while (rel.startsWith("/")) rel = rel.substring(1);
        for (String part : rel.split("/")) if (part.equals("..")) return null;
        return rel.isEmpty() ? downloadsDir() : new java.io.File(downloadsDir(), rel);
    }

    private void sendFileList(String dir) {
        org.json.JSONArray arr = new org.json.JSONArray();
        java.io.File d = inDownloads(dir);
        java.io.File[] fs = d == null ? null : d.listFiles();
        if (fs != null) {
            java.util.Arrays.sort(fs, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1)
                    : a.isDirectory() ? a.getName().compareToIgnoreCase(b.getName())
                    : Long.compare(b.lastModified(), a.lastModified()));
            for (java.io.File f : fs) {
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory()) {
                    String[] in = f.list();
                    arr.put(J.obj("n", f.getName(), "dir", true, "c", in == null ? 0 : in.length));
                } else if (f.isFile()) arr.put(J.obj("n", f.getName(), "s", f.length(), "d", f.lastModified()));
            }
        }
        sendNow(J.obj("t", "files", "list", arr, "dir", dir == null ? "" : dir,
                "err", fs == null ? "Radio nie ma dostępu do tego folderu – w Radio Centrum zezwól na dostęp do plików" : null));
    }

    private void sendFile(String path) {
        java.io.File f = inDownloads(path);
        if (f == null || !f.isFile()) {
            sendNow(J.obj("t", "toast", "text", "Nie ma takiego pliku: " + path));
            return;
        }
        String name = f.getName(); // na telefon trafia pod samą nazwą
        if (!sendNow(J.obj("t", "file_begin", "name", name, "size", f.length()))) return;
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[48 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                String b64 = android.util.Base64.encodeToString(buf, 0, n, android.util.Base64.NO_WRAP);
                if (!sendNow(J.obj("t", "file_chunk", "name", name, "data", b64))) return;
            }
            sendNow(J.obj("t", "file_end", "name", name));
        } catch (Exception e) {
            sendNow(J.obj("t", "file_end", "name", name, "err", "błąd odczytu"));
        }
    }

    /** Ostrzeżenie z Yanosika: duży znak na środku ekranu i sygnał dźwiękowy (bez czytania na głos). */
    private void alert(JSONObject m) {
        String kind = m.optString("kind");
        String title = m.optString("title");
        String text = m.optString("text");
        Popup.showAlert(this, kind, title + " " + text, m.optInt("distM", -1), m.optString("label", ""));
    }

    private void handle(JSONObject m) {
        switch (m.optString("t")) {
            case "bt":
                Store.phoneBt = m.optBoolean("up");
                Store.changed();
                break;
            case "hello":
                Store.phoneName = m.optString("name");
                AccWatch.hello(); // czy Yanosik ma działać – wg świateł
                break;
            case "contacts":
                Store.setContacts(this, m.optJSONArray("list"));
                break;
            case "calls":
                Store.setCalls(this, m.optJSONArray("list"));
                break;
            case "notif":
                if (Store.putNotif(m) && !m.optBoolean("old")) {
                    Popup.showNotif(this, m);
                    if (Prefs.autoRead(this)) Mowa.speak(this, Popup.speech(m));
                }
                break;
            case "phone":
                Store.phoneBat = m.optInt("bat", -1);
                Store.phoneChg = m.optBoolean("chg");
                return;
            case "get_state":
                Auto.sendState(this, false);
                return;
            case "refuel_fix":
                Paliwo.fix(this, m.optLong("tt"), m.optDouble("l", 0), m.optDouble("zl", 0));
                Auto.sendState(this, false);
                return;
            case "listfiles":
                final String fdir = m.optString("dir", "");
                new Thread(() -> sendFileList(fdir), "rc-files").start();
                return;
            case "getfile":
                final String fname = m.optString("name");
                new Thread(() -> sendFile(fname), "rc-file").start();
                return;
            case "file_begin":
            case "file_chunk":
            case "file_end":
                final JSONObject fm = m;
                fileExec.execute(() -> receiveFile(fm));
                return;
            case "dictating":
                MainActivity.liveDictation(m.optString("text"));
                return;
            case "dictated":
                MainActivity.deliverDictation(this, m.optString("text"), m.optString("err"));
                return;
            case "temp":
                Pogoda.fromPhone(m.optDouble("c"));
                return;
            case "alert":
                alert(m);
                return;
            case "yan_ask":
                Popup.showAsk(this, m.optString("kind"), m.optString("q"));
                return;
            case "yan_ask_end":
                Popup.hideAsk();
                return;
            case "cams":
                Fotoradary.setAll(this, m.optJSONArray("list"));
                return;
            case "toast":
                Toast.makeText(this, m.optString("text"), Toast.LENGTH_LONG).show();
                return;
            case "notif_rm":
                Store.removeNotif(m.optString("key"));
                break;
            case "call":
                Popup.showCall(this, m);
                break;
            case "bad_code":
                wifiInfo = "Wi-Fi: zły kod – przepisz kod z aplikacji w telefonie";
                break;
            default:
                return;
        }
        Store.changed();
    }
}
