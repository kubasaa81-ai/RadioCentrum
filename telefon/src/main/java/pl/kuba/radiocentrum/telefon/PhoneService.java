package pl.kuba.radiocentrum.telefon;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.RemoteInput;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Działa w tle (jako usługa dostępu do powiadomień) i wysyła do radia:
 * powiadomienia, stan rozmowy, historię połączeń i kontakty.
 * Z radia przyjmuje polecenia: zadzwoń, odbierz, odrzuć, wyślij ponownie.
 */
public class PhoneService extends NotificationListenerService implements Link.Handler {

    public static final UUID APP_UUID = UUID.fromString("7a3c2e10-5b1f-4c8e-9d2a-6f4b8e1c3a51");
    public static final int PORT = 47800;
    public static final int BEACON_PORT = 47801;

    public static volatile String status = "Usługa nie działa";
    public static volatile PhoneService instance;

    /** Ekran telefonu dostaje listę plików z radia. */
    public interface FilesCallback {
        void onFiles(JSONArray list, String err);
    }

    public static volatile FilesCallback filesCallback;
    private final Map<String, java.io.OutputStream> incoming = new ConcurrentHashMap<>();
    private final Map<String, Long> incomingSize = new ConcurrentHashMap<>();

    private volatile boolean running;
    private volatile Link link;
    private volatile ServerSocket server;
    private final ExecutorService sendExec = Executors.newSingleThreadExecutor();
    private Handler main;
    private BroadcastReceiver phoneReceiver;
    private BroadcastReceiver batReceiver;
    private BroadcastReceiver aclReceiver;
    private Thread btThread;
    private int lastBat = -2;
    private boolean lastChg;

    private void sendBattery(Intent i) {
        if (i == null) return;
        int level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
        int st = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
        boolean chg = st == android.os.BatteryManager.BATTERY_STATUS_CHARGING || st == android.os.BatteryManager.BATTERY_STATUS_FULL;
        int pct = level < 0 || scale <= 0 ? -1 : Math.round(level * 100f / scale);
        if (pct == lastBat && chg == lastChg) return;
        lastBat = pct;
        lastChg = chg;
        send(J.obj("t", "phone", "bat", pct, "chg", chg));
    }
    private final Map<String, Notification.Action> replyActions = new ConcurrentHashMap<>();
    private TextToSpeech tts;
    private volatile boolean ttsReady;

    // ------------------------------------------------------------------ cykl życia

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Yanosik.init(this);
        running = true;
        main = new Handler(Looper.getMainLooper());
        status = "Szukam radia…";
        btThread = new Thread(this::bluetoothLoop, "rc-bt");
        btThread.start();
        new Thread(this::wifiLoop, "rc-wifi").start();
        new Thread(this::beaconLoop, "rc-beacon").start();
        registerPhoneReceiver();
        batReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                sendBattery(i);
            }
        };
        registerReceiver(batReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        aclReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                String mac = Prefs.radioMac(PhoneService.this);
                if (d == null || mac == null || !mac.equalsIgnoreCase(d.getAddress())) return;
                btUp = BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction());
                send(J.obj("t", "bt", "up", btUp));
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction())) {
                    // Bluetooth radia wstał (radio może być jeszcze w czuwaniu): łącz się z radiem,
                    // a Yanosika włączy dopiero polecenie z radia – gdy zapalą się światła
                    carOff = false;
                    main.removeCallbacks(yanStop);
                    yanTries = 0;
                    Yanosik.add("Bluetooth radia połączony – Yanosik czeka na światła");
                    Thread t = btThread;
                    if (t != null) t.interrupt();
                    return;
                }
                Yanosik.add("Bluetooth radia rozłączony (wyłączone auto)");
                if (carOff) return; // zamykanie już trwa
                Link l = link;
                if (l != null && "Bluetooth".equals(l.kind)) l.close();
                main.removeCallbacks(yanStop);
                yanTries = 0;
                main.postDelayed(yanStop, 30000);
            }
        };
        IntentFilter af = new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        af.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(aclReceiver, af, Context.RECEIVER_EXPORTED);
        else registerReceiver(aclReceiver, af);
        try {
            tts = new TextToSpeech(this, st -> {
                if (st == TextToSpeech.SUCCESS && tts != null) {
                    tts.setLanguage(new Locale("pl", "PL"));
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) {
                        }

                        @Override
                        public void onDone(String id) {
                            main.postDelayed(PhoneService.this::releaseAudio, 600);
                        }

                        @Override
                        @SuppressWarnings("deprecation")
                        public void onError(String id) {
                            main.post(PhoneService.this::releaseAudio);
                        }
                    });
                    ttsReady = true;
                }
            });
        } catch (Exception ignored) {
        }
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                // co 3 s „ping”; radio odpowiada „pong”. Cisza > 30 s = połączenie zerwane → szukaj od nowa
                Link l = link;
                if (l != null && !l.isClosed()) {
                    if (System.currentTimeMillis() - l.lastRx > 30000) { // 30 s – telefon w kieszeni bywa wolniejszy
                        status = "Rozłączono – szukam radia…";
                        l.close();
                    } else {
                        send(J.obj("t", "ping", "hb", 3));
                    }
                }
                main.postDelayed(this, 3000);
            }
        }, 3000);
    }

    @Override
    public void onDestroy() {
        running = false;
        instance = null;
        if (main != null) main.removeCallbacksAndMessages(null);
        try {
            if (phoneReceiver != null) unregisterReceiver(phoneReceiver);
            if (batReceiver != null) unregisterReceiver(batReceiver);
            if (aclReceiver != null) unregisterReceiver(aclReceiver);
        } catch (Exception ignored) {
        }
        Link l = link;
        if (l != null) l.close();
        try {
            ServerSocket s = server;
            if (s != null) s.close();
        } catch (IOException ignored) {
        }
        try {
            if (tts != null) tts.shutdown();
        } catch (Exception ignored) {
        }
        status = "Usługa zatrzymana";
        super.onDestroy();
    }

    @Override
    public void onListenerDisconnected() {
        try {
            requestRebind(new ComponentName(this, PhoneService.class));
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ publiczne (dla ekranu)

    /** Test z ekranu telefonu. */
    public String stopYanosikNow() {
        return Yanosik.stop(this, true);
    }

    public boolean isConnected() {
        Link l = link;
        return l != null && !l.isClosed();
    }

    /** Zerwij połączenie – pętla połączy się od nowa (np. z nowo wybranym radiem). */
    public void reconnect() {
        Link l = link;
        if (l != null) l.close();
    }

    public void resendAll() {
        final Link l = link;
        if (l != null) sendExec.execute(() -> sendAll(l));
    }

    // ------------------------------------------------------------------ połączenie

    private void send(final JSONObject m) {
        sendExec.execute(() -> {
            Link l = link;
            if (l != null) l.send(m);
        });
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private boolean granted(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void bluetoothLoop() {
        while (running) {
            if (!isConnected()) {
                try {
                    tryBluetooth();
                } catch (Throwable ignored) {
                }
            }
            sleep(isConnected() ? 2000 : 4000);
        }
    }

    @SuppressLint("MissingPermission")
    private void tryBluetooth() throws IOException {
        String mac = Prefs.radioMac(this);
        if (mac == null) {
            status = "Nie wybrano radia (krok 4)";
            return;
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) {
            status = "Brak uprawnienia Bluetooth (krok 1)";
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) {
            status = "Bluetooth w telefonie jest wyłączony";
            return;
        }
        BluetoothDevice d = ad.getRemoteDevice(mac);
        BluetoothSocket s = d.createInsecureRfcommSocketToServiceRecord(APP_UUID);
        try {
            s.connect();
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            if (!isConnected()) status = "Szukam radia… (radio włączone, aplikacja na radiu uruchomiona?)";
            return;
        }
        startLink(new Link(s, s.getInputStream(), s.getOutputStream(), "Bluetooth"));
    }

    /** Zapasowo: radio podłączone do hotspotu telefonu łączy się tutaj po Wi-Fi. */
    private void wifiLoop() {
        while (running) {
            try (ServerSocket ss = new ServerSocket(PORT)) {
                server = ss;
                while (running) {
                    final Socket c = ss.accept();
                    new Thread(() -> handleTcp(c), "rc-tcp").start();
                }
            } catch (IOException e) {
                sleep(5000);
            }
        }
    }

    /** W sieci Wi-Fi (np. router w aucie) co kilka sekund ogłasza: „tu jest telefon”. Radio samo się wtedy łączy. */
    private void beaconLoop() {
        byte[] msg = ("RADIOCENTRUM " + PORT).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        while (running) {
            // ogłaszaj zawsze (też przy połączeniu Bluetooth) – radio widzi wtedy, że telefon jest też w jego Wi-Fi
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true);
                ds.send(new DatagramPacket(msg, msg.length, InetAddress.getByName("255.255.255.255"), BEACON_PORT));
            } catch (Exception ignored) {
            }
            sleep(4000);
        }
    }

    private void handleTcp(Socket c) {
        try {
            c.setSoTimeout(10000);
            Link l = new Link(c, c.getInputStream(), c.getOutputStream(), "Wi-Fi");
            String first = l.readLine();
            JSONObject m = first == null ? null : new JSONObject(first);
            if (m == null || !"auth".equals(m.optString("t"))
                    || !Prefs.code(this).equals(m.optString("code"))) {
                l.send(J.obj("t", "bad_code"));
                l.close();
                return;
            }
            c.setSoTimeout(0);
            startLink(l);
        } catch (Exception e) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Bluetooth telefonu połączony z radiem (niezależnie od tego, którędy idą dane aplikacji). */
    private volatile boolean btUp;

    @SuppressLint("MissingPermission")
    private boolean btNow() {
        try {
            String mac = Prefs.radioMac(this);
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (mac == null || ad == null || !ad.isEnabled()) return false;
            BluetoothDevice d = ad.getRemoteDevice(mac);
            return (Boolean) BluetoothDevice.class.getMethod("isConnected").invoke(d);
        } catch (Throwable e) {
            return btUp;
        }
    }

    private int yanTries;
    /** Radio zgłosiło zgaszenie (ekran wyłączony po zgaszeniu zapłonu). */
    private volatile boolean carOff;
    /** Po rozłączeniu: próbuj wyłączyć Yanosika kilka razy (0 s, +20 s, +40 s, +60 s), aż zniknie. */
    private final Runnable yanStop = new Runnable() {
        @Override
        public void run() {
            if (Yanosik.NA_RADIU) return; // Yanosik jest na radiu
            if (isConnected() && !carOff) {
                yanTries = 0;
                return;
            }
            boolean was = Yanosik.running(PhoneService.this);
            if (was) Yanosik.stop(PhoneService.this, false);
            else Yanosik.add("Sprawdzam Yanosika (" + (yanTries + 1) + "/4) – nie działa");
            yanTries++;
            if (yanTries < 4) main.postDelayed(this, 20000);
            else yanTries = 0;
        }
    };

    private void startLink(final Link l) {
        Link replaced = null;
        synchronized (this) {
            if (isConnected()) {
                // Wi-Fi ma pierwszeństwo: radio przechodzi z Bluetooth na Wi-Fi → zamień połączenie
                if ("Wi-Fi".equals(l.kind) && link != null && "Bluetooth".equals(link.kind)) {
                    replaced = link;
                } else {
                    l.close();
                    return;
                }
            }
            link = l;
        }
        if (replaced != null) replaced.close();
        main.removeCallbacks(yanStop);
        carOff = false;
        // Yanosika włącza radio (car_on), gdy zapalą się światła – po „hello” radio samo powie, czy się palą
        status = "Połączono z radiem (" + l.kind + ")";
        new Thread(() -> l.runReader(this), "rc-read").start();
        sendExec.execute(() -> {
            l.send(J.obj("t", "hello", "name", deviceName()));
            btUp = "Bluetooth".equals(l.kind) || btNow();
            l.send(J.obj("t", "bt", "up", btUp));
            sendAll(l);
            lastBat = -2;
            main.post(() -> sendBattery(registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED))));
        });
        // baza fotoradarów dla radia (osobny wątek – pobieranie może chwilę trwać)
        new Thread(() -> {
            JSONArray cams = Fotoradary.get(this);
            if (cams != null && cams.length() > 0) l.send(J.obj("t", "cams", "list", cams));
        }, "rc-cams").start();
    }

    @Override
    public void onClosed(Link l) {
        synchronized (this) {
            if (link == l) link = null;
        }
        if (running && !isConnected()) {
            status = "Rozłączono – szukam radia…";
            // krótkie zerwania (np. restart radia) nie wyłączają Yanosika – dopiero po 30 s
            main.removeCallbacks(yanStop);
            yanTries = 0;
            main.postDelayed(yanStop, 30000);
        }
    }

    @Override
    public void onMessage(final Link l, JSONObject m) {
        switch (m.optString("t")) {
            case "pong":
                break;
            case "dial":
                dial(m.optString("num"));
                break;
            case "sync":
                sendExec.execute(() -> sendAll(l));
                break;
            case "answer":
                main.post(this::answer);
                break;
            case "yan_vote": {
                final boolean yes = m.optBoolean("yes");
                main.post(() -> Yanosik.vote(yes));
                break;
            }
            case "reject":
                main.post(this::endCall);
                break;
            case "reply":
                final String key = m.optString("key");
                final String text = m.optString("text");
                main.post(() -> reply(key, text));
                break;
            case "sms":
                final String smsNum = m.optString("num");
                final String smsText = m.optString("text");
                sendExec.execute(() -> sendSms(smsNum, smsText));
                break;
            case "diag":
                final String dName = m.optString("name", "RadioCentrum-diagnostyka.txt");
                final String dText = m.optString("text");
                sendExec.execute(() -> saveDiag(dName, dText));
                break;
            case "files":
                final JSONArray flist = m.optJSONArray("list");
                final String ferr = m.optString("err", null);
                main.post(() -> {
                    FilesCallback cb = filesCallback;
                    if (cb != null) cb.onFiles(flist == null ? new JSONArray() : flist, ferr);
                });
                break;
            case "file_begin":
                fileBegin(m.optString("name"), m.optLong("size"));
                break;
            case "file_chunk":
                fileChunk(m.optString("name"), m.optString("data"));
                break;
            case "file_end":
                fileEnd(m.optString("name"), m.optString("err", null));
                break;
            case "rlog":
                Yanosik.add(m.optString("text"));
                break;
            case "car_off":
                carOff = true;
                Yanosik.add("Radio zgasło (wyłączony zapłon) – zamykam Yanosika");
                try {
                    // telefon w kieszeni usypia – na 2 minuty nie pozwól mu zasnąć, żeby zdążyć
                    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                    android.os.PowerManager.WakeLock wl = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "rc:yanosik");
                    wl.acquire(120000);
                } catch (Exception ignored) {
                }
                main.post(() -> {
                    main.removeCallbacks(yanStop);
                    yanTries = 0;
                    yanStop.run();
                    // równocześnie procedura Samsunga („Koniec jazdy” → Zamknij aplikację Yanosik)
                    if (Prefs.yanAuto(this)) Yanosik.koniec(this);
                });
                break;
            case "car_on":
                carOff = false;
                final boolean again = m.optBoolean("again");
                main.post(() -> {
                    main.removeCallbacks(yanStop);
                    yanTries = 0;
                    if (!Yanosik.running(this)) {
                        Yanosik.add(again ? "↻ Połączenie z radiem odnowione (auto już jedzie)" : "Radio się włączyło");
                        String msg = Yanosik.start(this);
                        if (msg != null) send(J.obj("t", "toast", "text", msg));
                    }
                });
                break;
            case "file_ack":
                if (m.optString("name").equals(ulName)) {
                    ulAck = m.optLong("got", ulAck);
                    if (m.optBoolean("start")) ulStartOk = true;
                    synchronized (ulLock) {
                        ulLock.notifyAll();
                    }
                }
                break;
            case "file_saved":
                if (m.optString("name").equals(ulName)) {
                    long got = m.optLong("size", -1);
                    ulState = got >= 0 && got != ulSent ? 3 : 2;
                    ulNotify();
                    if (ulState == 3) phoneToast("❌ Radio zapisało tylko " + got / 1024 + " z " + ulSent / 1024 + " kB – wyślij jeszcze raz");
                }
                break;
            case "car_state":
                MojeAuto.onState(this, m);
                break;
            case "weather":
                final double wLat = m.optDouble("lat"), wLon = m.optDouble("lon");
                new Thread(() -> sendWeather(wLat, wLon), "rc-weather").start();
                break;
            case "dictate":
                main.post(this::startDictation);
                break;
            case "speak":
                final String say = m.optString("text");
                final boolean viaCall = !"media".equals(m.optString("route"));
                main.post(() -> speak(say, viaCall));
                break;
            default:
                break;
        }
    }

    /** Temperatura na zewnątrz (Open-Meteo, bez klucza) dla miejsca, w którym jest radio. */
    private void sendWeather(double lat, double lon) {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return;
        try {
            java.net.URL u = new java.net.URL(String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m", lat, lon));
            java.net.HttpURLConnection con = (java.net.HttpURLConnection) u.openConnection();
            con.setConnectTimeout(10000);
            con.setReadTimeout(10000);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream in = con.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            }
            JSONObject cur = new JSONObject(new String(bo.toByteArray(), java.nio.charset.StandardCharsets.UTF_8))
                    .optJSONObject("current");
            if (cur != null && cur.has("temperature_2m")) {
                send(J.obj("t", "temp", "c", cur.optDouble("temperature_2m")));
            }
        } catch (Exception ignored) {
        }
    }

    private String deviceName() {
        try {
            String n = Settings.Global.getString(getContentResolver(), "device_name");
            if (n != null && !n.isEmpty()) return n;
        } catch (Exception ignored) {
        }
        return Build.MODEL;
    }

    // ------------------------------------------------------------------ polecenia z radia

    @SuppressLint("MissingPermission")
    private void dial(final String num) {
        if (num == null || num.isEmpty() || !granted(Manifest.permission.CALL_PHONE)) return;
        main.post(() -> {
            try {
                TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
                tm.placeCall(Uri.fromParts("tel", num, null), new Bundle());
            } catch (Exception ignored) {
            }
        });
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void answer() {
        try {
            if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return;
            TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
            tm.acceptRingingCall();
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void endCall() {
        try {
            if (Build.VERSION.SDK_INT < 28 || !granted(Manifest.permission.ANSWER_PHONE_CALLS)) return;
            TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
            tm.endCall();
        } catch (Exception ignored) {
        }
    }

    /** Odpowiedź przez przycisk „Odpowiedz” z powiadomienia (SMS, WhatsApp, Messenger…). */
    private void reply(String key, String text) {
        Notification.Action a = replyActions.get(key);
        if (a == null || text == null || text.trim().isEmpty()) {
            send(J.obj("t", "toast", "text", "Na tę wiadomość nie da się odpowiedzieć z radia"));
            return;
        }
        try {
            RemoteInput[] ris = a.getRemoteInputs();
            Intent i = new Intent();
            i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
            Bundle b = new Bundle();
            for (RemoteInput ri : ris) b.putCharSequence(ri.getResultKey(), text);
            RemoteInput.addResultsToIntent(ris, i, b);
            a.actionIntent.send(this, 0, i);
            send(J.obj("t", "toast", "text", "Wysłano odpowiedź ✅"));
        } catch (Exception e) {
            send(J.obj("t", "toast", "text", "Nie udało się wysłać odpowiedzi"));
        }
    }

    // ------------------------------------------------------------------ pliki z radia

    /** Wyślij plik (z wyboru albo z „Udostępnij”) do Pobranych w radiu. */
    public void sendFileToRadio(final Uri uri) {
        new Thread(() -> {
            Link l = link;
            if (l == null || l.isClosed()) {
                phoneToast("Brak połączenia z radiem");
                return;
            }
            String name = "plik";
            long size = -1;
            try (Cursor c = getContentResolver().query(uri, new String[]{
                    android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    if (c.getString(0) != null) name = c.getString(0);
                    size = c.getLong(1);
                }
            } catch (Exception ignored) {
            }
            name = name.replace("/", "_");
            // bez limitu wielkości – plik idzie kawałkami, więc nawet duży nie zapcha pamięci
            phoneToast(size > 60L * 1024 * 1024
                    ? "📤 Wysyłam do radia: " + name + " (" + (size / (1024 * 1024)) + " MB – to potrwa kilka minut, postęp w powiadomieniu)"
                    : "📤 Wysyłam do radia: " + name);
            ulName = name;
            ulSize = size;
            ulSent = 0;
            ulAck = 0;
            ulState = 1;
            ulLastPct = -1;
            ulNotify();
            // Wysyłka z potwierdzeniami: radio co ~400 kB odpisuje, ile zapisało. Telefon nie wyprzedza go
            // o więcej niż ~2 MB. Gdy połączenie się zerwie – czeka, aż wróci, i wznawia od zapisanego miejsca.
            int tries = 0;
            boolean done = false;
            while (!done && tries < 6) {
                tries++;
                Link cur = waitLink(tries == 1 ? 0 : 90000);
                if (cur == null) break;
                long from = ulAck;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("brak");
                    long skip = from;
                    while (skip > 0) {
                        long k = in.skip(skip);
                        if (k <= 0) throw new IOException("skip");
                        skip -= k;
                    }
                    ulStartOk = false;
                    if (!cur.send(J.obj("t", "file_begin", "name", name, "size", size, "resume", from > 0, "offset", from)))
                        throw new IOException("link");
                    if (!waitAck(cur, () -> ulStartOk, 15000)) throw new IOException("start");
                    if (ulAck != from) { // radio zaczęło od innego miejsca (np. od zera) – zacznij od nowa
                        tries--;
                        ulAck = 0;
                        continue;
                    }
                    ulSent = from;
                    if (from > 0) phoneToast("📤 Wznawiam wysyłanie od " + (from / (1024 * 1024)) + " MB");
                    byte[] buf = new byte[48 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        final long limit = ulSent - 2L * 1024 * 1024;
                        if (ulAck < limit && !waitAck(cur, () -> ulAck >= limit, 30000)) throw new IOException("ack");
                        String b64 = android.util.Base64.encodeToString(buf, 0, n, android.util.Base64.NO_WRAP);
                        if (!cur.send(J.obj("t", "file_chunk", "name", name, "data", b64))) throw new IOException("link");
                        ulSent += n;
                        int pct = ulSize > 0 ? (int) (ulSent * 100 / ulSize) : 0;
                        if (pct / 5 != ulLastPct / 5) {
                            ulLastPct = pct;
                            ulNotify();
                        }
                    }
                    if (ulSize <= 0) ulSize = ulSent;
                    if (!cur.send(J.obj("t", "file_end", "name", name, "size", ulSent))) throw new IOException("link");
                    ulState = 4; // radio odpisze „file_saved” z rozmiarem
                    ulNotify();
                    done = true;
                } catch (Exception e) {
                    if (tries < 6) phoneToast("⚠ Przerwa w połączeniu przy " + (ulAck / (1024 * 1024))
                            + " MB – czekam na radio i wznowię");
                }
            }
            if (!done) {
                ulState = 3;
                ulNotify();
                phoneToast("Nie udało się wysłać pliku do radia");
            }
        }, "rc-send-file").start();
    }

    static volatile long ulAck;
    private static volatile boolean ulStartOk;
    private final Object ulLock = new Object();

    /** Czekaj (do ms) na działające połączenie z radiem. */
    private Link waitLink(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            Link l = link;
            if (l != null && !l.isClosed()) return l;
            if (System.currentTimeMillis() >= end) return null;
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return null;
            }
        }
    }

    /** Czekaj na potwierdzenie z radia (warunek), dopóki to samo połączenie działa. */
    private boolean waitAck(Link l, java.util.function.BooleanSupplier ok, long ms) {
        long end = System.currentTimeMillis() + ms;
        synchronized (ulLock) {
            while (!ok.getAsBoolean()) {
                long left = end - System.currentTimeMillis();
                if (left <= 0 || l.isClosed()) return false;
                try {
                    ulLock.wait(Math.min(left, 1000));
                } catch (InterruptedException e) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Poproś radio o świeży stan auta (paliwo, postój itd.). */
    public void requestCarState() {
        send(J.obj("t", "get_state"));
    }

    /** Wyślij gotową wiadomość do radia (np. ostrzeżenie z okienka Yanosika). */
    public void sendRaw(JSONObject m) {
        send(m);
    }

    /** Poprawka tankowania: prawdziwe litry i kwota z dystrybutora (tt = czas wpisu w dzienniku radia). */
    public void sendRefuelFix(long tt, double l, double zl) {
        send(J.obj("t", "refuel_fix", "tt", tt, "l", l, "zl", zl));
    }

    public void requestFileList() {
        requestFileList("");
    }

    public void requestFileList(String dir) {
        send(J.obj("t", "listfiles", "dir", dir == null ? "" : dir));
    }

    public void requestFile(String name) {
        send(J.obj("t", "getfile", "name", name));
    }

    private java.io.OutputStream openDownload(String name, String mime) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
            Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u == null) throw new IOException("brak miejsca");
            java.io.OutputStream out = getContentResolver().openOutputStream(u);
            if (out == null) throw new IOException("brak dostępu");
            return out;
        }
        return new java.io.FileOutputStream(new java.io.File(getExternalFilesDir(null), name));
    }

    private static String mimeFor(String name) {
        String ext = android.webkit.MimeTypeMap.getFileExtensionFromUrl(name.replace(' ', '_'));
        String mt = ext == null ? null : android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
        return mt == null ? "application/octet-stream" : mt;
    }

    // ------------------------------------------------------------------ postęp pobierania (pasek w aplikacji i powiadomienie)

    static volatile String dlName;
    static volatile long dlSize, dlGot;
    /** 0 = nic, 1 = trwa, 2 = gotowe, 3 = błąd. */
    static volatile int dlState;
    private int dlLastPct = -1;

    private void dlNotify() {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel("rc_dl", "Pobieranie z radia",
                        android.app.NotificationManager.IMPORTANCE_LOW));
            }
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(this, "rc_dl") : new android.app.Notification.Builder(this);
            int pct = dlSize > 0 ? (int) Math.min(100, dlGot * 100 / dlSize) : 0;
            if (dlState == 1) {
                b.setSmallIcon(android.R.drawable.stat_sys_download)
                        .setContentTitle("📥 Pobieram z radia " + pct + "%")
                        .setContentText(dlName)
                        .setProgress(100, pct, dlSize <= 0)
                        .setOngoing(true);
            } else {
                b.setSmallIcon(dlState == 2 ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                        .setContentTitle(dlState == 2 ? "✅ Pobrano z radia" : "❌ Nie udało się pobrać")
                        .setContentText(dlName + (dlState == 2 ? " – jest w Pobranych" : ""))
                        .setAutoCancel(true);
            }
            nm.notify(4712, b.build());
        } catch (Exception ignored) {
        }
    }

    static volatile String ulName;
    static volatile long ulSize, ulSent;
    /** 0 = nic, 1 = wysyłam, 2 = radio potwierdziło, 3 = błąd, 4 = wysłane – czekam na potwierdzenie radia. */
    static volatile int ulState;
    private int ulLastPct = -1;

    private void ulNotify() {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel("rc_dl", "Pobieranie z radia",
                        android.app.NotificationManager.IMPORTANCE_LOW));
            }
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(this, "rc_dl") : new android.app.Notification.Builder(this);
            int pct = ulSize > 0 ? (int) Math.min(100, ulSent * 100 / ulSize) : 0;
            if (ulState == 1 || ulState == 4) {
                b.setSmallIcon(android.R.drawable.stat_sys_upload)
                        .setContentTitle(ulState == 1 ? "📤 Wysyłam do radia " + pct + "%" : "📤 Wysłano – czekam na radio…")
                        .setContentText(ulName)
                        .setProgress(100, pct, ulSize <= 0)
                        .setOngoing(true);
            } else {
                b.setSmallIcon(ulState == 2 ? android.R.drawable.stat_sys_upload_done : android.R.drawable.stat_notify_error)
                        .setContentTitle(ulState == 2 ? "✅ Plik jest w radiu" : "❌ Nie udało się wysłać do radia")
                        .setContentText(ulName + (ulState == 2 ? " – Pobrane w radiu" : ""))
                        .setAutoCancel(true);
            }
            nm.notify(4713, b.build());
        } catch (Exception ignored) {
        }
    }

    private void fileBegin(String name, long size) {
        dlName = name;
        dlSize = size;
        dlGot = 0;
        dlState = 1;
        dlLastPct = -1;
        dlNotify();
        try {
            java.io.OutputStream old = incoming.remove(name);
            if (old != null) old.close();
            incoming.put(name, openDownload(name, mimeFor(name)));
            incomingSize.put(name, size);
            phoneToast("📥 Pobieram z radia: " + name);
        } catch (Exception e) {
            phoneToast("Nie udało się zapisać pliku w telefonie");
        }
    }

    private void fileChunk(String name, String b64) {
        java.io.OutputStream out = incoming.get(name);
        if (out == null) return;
        try {
            byte[] data = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP);
            out.write(data);
            if (name.equals(dlName)) {
                dlGot += data.length;
                int pct = dlSize > 0 ? (int) (dlGot * 100 / dlSize) : 0;
                if (pct / 5 != dlLastPct / 5) {
                    dlLastPct = pct;
                    dlNotify();
                }
            }
        } catch (Exception e) {
            incoming.remove(name);
            dlState = 3;
            dlNotify();
            phoneToast("Błąd zapisu pliku " + name);
        }
    }

    private void fileEnd(String name, String err) {
        java.io.OutputStream out = incoming.remove(name);
        incomingSize.remove(name);
        if (out == null) return;
        try {
            out.close();
        } catch (Exception ignored) {
        }
        if (name.equals(dlName)) {
            dlState = err != null || (dlSize > 0 && dlGot < dlSize) ? 3 : 2;
            dlNotify();
        }
        if (err != null) {
            phoneToast("Nie udało się pobrać " + name + " (" + err + ")");
        } else if (dlState == 3 && name.equals(dlName)) {
            phoneToast("❌ Plik " + name + " przyszedł niepełny (" + dlGot / 1024 + " z " + dlSize / 1024 + " kB) – spróbuj jeszcze raz");
        } else {
            phoneToast("✅ Zapisano w telefonie: Pobrane/" + name);
            send(J.obj("t", "toast", "text", "✅ Plik " + name + " jest w telefonie (Pobrane)"));
        }
    }

    private void phoneToast(final String text) {
        main.post(() -> android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show());
    }

    /** Diagnostyka z radia → Pobrane w telefonie. */
    private void saveDiag(String name, String text) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u == null) throw new IOException("brak miejsca");
                try (java.io.OutputStream out = getContentResolver().openOutputStream(u)) {
                    if (out == null) throw new IOException("brak dostępu");
                    out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            } else {
                java.io.File f = new java.io.File(getExternalFilesDir(null), name);
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                    out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            send(J.obj("t", "toast", "text", "✅ Diagnostyka zapisana w telefonie: Pobrane/" + name));
        } catch (Exception e) {
            send(J.obj("t", "toast", "text", "Nie udało się zapisać diagnostyki w telefonie"));
        }
    }

    /** Radio prosi o dyktowanie – słucha telefon (radio nie ma rozpoznawania mowy). */
    private void startDictation() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            send(J.obj("t", "dictated", "err",
                    "W aplikacji na telefonie zrób krok 5 (wyświetlanie nad aplikacjami) – wtedy dyktowanie zadziała"));
            return;
        }
        try {
            Intent i = new Intent(this, DictateActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(i);
            send(J.obj("t", "toast", "text", "🎤 Mów – tekst pojawi się na bieżąco. Koniec: 3 s ciszy"));
        } catch (Exception e) {
            send(J.obj("t", "dictated", "err", "Nie udało się włączyć mikrofonu w telefonie"));
        }
    }

    void sendLiveDictation(String text) {
        send(J.obj("t", "dictating", "text", text));
    }

    void deliverDictation(String text, String err) {
        send(J.obj("t", "dictated", "text", text, "err", err));
    }

    /** Nowy SMS wpisany lub podyktowany na radiu. */
    @SuppressWarnings("deprecation")
    private void sendSms(String num, String text) {
        Link l = link;
        if (num == null || num.isEmpty() || text == null || text.trim().isEmpty()) return;
        if (!granted(Manifest.permission.SEND_SMS)) {
            if (l != null) l.send(J.obj("t", "toast", "text", "Telefon nie ma uprawnienia do SMS – w aplikacji na telefonie kliknij krok 1"));
            return;
        }
        try {
            SmsManager sm = Build.VERSION.SDK_INT >= 31 ? getSystemService(SmsManager.class) : SmsManager.getDefault();
            sm.sendMultipartTextMessage(num, null, sm.divideMessage(text), null, null);
            String who = lookupName(num);
            if (l != null) l.send(J.obj("t", "toast", "text", "SMS wysłany ✅ do " + (who == null ? num : who)));
        } catch (Exception e) {
            if (l != null) l.send(J.obj("t", "toast", "text", "Nie udało się wysłać SMS-a"));
        }
    }

    private boolean audioRouted;

    /**
     * Czytanie na głos przez kanał rozmowy Bluetooth (HFP) – radio zawsze go odtwarza,
     * nawet gdy gra FM. Gdy nie ma połączenia z zestawem, czyta głośnikiem telefonu.
     */
    private void speak(final String text, boolean viaCall) {
        if (text == null || text.isEmpty()) return;
        if (!ttsReady || tts == null) {
            send(J.obj("t", "toast", "text", "Syntezator mowy w telefonie nie jest gotowy"));
            return;
        }
        boolean routed = viaCall && CarAudio.route(this);
        audioRouted = routed;
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(routed ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
        if (viaCall && !routed) {
            send(J.obj("t", "toast", "text", "Nie udało się otworzyć kanału rozmowy – czytam jako muzykę Bluetooth"));
        }
        // chwila na przełączenie radia na kanał rozmowy, żeby nie uciąć początku
        main.postDelayed(() -> tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "rc"), routed ? 1800 : 0);
    }

    private void releaseAudio() {
        if (!audioRouted) return;
        audioRouted = false;
        CarAudio.release(this);
    }

    private static Notification.Action findReply(Notification n) {
        List<Notification.Action> all = new ArrayList<>();
        if (n.actions != null) all.addAll(Arrays.asList(n.actions));
        try {
            all.addAll(new Notification.WearableExtender(n).getActions());
        } catch (Exception ignored) {
        }
        for (Notification.Action a : all) {
            RemoteInput[] r = a.getRemoteInputs();
            if (r == null) continue;
            for (RemoteInput ri : r) {
                if (ri.getAllowFreeFormInput()) return a;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ dane do wysłania

    private void sendAll(Link l) {
        l.send(J.obj("t", "contacts", "list", contactsJson()));
        l.send(J.obj("t", "calls", "list", callsJson()));
        try {
            StatusBarNotification[] act = getActiveNotifications();
            if (act != null) {
                for (StatusBarNotification sbn : act) {
                    JSONObject j = notifJson(sbn, true);
                    if (j != null) l.send(j);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private JSONArray contactsJson() {
        JSONArray arr = new JSONArray();
        if (!granted(Manifest.permission.READ_CONTACTS)) return arr;
        LinkedHashMap<Long, JSONObject> map = new LinkedHashMap<>();
        String[] proj = {
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER};
        try (Cursor c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                proj, null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE LOCALIZED ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    String num = c.getString(2);
                    if (num == null) continue;
                    num = num.replaceAll("[^0-9+*#]", "");
                    if (num.isEmpty()) continue;
                    JSONObject o = map.get(id);
                    if (o == null) {
                        o = J.obj("n", name == null ? num : name, "p", new JSONArray());
                        map.put(id, o);
                    }
                    JSONArray p = o.optJSONArray("p");
                    if (p == null) continue;
                    boolean dup = false;
                    for (int i = 0; i < p.length(); i++) {
                        if (J.same(p.optString(i), num)) dup = true;
                    }
                    if (!dup) p.put(num);
                }
            }
        } catch (Exception ignored) {
        }
        for (JSONObject o : map.values()) arr.put(o);
        return arr;
    }

    private JSONArray callsJson() {
        JSONArray arr = new JSONArray();
        if (!granted(Manifest.permission.READ_CALL_LOG)) return arr;
        String[] proj = {CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                CallLog.Calls.DATE, CallLog.Calls.DURATION};
        try (Cursor c = getContentResolver().query(CallLog.Calls.CONTENT_URI, proj, null, null,
                CallLog.Calls.DATE + " DESC")) {
            int n = 0;
            if (c != null) {
                while (c.moveToNext() && n++ < 200) {
                    arr.put(J.obj("p", c.getString(0), "n", c.getString(1), "type", c.getInt(2),
                            "d", c.getLong(3), "dur", c.getLong(4)));
                }
            }
        } catch (Exception ignored) {
        }
        return arr;
    }

    private String lookupName(String num) {
        if (num == null || num.isEmpty() || !granted(Manifest.permission.READ_CONTACTS)) return null;
        Uri uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num));
        try (Cursor c = getContentResolver().query(uri,
                new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ powiadomienia

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (Yanosik.isYanosik(this, sbn.getPackageName())) {
            JSONObject a = null, q = null;
            try {
                a = Yanosik.alert(sbn);
            } catch (Exception ignored) {
            }
            try {
                q = Yanosik.ask(sbn);
            } catch (Exception ignored) {
            }
            if (a != null && isConnected()) send(a);
            if (a != null && YanOkno.instance != null) YanOkno.instance.shot("powiadomienie_" + a.optString("kind"));
            if (q != null && isConnected()) send(q);
            return; // Yanosik nie trafia na listę zwykłych powiadomień
        }
        if (!isConnected()) return;
        JSONObject j = notifJson(sbn, false);
        if (j != null) send(j);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        replyActions.remove(sbn.getKey());
        if (Yanosik.askGone(sbn.getKey()) && isConnected()) send(J.obj("t", "yan_ask_end"));
        if (!isConnected()) return;
        send(J.obj("t", "notif_rm", "key", sbn.getKey()));
    }

    private JSONObject notifJson(StatusBarNotification sbn, boolean old) {
        try {
            String pkg = sbn.getPackageName();
            if (pkg.equals(getPackageName())) return null;
            if (Yanosik.isYanosik(this, pkg)) return null;
            if (!isSmsApp(pkg)) return null; // na radio idą tylko SMS-y
            if (sbn.isOngoing()) return null;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return null;
            String cat = n.category;
            if (Notification.CATEGORY_CALL.equals(cat) || Notification.CATEGORY_PROGRESS.equals(cat)
                    || Notification.CATEGORY_SERVICE.equals(cat) || Notification.CATEGORY_TRANSPORT.equals(cat)
                    || Notification.CATEGORY_SYSTEM.equals(cat)) return null;
            Bundle ex = n.extras;
            if (ex == null) return null;
            CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (text == null) text = ex.getCharSequence(Notification.EXTRA_TEXT);
            if (title == null && text == null) return null;
            Notification.Action ra = findReply(n);
            if (ra != null) replyActions.put(sbn.getKey(), ra);
            return J.obj("t", "notif",
                    "reply", ra != null,
                    "key", sbn.getKey(),
                    "pkg", pkg,
                    "app", appLabel(pkg),
                    "title", title == null ? "" : title.toString(),
                    "text", text == null ? "" : text.toString(),
                    "time", sbn.getPostTime(),
                    "old", old);
        } catch (Exception e) {
            return null;
        }
    }

    /** Czy to aplikacja do SMS-ów (domyślna w telefonie albo znana: Wiadomości Samsunga / Google). */
    private boolean isSmsApp(String pkg) {
        try {
            String def = android.provider.Telephony.Sms.getDefaultSmsPackage(this);
            if (pkg.equals(def)) return true;
        } catch (Exception ignored) {
        }
        return pkg.equals("com.samsung.android.messaging") || pkg.equals("com.google.android.apps.messaging")
                || pkg.contains(".mms");
    }

    private String appLabel(String pkg) {
        if (pkg.contains("messaging") || pkg.contains(".mms")) return "SMS";
        if (pkg.equals("com.whatsapp")) return "WhatsApp";
        if (pkg.equals("com.facebook.orca")) return "Messenger";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    // ------------------------------------------------------------------ rozmowy

    @SuppressWarnings("deprecation")
    private void registerPhoneReceiver() {
        phoneReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent i) {
                final String st = i.getStringExtra(TelephonyManager.EXTRA_STATE);
                final String num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
                sendExec.execute(() -> {
                    Link l = link;
                    if (l == null) return;
                    String state = TelephonyManager.EXTRA_STATE_RINGING.equals(st) ? "ringing"
                            : TelephonyManager.EXTRA_STATE_OFFHOOK.equals(st) ? "offhook" : "idle";
                    l.send(J.obj("t", "call", "state", state, "num", num, "name", lookupName(num)));
                });
                if (TelephonyManager.EXTRA_STATE_IDLE.equals(st)) {
                    // po rozmowie odśwież historię połączeń w radiu
                    main.postDelayed(() -> sendExec.execute(() -> {
                        Link l2 = link;
                        if (l2 != null) l2.send(J.obj("t", "calls", "list", callsJson()));
                    }), 2500);
                }
            }
        };
        IntentFilter f = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(phoneReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(phoneReceiver, f);
        }
    }
}
