package pl.kuba.radiocentrum.telefon;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView status, checks, codeView, dlText, ulText;
    private android.widget.ProgressBar dlBar, ulBar;
    private LinearLayout dlBox, ulBox;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF101418);
        sv.setFillViewport(true);
        mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        mainCol.setPadding(p, dp(28), p, p);
        permCol = new LinearLayout(this);
        permCol.setOrientation(LinearLayout.VERTICAL);
        permCol.setPadding(p, dp(28), p, p);
        LinearLayout both = new LinearLayout(this);
        both.setOrientation(LinearLayout.VERTICAL);
        both.addView(mainCol);
        both.addView(permCol);
        permCol.setVisibility(View.GONE);
        sv.addView(both);

        // ================= ekran główny =================
        LinearLayout col = mainCol;
        col.addView(text("Radio Centrum – telefon", 24, 0xFFFFFFFF, true));
        col.addView(text("Działa w tle i wysyła do radia SMS-y, połączenia, kontakty i stan auta.",
                15, 0xFFB0BEC5, false), lp(8));

        status = text("", 18, 0xFFFFFFFF, true);
        status.setPadding(p, p, p, p);
        status.setBackground(round(0xFF1E2A33, 16));
        col.addView(status, lp(14));

        permSummary = text("", 17, 0xFFE0E0E0, true);
        permSummary.setPadding(p, dp(10), p, dp(10));
        permSummary.setBackground(round(0xFF1E2A33, 14));
        col.addView(permSummary, lp(10));

        col.addView(button("🚗 Moje auto (paliwo, parking, terminy)", 0xFF2E7D32,
                v -> startActivity(new Intent(this, MojeAuto.class))), lp(14));
        col.addView(button("🔐 Uprawnienia i ustawienia", 0xFF1E88E5, v -> showPerm(true)), lp(10));

        col.addView(section("📁 Pliki"), lp(18));
        col.addView(button("📥 Pobierz pliki z radia (Pobrane)", 0xFF6D4C41, v -> radioFiles()), lp(8));
        dlBox = new LinearLayout(this);
        dlBox.setOrientation(LinearLayout.VERTICAL);
        dlBox.setPadding(p, dp(10), p, dp(12));
        dlBox.setBackground(round(0xFF1E2A33, 14));
        dlText = text("", 16, 0xFFFFFFFF, true);
        dlBox.addView(dlText);
        dlBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        dlBar.setMax(100);
        dlBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF66BB6A));
        dlBox.addView(dlBar, lp(6));
        dlBox.setVisibility(View.GONE);
        col.addView(dlBox, lp(6));
        col.addView(button("📤 Wyślij plik do radia (Pobrane)", 0xFF00838F, v -> pickFileForRadio()), lp(10));
        ulBox = new LinearLayout(this);
        ulBox.setOrientation(LinearLayout.VERTICAL);
        ulBox.setPadding(dp(16), dp(10), dp(16), dp(12));
        ulBox.setBackground(round(0xFF1E2A33, 14));
        ulText = text("", 16, 0xFFFFFFFF, true);
        ulBox.addView(ulText);
        ulBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ulBar.setMax(100);
        ulBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF4FC3F7));
        ulBox.addView(ulBar, lp(6));
        ulBox.setVisibility(View.GONE);
        col.addView(ulBox, lp(6));

        col.addView(section("🚓 Yanosik (ostrzeżenia na drodze)"), lp(18));
        yanButton = button("", 0xFFC62828, v -> {
            Prefs.setYanAuto(this, !Prefs.yanAuto(this));
            updateYanButton();
        });
        if (Yanosik.NA_RADIU) {
            TextView yi = text("✅ Yanosik działa na radiu – radio samo go włącza i pokazuje ostrzeżenia na Pulpicie. "
                    + "Telefon niczego nie uruchamia.", 16, 0xFFB0BEC5, false);
            yi.setPadding(dp(16), dp(10), dp(16), dp(10));
            yi.setBackground(round(0xFF1E2A33, 14));
            col.addView(yi, lp(8));
        } else {
            col.addView(yanButton, lp(8));
            updateYanButton();
        }
        col.addView(button("📋 Dziennik (radio i telefon)", 0xFF5E35B1, v -> yanLog()), lp(10));

        col.addView(section("📡 Radio"), lp(18));
        col.addView(button("🔄 Wyślij ponownie wszystko do radia", 0xFF3949AB, v -> resend()), lp(8));

        // ================= ekran „Uprawnienia i ustawienia” =================
        LinearLayout pc = permCol;
        pc.addView(button("⬅ Wróć", 0xFF455A64, v -> showPerm(false)));
        pc.addView(text("Uprawnienia i ustawienia", 22, 0xFFFFFFFF, true), lp(14));
        pc.addView(text("Kroki 1–6 zrób tylko raz. Zielony znaczek = gotowe.", 15, 0xFFB0BEC5, false), lp(6));
        checks = text("", 17, 0xFFE0E0E0, false);
        checks.setLineSpacing(0, 1.25f);
        checks.setPadding(p, dp(10), p, dp(10));
        checks.setBackground(round(0xFF1E2A33, 14));
        pc.addView(checks, lp(12));
        pc.addView(button("1. Nadaj uprawnienia", 0xFF1E88E5, v -> askPermissions()), lp(10));
        pc.addView(button("2. Dostęp do powiadomień", 0xFF8E24AA, v -> openNotifAccess()), lp(10));
        pc.addView(button("3. Bateria bez ograniczeń", 0xFFFB8C00, v -> askBattery()), lp(10));
        pc.addView(button("4. Wybierz radio (Bluetooth)", 0xFF43A047, v -> chooseRadio()), lp(10));
        pc.addView(button("5. Wyświetlanie nad aplikacjami (dyktowanie)", 0xFFD81B60, v -> openOverlay()), lp(10));
        pc.addView(button("6. Odczyt ekranu " + Yanosik.name() + " → radio (ułatwienia dostępu)", 0xFF5E35B1,
                v -> openAccess()), lp(10));
        pc.addView(section("Inne"), lp(18));
        pc.addView(button("Ustawienia Bluetooth (parowanie z radiem)", 0xFF00897B,
                v -> safeStart(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS))), lp(8));
        pc.addView(button("Ustawienia aplikacji (ograniczone ustawienia)", 0xFF546E7A, v -> openAppDetails()), lp(10));
        codeView = text("", 16, 0xFFFFD54F, false);
        codeView.setPadding(p, p, p, p);
        codeView.setBackground(round(0xFF1E2A33, 16));
        pc.addView(codeView, lp(16));
        pc.addView(button("⬅ Wróć", 0xFF455A64, v -> showPerm(false)), lp(14));

        setContentView(sv);
        handleShare(getIntent());
    }

    private ScrollView sv;
    private LinearLayout mainCol, permCol;
    private TextView permSummary;

    /** Przełącz między ekranem głównym a „Uprawnienia i ustawienia”. */
    private void showPerm(boolean on) {
        permCol.setVisibility(on ? View.VISIBLE : View.GONE);
        mainCol.setVisibility(on ? View.GONE : View.VISIBLE);
        sv.scrollTo(0, 0);
        refresh();
    }

    @Override
    public void onBackPressed() {
        if (permCol != null && permCol.getVisibility() == View.VISIBLE) showPerm(false);
        else super.onBackPressed();
    }

    /** Nagłówek grupy przycisków. */
    private TextView section(String s) {
        return text(s, 18, 0xFF90CAF9, true);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleShare(i);
    }

    /** „Udostępnij → Radio Centrum” z galerii, Moich plików itd. */
    @SuppressWarnings("deprecation")
    private void handleShare(Intent i) {
        if (i == null) return;
        PhoneService s = PhoneService.instance;
        java.util.List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(i.getAction())) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
            ArrayList<Uri> list = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        }
        if (uris.isEmpty()) return;
        i.setAction(Intent.ACTION_MAIN);
        if (s == null || !s.isConnected()) {
            toast("Brak połączenia z radiem – nie wysłano");
            return;
        }
        for (Uri u : uris) s.sendFileToRadio(u);
    }

    private void pickFileForRadio() {
        PhoneService s = PhoneService.instance;
        if (s == null || !s.isConnected()) {
            toast("Brak połączenia z radiem");
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, 77);
        } catch (Exception e) {
            toast("Nie udało się otworzyć wyboru plików");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != 77 || res != RESULT_OK || data == null) return;
        PhoneService s = PhoneService.instance;
        if (s == null) return;
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) {
                s.sendFileToRadio(data.getClipData().getItemAt(k).getUri());
            }
        } else if (data.getData() != null) {
            s.sendFileToRadio(data.getData());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (notifAccess() && PhoneService.instance == null) {
            try {
                NotificationListenerService.requestRebind(new ComponentName(this, PhoneService.class));
            } catch (Exception ignored) {
            }
        }
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    // ------------------------------------------------------------------ stan

    private void refresh() {
        int st0 = PhoneService.dlState;
        if (dlBox != null) {
            dlBox.setVisibility(st0 == 0 ? View.GONE : View.VISIBLE);
            if (st0 != 0) {
                long size = PhoneService.dlSize, got = PhoneService.dlGot;
                int pct = size > 0 ? (int) Math.min(100, got * 100 / size) : 0;
                dlBar.setIndeterminate(st0 == 1 && size <= 0);
                dlBar.setProgress(st0 == 2 ? 100 : pct);
                String sz = String.format(Locale.US, "%.1f / %.1f MB", got / 1048576.0, size / 1048576.0);
                dlText.setText(st0 == 1 ? "📥 Pobieram " + pct + "%  ·  " + sz + "\n" + PhoneService.dlName
                        : st0 == 2 ? "✅ Pobrano: " + PhoneService.dlName + " (w Pobranych)"
                        : "❌ Nie udało się: " + PhoneService.dlName + " (" + sz + ") – spróbuj ponownie");
                dlText.setTextColor(st0 == 3 ? 0xFFEF5350 : st0 == 2 ? 0xFF81C784 : 0xFFFFFFFF);
            }
        }
        int us = PhoneService.ulState;
        if (ulBox != null) {
            ulBox.setVisibility(us == 0 ? View.GONE : View.VISIBLE);
            if (us != 0) {
                long size = PhoneService.ulSize, sent = PhoneService.ulSent;
                int pct = size > 0 ? (int) Math.min(100, sent * 100 / size) : 0;
                ulBar.setProgress(us == 2 ? 100 : pct);
                String sz = String.format(Locale.US, "%.1f / %.1f MB", sent / 1048576.0, size / 1048576.0);
                ulText.setText(us == 1 ? "📤 Wysyłam do radia " + pct + "%  ·  " + sz + "\n" + PhoneService.ulName
                        : us == 4 ? "📤 Wysłano – czekam na potwierdzenie radia…\n" + PhoneService.ulName
                        : us == 2 ? "✅ Plik jest w radiu (Pobrane): " + PhoneService.ulName
                        : "❌ Nie udało się wysłać: " + PhoneService.ulName + " – spróbuj ponownie");
                ulText.setTextColor(us == 3 ? 0xFFEF5350 : us == 2 ? 0xFF81C784 : 0xFFFFFFFF);
            }
        }
        PhoneService s = PhoneService.instance;
        boolean conn = s != null && s.isConnected();
        String st = s == null ? "Usługa nie działa – zrób krok 2" : PhoneService.status;
        status.setText((conn ? "🟢 " : "🟠 ") + st);
        String name = Prefs.radioName(this);
        String mac = Prefs.radioMac(this);
        String radio = mac == null ? "nie wybrano" : ((name == null || name.isEmpty()) ? mac : name + " (" + mac + ")");
        int miss = (allPerms() ? 0 : 1) + (notifAccess() ? 0 : 1) + (battery() ? 0 : 1) + (mac != null ? 0 : 1)
                + (Settings.canDrawOverlays(this) ? 0 : 1) + (YanOkno.instance != null ? 0 : 1);
        permSummary.setText(miss == 0 ? "✅ Uprawnienia: wszystko gotowe"
                : "❌ Uprawnienia: brakuje " + miss + " – wejdź w „Uprawnienia i ustawienia”");
        permSummary.setTextColor(miss == 0 ? 0xFF81C784 : 0xFFEF9A9A);
        checks.setText(mark(allPerms()) + "  Uprawnienia\n"
                + mark(notifAccess()) + "  Dostęp do powiadomień\n"
                + mark(battery()) + "  Bateria bez ograniczeń\n"
                + mark(mac != null) + "  Radio: " + radio + "\n"
                + mark(Settings.canDrawOverlays(this)) + "  Wyświetlanie nad aplikacjami (dyktowanie)\n"
                + mark(YanOkno.instance != null) + "  Odczyt ekranu " + Yanosik.name() + " → radio");
        codeView.setText("Połączenie przez Wi-Fi (router w aucie albo hotspot telefonu)\nKod: " + Prefs.code(this)
                + "\nWpisz go raz w aplikacji na radiu → ⚙ Ustawienia → Zapisz kod.");
    }

    private static String mark(boolean ok) {
        return ok ? "✅" : "❌";
    }

    private String[] neededPerms() {
        List<String> l = new ArrayList<>(Arrays.asList(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ANSWER_PHONE_CALLS));
        if (Build.VERSION.SDK_INT >= 31) l.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS);
        return l.toArray(new String[0]);
    }

    private boolean allPerms() {
        for (String p : neededPerms()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private boolean notifAccess() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(getPackageName());
    }

    private boolean battery() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    // ------------------------------------------------------------------ akcje

    private void askPermissions() {
        if (allPerms()) {
            toast("Uprawnienia już są ✅");
            return;
        }
        requestPermissions(neededPerms(), 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (!allPerms()) {
            toast("Brakuje uprawnień – włącz je w Uprawnieniach aplikacji");
            openAppDetails();
        } else {
            PhoneService s = PhoneService.instance;
            if (s != null) s.resendAll();
        }
    }

    private void openNotifAccess() {
        toast("Włącz „Radio Centrum”. Jeśli jest zablokowane – patrz przycisk „Ustawienia aplikacji”.");
        safeStart(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
    }

    @SuppressLint("BatteryLife")
    private void askBattery() {
        if (battery()) {
            toast("Już ustawione ✅");
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            safeStart(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    /** Krok 6: włączenie usługi ułatwień dostępu, która czyta pływające okienko Yanosika. */
    private void openAccess() {
        if (YanOkno.instance != null) {
            toast("Już włączone ✅");
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Odczyt ekranu " + Yanosik.name() + " → radio")
                .setMessage("Za chwilę otworzą się Ułatwienia dostępu.\n\n"
                        + "1. Wejdź w „Zainstalowane aplikacje”.\n"
                        + "2. Wybierz „Radio Centrum – okienko Yanosika” i włącz.\n\n"
                        + "Jeśli jest wyszarzone: wróć tu, naciśnij „Ustawienia aplikacji (ograniczone ustawienia)” → ⋮ w rogu → "
                        + "„Zezwól na ograniczone ustawienia”, i spróbuj ponownie.\n\n"
                        + "Aplikacja czyta tylko ekran " + Yanosik.name() + " – nic innego.")
                .setPositiveButton("Otwórz", (d, w) -> safeStart(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .setNegativeButton("Anuluj", null)
                .show();
    }

    private void openOverlay() {
        if (Settings.canDrawOverlays(this)) {
            toast("Już ustawione ✅");
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            openAppDetails();
        }
    }

    private void openAppDetails() {
        safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName())));
    }

    @SuppressLint("MissingPermission")
    private void chooseRadio() {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            toast("Najpierw krok 1 – uprawnienia");
            askPermissions();
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) {
            toast("Włącz Bluetooth w telefonie");
            return;
        }
        final List<BluetoothDevice> devs = new ArrayList<>(ad.getBondedDevices());
        String[] items = new String[devs.size() + 1];
        for (int i = 0; i < devs.size(); i++) {
            String n = devs.get(i).getName();
            items[i] = (n == null || n.isEmpty() ? "(bez nazwy)" : n) + "\n" + devs.get(i).getAddress();
        }
        items[devs.size()] = "✏️ Wpisz adres radia ręcznie…";
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Wybierz Bluetooth radia")
                .setItems(items, (dlg, w) -> {
                    if (w == devs.size()) {
                        manualMac();
                    } else {
                        BluetoothDevice d = devs.get(w);
                        Prefs.setRadio(this, d.getAddress(), d.getName());
                        reconnect();
                    }
                })
                .setNegativeButton("Anuluj", null)
                .show();
    }

    private void manualMac() {
        final EditText e = new EditText(this);
        e.setHint("np. 0C:89:10:E3:74:D7");
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        String cur = Prefs.radioMac(this);
        if (cur != null) e.setText(cur);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Adres Bluetooth radia")
                .setView(box)
                .setPositiveButton("Zapisz", (d, w) -> {
                    String mac = e.getText().toString().trim().toUpperCase(Locale.US).replace('-', ':');
                    if (!BluetoothAdapter.checkBluetoothAddress(mac)) {
                        toast("Zły adres – wpisz w formacie 0C:89:10:E3:74:D7");
                        return;
                    }
                    Prefs.setRadio(this, mac, "Radio");
                    reconnect();
                })
                .setNegativeButton("Anuluj", null)
                .show();
    }

    private void reconnect() {
        PhoneService s = PhoneService.instance;
        if (s != null) s.reconnect();
        toast("Zapisano – łączę z radiem…");
    }

    private void resend() {
        PhoneService s = PhoneService.instance;
        if (s != null && s.isConnected()) {
            s.resendAll();
            toast("Wysłano ✅");
        } else {
            toast("Brak połączenia z radiem");
        }
    }

    /** Lista plików z Pobranych w radiu (z podfolderami) → wybór → zapis w Pobranych telefonu. */
    private void radioFiles() {
        radioFiles("");
    }

    private void radioFiles(final String dir) {
        final PhoneService s = PhoneService.instance;
        if (s == null || !s.isConnected()) {
            toast("Brak połączenia z radiem");
            return;
        }
        PhoneService.filesCallback = (list, err) -> {
            PhoneService.filesCallback = null;
            if (err != null && !err.isEmpty()) {
                toast(err);
                return;
            }
            final boolean sub = !dir.isEmpty();
            int extra = sub ? 1 : 0;
            final String[] names = new String[list.length() + extra];
            final boolean[] isDir = new boolean[list.length() + extra];
            String[] labels = new String[list.length() + extra];
            if (sub) {
                names[0] = "..";
                isDir[0] = true;
                labels[0] = "⬆ Wyżej (wróć)";
            }
            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject o = list.optJSONObject(i);
                int k = i + extra;
                names[k] = o == null ? "" : o.optString("n");
                isDir[k] = o != null && o.optBoolean("dir");
                if (isDir[k]) {
                    labels[k] = "📁 " + names[k] + "\nfolder · " + (o == null ? 0 : o.optInt("c")) + " plików";
                } else {
                    long sz = o == null ? 0 : o.optLong("s");
                    String size = sz >= 1024 * 1024 ? String.format(Locale.US, "%.1f MB", sz / 1048576.0)
                            : String.format(Locale.US, "%d kB", Math.max(1, sz / 1024));
                    labels[k] = "📄 " + names[k] + "\n" + size;
                }
            }
            if (labels.length == 0) {
                toast("W Pobranych w radiu nie ma plików");
                return;
            }
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(sub ? "Radio: Pobrane/" + dir : "Pliki w radiu (Pobrane)")
                    .setItems(labels, (d, w) -> {
                        if (isDir[w]) {
                            if ("..".equals(names[w])) {
                                int cut = dir.lastIndexOf('/');
                                radioFiles(cut < 0 ? "" : dir.substring(0, cut));
                            } else {
                                radioFiles(sub ? dir + "/" + names[w] : names[w]);
                            }
                            return;
                        }
                        PhoneService ps = PhoneService.instance;
                        if (ps != null) {
                            ps.requestFile(sub ? dir + "/" + names[w] : names[w]);
                            toast("Pobieram: " + names[w] + " – chwilę to potrwa");
                        }
                    })
                    .setNegativeButton("Zamknij", null)
                    .show();
        };
        s.requestFileList(dir);
        toast(dir.isEmpty() ? "Pytam radio o pliki…" : "Otwieram folder " + dir + "…");
    }

    private Button yanButton;

    private void updateYanButton() {
        String y = Yanosik.pkg(this);
        String n = Yanosik.name();
        yanButton.setText(y == null ? "🗺 " + n + ": nie znalazłem go w telefonie"
                : Prefs.yanAuto(this) ? "🗺 " + n + " z radiem: WŁĄCZONE ✔\n(włącza się po połączeniu, wyłącza po rozłączeniu)"
                : "🗺 " + n + " z radiem: WYŁĄCZONE ✖");
    }

    /** Dziennik Yanosika: dzisiaj albo wybrany dzień (14 dni), wszystko albo tylko ostrzeżenia na radio. */
    private void yanLog() {
        java.io.File[] d = Yanosik.days(this);
        if (d.length == 0) {
            showLog(Yanosik.name() + " – dziennik", Yanosik.logText(), null);
            return;
        }
        showDay(d[0], false);
    }

    private void showDay(final java.io.File f, final boolean only) {
        String day = f.getName().replace(".txt", "");
        showLog((only ? "Ostrzeżenia na radio · " : "Dziennik · ") + day, Yanosik.dayText(f, only), f);
    }

    private void showLog(String title, final String body, final java.io.File f) {
        TextView t = text(body, 14, 0xFFE0E0E0, false);
        t.setTextIsSelectable(true);
        int p = dp(14);
        t.setPadding(p, p, p, p);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final AlertDialog[] dlg = {null};
        if (f != null) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(p, p / 2, p, 0);
            Button b1 = button("📅 Inny dzień", 0xFF5E35B1, v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                pickDay();
            });
            Button b2 = button(title.startsWith("Ostrzeżenia") ? "📋 Wszystko" : "🚨 Tylko ostrzeżenia", 0xFFC62828, v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                showDay(f, !title.startsWith("Ostrzeżenia"));
            });
            LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            h.rightMargin = dp(6);
            row.addView(b1, h);
            row.addView(b2, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            box.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        box.addView(sv);
        dlg[0] = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Zamknij", null)
                .setNeutralButton("Kopiuj", (dd, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("Yanosik", body));
                    toast("Skopiowano – możesz wkleić w czacie");
                })
                .setNegativeButton("Wyślij", (dd, w) -> {
                    Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body);
                    safeStart(Intent.createChooser(s, "Wyślij dziennik"));
                })
                .show();
    }

    private void pickDay() {
        final java.io.File[] d = Yanosik.days(this);
        String[] n = new String[d.length];
        for (int i = 0; i < d.length; i++) n[i] = d[i].getName().replace(".txt", "");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Który dzień?")
                .setItems(n, (dd, w) -> showDay(d[w], false))
                .show();
    }

    /** Lista ikonek złapanych z okienka Yanosika – nadaj każdej nazwę, wtedy radio pokaże co to jest. */
    private void teachIcons() {
        java.io.File[] fs = Ikony.files(this);
        if (fs.length == 0) {
            toast("Brak ikonek – pojawią się po pierwszych ostrzeżeniach Yanosika w trasie");
            return;
        }
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = dp(12);
        list.setPadding(p, p, p, p);
        TextView hint = text("Stuknij ikonkę i wybierz, co oznacza. Wystarczy raz – potem radio będzie ją rozpoznawać.",
                15, 0xFFB0BEC5, false);
        list.addView(hint);
        final AlertDialog[] dlg = {null};
        for (final java.io.File f : fs) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            android.widget.ImageView iv = new android.widget.ImageView(this);
            iv.setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath()));
            row.addView(iv, new LinearLayout.LayoutParams(dp(64), dp(64)));
            int li = Ikony.labelIndex(this, f);
            String nm = f.getName().replace("ikona-", "").replace(".png", "");
            TextView t = text((li >= 0 ? Ikony.LABELS[li][0] : "❔ bez nazwy – stuknij") + "\n" + nm, 16,
                    li >= 0 ? 0xFF81C784 : 0xFFFFD54F, li < 0);
            t.setPadding(dp(12), 0, 0, 0);
            row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row.setOnClickListener(v -> {
                String[] names = new String[Ikony.LABELS.length + 1];
                for (int i = 0; i < Ikony.LABELS.length; i++) names[i] = Ikony.LABELS[i][0];
                names[Ikony.LABELS.length] = "🗑 Usuń tę ikonkę";
                new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Co oznacza ta ikonka?")
                        .setItems(names, (d, w) -> {
                            if (w == Ikony.LABELS.length) Ikony.delete(this, f);
                            else Ikony.setLabel(this, f, w);
                            if (dlg[0] != null) dlg[0].dismiss();
                            teachIcons();
                        })
                        .show();
            });
            list.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        dlg[0] = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("🎓 Ikony Yanosika")
                .setView(sv)
                .setPositiveButton("Gotowe", null)
                .show();
    }

    private void safeStart(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            toast("Nie udało się otworzyć ustawień");
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------------ wygląd

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private static int darker(int c) {
        int a = (c >>> 24) & 0xFF;
        int r = (int) (((c >> 16) & 0xFF) * 0.7f);
        int g = (int) (((c >> 8) & 0xFF) * 0.7f);
        int b = (int) ((c & 0xFF) * 0.7f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String s, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, round(darker(color), 14));
        sl.addState(new int[]{}, round(color, 14));
        b.setBackground(sl);
        b.setStateListAnimator(null);
        b.setMinHeight(dp(56));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams lp(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topDp);
        return p;
    }
}
