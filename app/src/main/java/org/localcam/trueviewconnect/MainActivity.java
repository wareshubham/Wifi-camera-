package org.localcam.trueviewconnect;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.ui.PlayerView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

@UnstableApi
public final class MainActivity extends ComponentActivity {
    private static final int BG = 0xff0c141c, CARD = 0xff15242f, FIELD = 0xff203340, TEXT = 0xffedf5f6, MUTED = 0xff9ab0bd, ACCENT = 0xff57d9bc, INK = 0xff102821;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<CameraRecord> cameras = new ArrayList<>();
    private CameraStore store;
    private boolean storeHealthy = true, full = false, muted = false;
    private String screen = "home";
    private int generation = 0, busyGeneration = -1;
    private LinearLayout content;
    private Form form;
    private ActivityResultLauncher<ScanOptions> scanner;
    private ActivityResultLauncher<String> pairingPicker;
    private java.util.function.Consumer<Uri> pairingResult;
    private CameraRecord liveCamera;
    private ExoPlayer player;
    private PlayerView playerView;
    private TextView liveStatus, ptzStatus;
    private H264Compat compat;
    private android.view.SurfaceView compatView;
    private boolean preferCompat = false;
    private String lastPlaybackDiagnostic = "";
    private String lastSdpDiagnostic = "";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().getDecorView().setSystemUiVisibility(0);
        store = new CameraStore(this);
        try { cameras = store.load(); } catch (Exception e) { storeHealthy = false; }
        pairingPicker = registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.GetContent(), uri -> {
            if (uri != null && pairingResult != null) pairingResult.accept(uri);
        });
        scanner = registerForActivityResult(new ScanContract(), result -> {
            if (result.getContents() == null) return;
            if (!screen.equals("edit") || form == null) showEdit(new CameraRecord());
            importQr(result.getContents());
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (screen.equals("live") && full) { full = false; showLive(liveCamera); }
                else if (!screen.equals("home")) showHome(); else finish();
            }
        });
        showHome();
    }
    @Override protected void onStart() { super.onStart(); if (screen.equals("live") && player == null && playerView != null) startPlayer(); }
    @Override protected void onStop() { releasePlayer(); super.onStop(); }
    @Override protected void onDestroy() { releasePlayer(); worker.shutdownNow(); super.onDestroy(); }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private GradientDrawable rounded(int color, int radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private LinearLayout vertical() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout horizontal() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private void add(LinearLayout parent, View child, int top) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(top); parent.addView(child, p); }
    private void weighted(LinearLayout parent, View child, int left) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f); p.leftMargin = dp(left); parent.addView(child, p); }
    private TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); t.setLineSpacing(dp(2), 1f); return t;
    }
    private Button button(String label, boolean primary, Runnable run) {
        Button b = new Button(this); b.setText(label); b.setTextSize(14); b.setAllCaps(false); b.setTextColor(primary ? INK : TEXT);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD); b.setMinimumHeight(dp(48)); b.setMinHeight(dp(48)); b.setPadding(dp(12), dp(9), dp(12), dp(9));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3388ddcc), rounded(primary ? ACCENT : FIELD, 12), null));
        b.setOnClickListener(v -> run.run()); return b;
    }
    private void label(LinearLayout l, String s) { add(l, text(s, 12, MUTED, true), 14); }
    private void note(LinearLayout l, String s) { add(l, text(s, 14, MUTED, false), 8); }
    private void title(LinearLayout l, String s) { add(l, text(s, 25, TEXT, true), 8); }
    private LinearLayout card(LinearLayout parent) { LinearLayout c = vertical(); c.setBackground(rounded(CARD, 16)); c.setPadding(dp(16), dp(14), dp(16), dp(16)); add(parent, c, 14); return c; }
    private EditText input(LinearLayout l, String label, String hint, String value, int type, boolean multiline) {
        label(l, label); EditText e = new EditText(this); e.setTextColor(TEXT); e.setHintTextColor(MUTED); e.setTextSize(15);
        e.setBackground(rounded(FIELD, 10)); e.setPadding(dp(13), dp(12), dp(13), dp(12)); e.setHint(hint); e.setSingleLine(!multiline); e.setInputType(multiline ? type | InputType.TYPE_TEXT_FLAG_MULTI_LINE : type);
        if (multiline) { e.setMinLines(2); e.setMaxLines(5); }
        if ((type & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD) { e.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance()); e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO); }
        e.setText(value); e.setSaveEnabled(false); add(l, e, 5); return e;
    }
    private static String value(EditText e) { return e.getText().toString(); }
    private void installRoot(LinearLayout root, boolean compact) {
        int padding = dp(compact ? 8 : 18);
        root.setBackgroundColor(BG); root.setPadding(padding, padding, padding, padding);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int l, t, r, b;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                l = i.left; t = i.top; r = i.right; b = i.bottom;
            } else { l = insets.getSystemWindowInsetLeft(); t = insets.getSystemWindowInsetTop(); r = insets.getSystemWindowInsetRight(); b = insets.getSystemWindowInsetBottom(); }
            v.setPadding(padding + l, padding + t, padding + r, padding + b); return insets;
        });
        setContentView(root); root.requestApplyInsets();
    }
    private LinearLayout page(String name, boolean scroll) {
        releasePlayer(); generation++; busyGeneration = -1; screen = name; form = null; pairingResult = null;
        LinearLayout root = vertical(); installRoot(root, name.equals("live"));
        if (scroll) {
            ScrollView s = new ScrollView(this); s.setFillViewport(true); s.setClipToPadding(false); root.addView(s, new LinearLayout.LayoutParams(-1, -1));
            content = vertical(); s.addView(content, new ScrollView.LayoutParams(-1, -2));
            content.setPadding(0, 0, 0, dp(14));
        } else content = root;
        return content;
    }
    private void backHeader(LinearLayout l, String heading, String subtitle) {
        add(l, button("\u2039  Cameras", false, this::showHome), 0); title(l, heading); note(l, subtitle);
    }
    private void showHome() {
        full = false; liveCamera = null; preferCompat = false;
        LinearLayout l = page("home", true);
        add(l, text("LOCAL CAMERA VIEWER", 12, ACCENT, true), 0);
        add(l, text("TrueView Connect", 31, TEXT, true), 4);
        note(l, "Unofficial \u2022 ONVIF / RTSP \u2022 No cloud account");
        LinearLayout actions = horizontal(); weighted(actions, button("+ Add camera", true, () -> showEdit(new CameraRecord())), 0); weighted(actions, button("Discover LAN", false, this::showDiscovery), 8); add(l, actions, 20);
        add(l, button("Wi-Fi setup / pairing QR", false, this::showWifi), 8);
        if (!storeHealthy) {
            LinearLayout error = card(l); add(error, text("Camera storage unavailable", 17, TEXT, true), 0);
            note(error, "Existing encrypted data could not be read. Saving is blocked until you reset the local database.");
            add(error, button("Reset saved cameras", false, () -> new AlertDialog.Builder(this).setTitle("Delete local camera records?").setMessage("This will erase saved camera credentials from this app only.").setNegativeButton("Cancel", null).setPositiveButton("Delete", (d,w) -> {
                try { store.clear(); cameras.clear(); storeHealthy = true; showHome(); } catch (Exception e) { message("Could not reset encrypted storage."); }
            }).show()), 10);
        }
        add(l, text("YOUR CAMERAS  /  " + cameras.size(), 12, MUTED, true), 24);
        if (cameras.isEmpty()) {
            LinearLayout c = card(l); add(c, text("No cameras yet", 19, TEXT, true), 0);
            note(c, "Connect the camera to your Wi-Fi first. Discover it on the same network or enter its RTSP / ONVIF address.");
            add(c, button("Scan camera QR", false, () -> { showEdit(new CameraRecord()); scan(); }), 14);
        }
        for (CameraRecord r : cameras) {
            LinearLayout c = card(l);
            add(c, text(r.name, 20, TEXT, true), 0);
            String detail = "Not configured";
            try { if (!r.rtsp.isEmpty()) detail = Protocol.endpoint(r.rtsp, "rtsp", "rtsps").getHost() + "  \u2022  RTSP configured"; else if (!r.onvif.isEmpty()) detail = Protocol.endpoint(r.onvif, "http", "https").getHost() + "  \u2022  ONVIF endpoint"; else if (!r.deviceId.isEmpty()) detail = "Device QR saved; pairing required"; } catch (Exception ignored) {}
            note(c, detail);
            LinearLayout row = horizontal(); weighted(row, button("Live view", true, () -> showLive(r.copy())), 0); weighted(row, button("Edit", false, () -> showEdit(r.copy())), 7); weighted(row, button("Remove", false, () -> confirmRemove(r)), 7); add(c, row, 12);
        }
        LinearLayout help = card(l); add(help, text("Before connecting", 16, TEXT, true), 0);
        note(help, "Enable ONVIF/RTSP on the camera if available. Use its own camera credentials and select an H.264 or H.265 stream. Vendor-only setup and remote cloud viewing are not supported.");
        add(help, button("Official Trueview downloads", false, this::vendor), 10);
    }
    private void vendor() { launch(new Intent(Intent.ACTION_VIEW, Uri.parse("https://trueview.co.in/downloads/"))); }
    private void launch(Intent i) { try { startActivity(i); } catch (Exception e) { message("No compatible app is available."); } }
    private void confirmRemove(CameraRecord r) {
        new AlertDialog.Builder(this).setTitle("Remove " + r.name + "?").setMessage("Only this app's local record will be deleted. The camera itself will not be reset.")
            .setNegativeButton("Cancel", null).setPositiveButton("Remove", (d,w) -> {
                List<CameraRecord> next = new ArrayList<>(cameras); next.removeIf(c -> c.id.equals(r.id)); if (persist(next)) showHome();
            }).show();
    }
    private boolean persist(List<CameraRecord> next) {
        if (!storeHealthy) { message("Reset the unavailable local database before saving."); return false; }
        try { store.save(next); cameras = next; return true; } catch (Exception e) { message("Encrypted camera storage could not be written."); return false; }
    }
    private final class Form {
        CameraRecord draft;
        EditText name, qr, onvif, rtsp, user, password;
        TextView status;
        Form(CameraRecord record) { draft = record.copy(); }
        CameraRecord read() {
            CameraRecord r = draft.copy(); r.name = value(name).trim(); if (r.name.isEmpty()) r.name = "Camera";
            r.deviceId = value(qr).trim(); if (r.deviceId.length() > 4096) throw new IllegalArgumentException("Device QR text is too long");
            String endpoint = value(onvif).trim(), stream = value(rtsp).trim();
            r.user = value(user); r.password = value(password);
            if (!endpoint.isEmpty()) {
                URI u = Protocol.endpoint(endpoint, "http", "https");
                if (u.getUserInfo() != null) throw new IllegalArgumentException("Enter ONVIF credentials in the separate username and password fields"); endpoint = u.toASCIIString();
            }
            if (!stream.isEmpty()) {
                URI u = Protocol.endpoint(stream, "rtsp", "rtsps");
                if (u.getRawUserInfo() != null) {
                    if (r.user.isEmpty()) {
                        String[] info = u.getRawUserInfo().split(":", 2); r.user = Uri.decode(info[0]); r.password = info.length > 1 ? Uri.decode(info[1]) : "";
                    }
                    stream = Protocol.stripUserInfo(u);
                } else stream = u.toASCIIString();
            }
            if (!endpoint.equals(draft.onvif) || !stream.equals(draft.rtsp) || !r.user.equals(draft.user) || !r.password.equals(draft.password)) { r.ptz = ""; r.token = ""; }
            r.onvif = endpoint; r.rtsp = stream;
            if (!Protocol.tlsEndpoint(stream).equals(r.tlsPinEndpoint) || !endpoint.equals(draft.onvif)) { r.tlsPin = ""; r.tlsPinEndpoint = ""; }
            return r;
        }
        void resolved(CameraRecord r) { draft = r.copy(); name.setText(r.name); qr.setText(r.deviceId); onvif.setText(r.onvif); rtsp.setText(r.rtsp); user.setText(r.user); password.setText(r.password); }
    }
    private void showEdit(CameraRecord record) {
        LinearLayout l = page("edit", true); Form f = new Form(record); form = f;
        backHeader(l, "Camera setup", "Scan the label or enter a local camera address. Scanning does not pair a Trueview cloud camera.");
        LinearLayout c = card(l);
        f.name = input(c, "CAMERA NAME", "e.g. Front gate", record.name, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, false);
        f.qr = input(c, "DEVICE QR / IDENTIFIER (optional)", "Scan or paste the camera label", record.deviceId, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, true);
        add(c, button("Scan camera QR", true, this::scan), 10);
        LinearLayout net = card(l); add(net, text("Local connection", 19, TEXT, true), 0);
        f.onvif = input(net, "ONVIF DEVICE SERVICE (optional)", "http://192.168.1.50/onvif/device_service", record.onvif, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, false);
        f.rtsp = input(net, "RTSP / RTSPS STREAM (optional)", "rtsp://192.168.1.50:554/stream", record.rtsp, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, false);
        f.user = input(net, "CAMERA USERNAME", "ONVIF / RTSP user", record.user, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, false);
        f.password = input(net, "CAMERA PASSWORD", "Camera password, not Wi-Fi password", record.password, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, false);
        f.status = text("Use ONVIF to obtain the actual RTSP or encrypted RTSPS stream URI. URLs above are examples, not Trueview-specific defaults.", 13, MUTED, false); add(net, f.status, 12);
        add(net, button("Find stream via ONVIF", false, () -> resolve(f)), 12);
        if (!record.tlsPin.isEmpty()) add(l, button("Forget saved TLS certificate", false, () -> {
            new AlertDialog.Builder(this).setTitle("Remove camera certificate pin?")
                .setMessage("Only do this if you have verified the camera's identity. Save the camera again to persist this change.")
                .setNegativeButton("Cancel", null).setPositiveButton("Forget", (d,w) -> {
                    f.draft.tlsPin = ""; f.draft.tlsPinEndpoint = ""; f.status.setText("TLS pin cleared. Save camera to keep this change.");
                }).show();
        }), 8);
        add(l, button("Save camera", true, () -> {
            CameraRecord r; try { r = f.read(); } catch (IllegalArgumentException e) { message(e.getMessage()); return; }
            if (r.onvif.isEmpty() && r.rtsp.isEmpty() && r.deviceId.isEmpty()) { message("Enter a camera address or scan its label first."); return; }
            List<CameraRecord> next = new ArrayList<>(cameras); int index = -1;
            for (int i = 0; i < next.size(); i++) if (next.get(i).id.equals(r.id)) index = i;
            if (index == -1) next.add(r); else next.set(index, r); if (persist(next)) showHome();
        }), 16);
        add(l, button("Test live stream (without saving)", false, () -> {
            try { CameraRecord r = f.read(); if (r.rtsp.isEmpty()) { message("Enter an RTSP stream or use Find stream via ONVIF first."); return; } showLive(r); } catch (IllegalArgumentException e) { message(e.getMessage()); }
        }), 8);
        note(l, "Credentials are encrypted on this device when saved. RTSP and HTTP ONVIF may not encrypt network traffic; use a trusted LAN.");
    }
    private void scan() {
        try { scanner.launch(new ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan the QR code on your camera").setBeepEnabled(false).setOrientationLocked(false).setBarcodeImageEnabled(false)); }
        catch (Exception e) { message("QR scanning is unavailable. Paste the label text instead."); }
    }
    private void importQr(String raw) {
        if (raw.length() > 4096) { message("QR content is too large."); return; }
        Form f = form; if (f == null) return; String s = raw.trim();
        if (s.regionMatches(true, 0, "rtsp://", 0, 7) || s.regionMatches(true, 0, "rtsps://", 0, 8)) {
            try {
                URI u = Protocol.endpoint(s, "rtsp", "rtsps"); f.rtsp.setText(Protocol.stripUserInfo(u));
                if (u.getRawUserInfo() != null) {
                    String[] info = u.getRawUserInfo().split(":", 2); f.user.setText(Uri.decode(info[0])); f.password.setText(info.length > 1 ? Uri.decode(info[1]) : "");
                }
                f.status.setText("RTSP/RTSPS URL imported. Verify this camera before connecting."); return;
            } catch (IllegalArgumentException ignored) {}
        }
        f.qr.setText(raw); f.status.setText("QR captured. If this is a proprietary device identifier, use TrueCloud for initial setup and enter the local endpoint here.");
    }
    private void resolve(Form f) {
        CameraRecord r; try { r = f.read(); } catch (IllegalArgumentException e) { message(e.getMessage()); return; }
        if (r.onvif.isEmpty()) { message("Enter the ONVIF device service URL or discover cameras on the LAN."); return; }
        runTask(f.status, "Reading ONVIF capabilities and media profiles...", () -> Onvif.inspect(r), services -> {
            if (!sameConnectionForm(f, r)) { f.status.setText("Camera settings changed; run discovery again."); return; }
            String[] names = services.profiles.stream().map(Onvif.Profile::toString).toArray(String[]::new);
            f.status.setText("Found " + names.length + " media profile(s). Select a video profile; actual codec is detected from SDP.");
            new AlertDialog.Builder(this).setTitle("Select stream profile").setItems(names, (dialog, which) -> {
                Onvif.Profile p = services.profiles.get(which);
                runTask(f.status, "Requesting RTSP stream URI...", () -> Onvif.stream(r, services, p), uri -> {
                    if (!sameConnectionForm(f, r)) { f.status.setText("Camera settings changed; run discovery again."); return; }
                    URI streamUri = URI.create(uri);
                    if (streamUri.getRawUserInfo() != null && r.user.isEmpty()) {
                        String[] info = streamUri.getRawUserInfo().split(":", 2);
                        r.user = Uri.decode(info[0]); r.password = info.length > 1 ? Uri.decode(info[1]) : "";
                    }
                    r.rtsp = Protocol.stripUserInfo(streamUri); r.ptz = p.ptz; r.token = p.token;
                    if (!Protocol.tlsEndpoint(r.rtsp).equals(r.tlsPinEndpoint)) { r.tlsPin = ""; r.tlsPinEndpoint = ""; }
                    f.resolved(r);
                    f.status.setText("Stream resolved. " + (r.ptz.isEmpty() ? "No PTZ advertised for this profile." : "PTZ available.") + " Save or test the stream.");
                });
            }).setNegativeButton("Cancel", null).show();
        });
    }
    private boolean sameConnectionForm(Form f, CameraRecord original) {
        try { CameraRecord now = f.read(); return now.name.equals(original.name) && now.deviceId.equals(original.deviceId) && now.onvif.equals(original.onvif) && now.rtsp.equals(original.rtsp) && now.user.equals(original.user) && now.password.equals(original.password); }
        catch (IllegalArgumentException e) { return false; }
    }
    private void showDiscovery() {
        LinearLayout l = page("discover", true);
        backHeader(l, "Discover cameras", "ONVIF WS-Discovery on your local Wi-Fi. Ensure camera and phone are on the same subnet and client isolation is disabled.");
        TextView status = text("Ready", 14, MUTED, false); add(l, status, 16);
        LinearLayout results = vertical();
        Runnable refresh = () -> runTask(status, "Searching for ONVIF cameras (about 4 seconds)...", () -> {
            WifiManager manager = (WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
            WifiManager.MulticastLock lock = manager == null ? null : manager.createMulticastLock("trueview-onvif");
            try { if (lock != null) { lock.setReferenceCounted(false); lock.acquire(); } return Onvif.discover(); }
            finally { if (lock != null && lock.isHeld()) lock.release(); }
        }, found -> {
            results.removeAllViews(); status.setText(found.size() + " ONVIF endpoint(s) found");
            if (found.isEmpty()) note(results, "No response. Check the camera's network setup, ONVIF setting, Wi-Fi isolation and firewall. You can add its IP manually.");
            for (Onvif.Found device : found) {
                LinearLayout c = card(results); add(c, text(device.name, 19, TEXT, true), 0); note(c, device.ip); note(c, device.endpoint);
                add(c, button("Use this camera", true, () -> { CameraRecord r = new CameraRecord(); r.name = device.name; r.onvif = device.endpoint; showEdit(r); }), 10);
            }
        });
        add(l, button("Search again", true, refresh), 12); add(l, button("Enter address manually", false, () -> showEdit(new CameraRecord())), 8); add(l, results, 4); refresh.run();
    }
    private void showWifi() {
        LinearLayout l = page("wifi", true);
        backHeader(l, "Wi-Fi setup", "Use a saved pairing screenshot offline or generate a standard QR. Camera acceptance depends on firmware.");
        LinearLayout intro = card(l); add(intro, text("1  Prepare the camera", 18, TEXT, true), 0);
        note(intro, "Use your model's official instructions to put the camera in pairing mode. Many models require TrueCloud or TrueCloud Plus and Bluetooth or a camera hotspot. Most older models require 2.4 GHz Wi-Fi.");
        add(intro, button("Open phone Wi-Fi settings", false, () -> launch(new Intent(Settings.ACTION_WIFI_SETTINGS))), 10);
        add(intro, button("Get official setup app", false, this::vendor), 8);
        LinearLayout c = card(l); add(c, text("2  Generate a Wi-Fi QR", 18, TEXT, true), 0);
        EditText ssid = input(c, "WI-FI NAME / SSID", "2.4 GHz network name", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, false);
        EditText password = input(c, "WI-FI PASSWORD", "Network password", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, false);
        label(c, "SECURITY"); Spinner security = new Spinner(this); ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, new String[]{"WPA / WPA2", "Open (no password)", "WEP (legacy)"}); adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); security.setAdapter(adapter); add(c, security, 5);
        CheckBox hidden = new CheckBox(this); hidden.setText("Hidden network"); hidden.setTextColor(TEXT); add(c, hidden, 5);
        ImageView qr = new ImageView(this); qr.setContentDescription("Wi-Fi QR code containing network credentials"); qr.setAdjustViewBounds(true); qr.setScaleType(ImageView.ScaleType.FIT_CENTER); qr.setVisibility(View.GONE);
        TextView qrStatus = text("Standard WIFI: QR codes are normally read by phones. Only use with a camera if its documentation explicitly supports this format.", 13, MUTED, false);
        Runnable clear = () -> { qr.setImageDrawable(null); qr.setVisibility(View.GONE); qrStatus.setText("QR cleared. Wi-Fi credentials are not saved by this app."); };
        android.text.TextWatcher invalidateQr = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { if (qr.getVisibility() == View.VISIBLE) clear.run(); }
            public void afterTextChanged(android.text.Editable s) {}
        };
        ssid.addTextChangedListener(invalidateQr); password.addTextChangedListener(invalidateQr);
        hidden.setOnCheckedChangeListener((v, checked) -> { if (qr.getVisibility() == View.VISIBLE) clear.run(); });
        security.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(android.widget.AdapterView<?> parent, View v, int position, long id) { if (qr.getVisibility() == View.VISIBLE) clear.run(); }
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        add(c, button("Generate standard Wi-Fi QR", true, () -> {
            try {
                String[] modes = {"WPA", "nopass", "WEP"}; String payload = Protocol.wifiQr(value(ssid), value(password), modes[security.getSelectedItemPosition()], hidden.isChecked());
                qr.setImageBitmap(qrBitmap(payload)); qr.setVisibility(View.VISIBLE); qrStatus.setText("Standard Wi-Fi QR. Contains your Wi-Fi password; keep it private. Trueview camera pairing is unverified.");
            } catch (Exception e) { clear.run(); message(e instanceof IllegalArgumentException ? e.getMessage() : "Could not encode QR code."); }
        }), 12);
        note(c, "Experimental TrueCloud pairing • Enter a visible 2.4 GHz WPA2 network above. Choose your own saved setup screenshot. The app reads it locally and replaces the Wi-Fi fields. Account binding may still need internet.");
        pairingResult = uri -> {
            clear.run();
            final int pageId = generation;
            qrStatus.setText("Reading pairing screenshot…");
            worker.execute(() -> {
                String decoded;
                try { decoded = readPairingImage(uri); }
                catch (Exception ignored) { decoded = null; }
                final String template = decoded;
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing() || generation != pageId) return;
                    clear.run();
                    if (template == null) {
                        qrStatus.setText("Could not read QR. Choose a clear screenshot of the pairing code.");
                        return;
                    }
                    try {
                        if (security.getSelectedItemPosition() != 0 || hidden.isChecked())
                            throw new IllegalArgumentException();
                        String payload = PairingQr.rewrite(template, value(ssid), value(password));
                        qr.setImageBitmap(qrBitmap(payload));
                        qr.setVisibility(View.VISIBLE);
                        qrStatus.setText("Keep this code private. Show it to the camera from 15–25 cm. Check the router’s DHCP leases, then try ONVIF discovery on the same LAN.");
                    } catch (Exception ignored) {
                        qrStatus.setText("Check the screenshot format and network. Use a visible SSID (1–32 bytes) and WPA2 password (8–63 printable ASCII characters).");
                    }
                });
            });
        };
        add(c, button("Use TrueCloud QR screenshot", true, () -> {
            clear.run();
            try { pairingPicker.launch("image/*"); }
            catch (Exception ignored) { message("No image picker available."); }
        }), 10);
        add(c, qrStatus, 12);
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(-1, dp(280)); qp.topMargin = dp(10); c.addView(qr, qp);
        add(c, button("Clear QR and Wi-Fi password", false, () -> { clear.run(); password.setText(""); }), 10);
        LinearLayout advanced = card(l); add(advanced, text("Advanced: custom QR payload", 17, TEXT, true), 0);
        note(advanced, "For documented model-specific pairing data only. This app does not invent or reverse-engineer Trueview QR formats.");
        EditText raw = input(advanced, "EXACT PAYLOAD", "Paste the documented payload", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, true);
        ImageView custom = new ImageView(this); custom.setContentDescription("Custom pairing QR"); custom.setAdjustViewBounds(true); custom.setVisibility(View.GONE);
        add(advanced, button("Generate custom QR", false, () -> {
            try { String p = value(raw); if (p.isEmpty() || p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 1200) throw new IllegalArgumentException("Enter 1 to 1200 UTF-8 bytes"); custom.setImageBitmap(qrBitmap(p)); custom.setVisibility(View.VISIBLE); }
            catch (Exception e) { custom.setVisibility(View.GONE); custom.setImageDrawable(null); message("Cannot encode this payload."); }
        }), 10);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, dp(280)); cp.topMargin = dp(10); advanced.addView(custom, cp);
        add(advanced, button("Clear custom QR", false, () -> { raw.setText(""); custom.setImageDrawable(null); custom.setVisibility(View.GONE); }), 10);
        note(l, "Once the camera joins your network, return to Cameras and use Discover LAN. Screenshots are disabled to protect credentials.");
    }
    private String readPairingImage(Uri uri) throws Exception {
        if (!"content".equals(uri.getScheme())) throw new java.io.IOException();
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            android.graphics.BitmapFactory.decodeStream(in, null, opts);
        }
        if (opts.outWidth <= 0 || opts.outHeight <= 0 || Math.max(opts.outWidth, opts.outHeight) > 16384)
            throw new java.io.IOException();
        opts.inJustDecodeBounds = false;
        opts.inSampleSize = 1;
        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2048) opts.inSampleSize *= 2;
        Bitmap bitmap;
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            bitmap = android.graphics.BitmapFactory.decodeStream(in, null, opts);
        }
        if (bitmap == null) throw new java.io.IOException();
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        int[] rgb = new int[w*h];
        bitmap.getPixels(rgb, 0, w, 0, 0, w, h);
        bitmap.recycle();
        com.google.zxing.RGBLuminanceSource source = new com.google.zxing.RGBLuminanceSource(w, h, rgb);
        return new com.google.zxing.qrcode.QRCodeReader().decode(new com.google.zxing.BinaryBitmap(
                new com.google.zxing.common.HybridBinarizer(source))).getText();
    }

    private Bitmap qrBitmap(String payload) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class); hints.put(EncodeHintType.CHARACTER_SET, "UTF-8"); hints.put(EncodeHintType.MARGIN, 4);
        BitMatrix matrix = new MultiFormatWriter().encode(payload, BarcodeFormat.QR_CODE, 768, 768, hints);
        int w = matrix.getWidth(), h = matrix.getHeight(); int[] pixels = new int[w*h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) pixels[y*w+x] = matrix.get(x,y) ? Color.BLACK : Color.WHITE;
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
    }
    private void showLive(CameraRecord record) {
        if (record == null) { showHome(); return; }
        if (record.rtsp.isEmpty()) { showEdit(record); message("Find or enter the RTSP stream first."); return; }
        liveCamera = record.copy(); LinearLayout l = page("live", false);
        LinearLayout top = horizontal(); weighted(top, button(full ? "Exit full screen" : "\u2039  Cameras", false, () -> { if (full) { full = false; showLive(liveCamera); } else showHome(); }), 0);
        weighted(top, button(full ? "Reconnect" : "Full screen", false, () -> { if (full) startPlayer(); else { full = true; showLive(liveCamera); } }), 8); add(l, top, 0);
        if (!full) { add(l, text(record.name, 20, TEXT, true), 9); liveStatus = text("Connecting...", 12, MUTED, false); add(l, liveStatus, 4); } else liveStatus = null;
        compatView = null;
        playerView = new PlayerView(this); playerView.setBackgroundColor(Color.BLACK); playerView.setUseController(true); playerView.setControllerShowTimeoutMs(2500);
        LinearLayout.LayoutParams pv = new LinearLayout.LayoutParams(-1, 0, 1); pv.topMargin = dp(8); l.addView(playerView, pv);
        if (!full) {
            LinearLayout controls = horizontal(); weighted(controls, button("Reconnect", false, this::startPlayer), 0);
            Button audio = button(muted ? "Unmute audio" : "Mute audio", false, () -> {}); audio.setOnClickListener(v -> { muted = !muted; if (player != null) player.setVolume(muted ? 0f : 1f); audio.setText(muted ? "Unmute audio" : "Mute audio"); }); weighted(controls, audio, 7); add(l, controls, 8);
            if (!record.ptz.isEmpty() && !record.token.isEmpty()) {
                ptzStatus = text("PTZ: tap for a short movement", 12, MUTED, false); add(l, ptzStatus, 6);
                LinearLayout row = horizontal(); weighted(row, button("\u2190", false, () -> ptz(-0.35f, 0)), 0); weighted(row, button("\u2191", false, () -> ptz(0, 0.35f)), 5); weighted(row, button("Stop", false, () -> ptz(0, 0)), 5); weighted(row, button("\u2193", false, () -> ptz(0, -0.35f)), 5); weighted(row, button("\u2192", false, () -> ptz(0.35f, 0)), 5); add(l, row, 4);
            }
            add(l, button("H.264/H.265 compatibility mode", false, () -> { preferCompat = true; startPlayer(); }), 8);
            add(l, button("Standard player", false, () -> { preferCompat = false; startPlayer(); }), 4);
            add(l, button("Diagnose stream", false, this::diagnoseStream), 8);
            add(l, button("Edit / save camera", false, () -> { full = false; showEdit(liveCamera); }), 8);
        }
        startPlayer();
    }
    private void startPlayer() {
        releasePlayer(); if (liveCamera == null || playerView == null || !screen.equals("live")) return;
        lastPlaybackDiagnostic = ""; lastSdpDiagnostic = "";
        if (preferCompat) { startCompat(); return; }
        playerView.setVisibility(View.VISIBLE);
        if (compatView != null) compatView.setVisibility(View.GONE);
        try {
            URI playback = Protocol.playbackUri(Protocol.withCredentials(liveCamera.rtsp, liveCamera.user, liveCamera.password));
            boolean secure = playback.getScheme().equalsIgnoreCase("rtsps");
            String stream = playback.toASCIIString();
            String tlsEndpoint = Protocol.tlsEndpoint(stream);
            String pin = tlsEndpoint.equals(liveCamera.tlsPinEndpoint) ? liveCamera.tlsPin : "";
            CameraTlsSocketFactory cameraTls = secure ? new CameraTlsSocketFactory(playback, pin) : null;
            if (liveStatus != null) liveStatus.setText(secure ? "Connecting via encrypted RTSPS (TLS)..." : "Connecting via RTSP over TCP...");
            player = new ExoPlayer.Builder(this).build(); playerView.setPlayer(player); player.setVolume(muted ? 0f : 1f);
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (liveStatus == null) return;
                    if (state == Player.STATE_BUFFERING) liveStatus.setText("Connecting / buffering...");
                    else if (state == Player.STATE_READY) liveStatus.setText(secure ? "Stream ready \u2022 encrypted RTSPS" : "Stream ready \u2022 local RTSP");
                    else if (state == Player.STATE_ENDED) liveStatus.setText("Stream ended; reconnect if needed.");
                }
                @Override public void onPlayerError(PlaybackException error) {
                    lastPlaybackDiagnostic = error.getErrorCodeName() + "\n" + (cameraTls == null ? "" : "TLS verified: " + cameraTls.verifiedProtocol + "\n") + StreamDiagnostics.playbackError(error);
                    if (cameraTls != null && cameraTls.certificateRejected) {
                        if (liveStatus != null) liveStatus.setText("Camera TLS certificate rejected.");
                        if (pin.isEmpty() && !cameraTls.presentedFingerprint.isEmpty()) {
                            showCertificateApproval(tlsEndpoint, cameraTls.presentedFingerprint);
                        } else message("Camera certificate changed or failed verification. Check the camera identity before resetting its saved certificate.");
                        return;
                    }
                    if (secure && lastPlaybackDiagnostic.contains("missing SDP fmtp attribute")) {
                        preferCompat = true;
                        if (liveStatus != null) liveStatus.setText("Camera SDP lacks fmtp. Switching to H.264/H.265 compatibility mode...");
                        playerView.post(() -> { if (screen.equals("live") && preferCompat) startPlayer(); });
                        return;
                    }
                    String msg = "Playback failed (" + error.getErrorCodeName() + "). Check address, credentials, TLS port and H.264/H.265 stream support.";
                    if (secure) {
                        Throwable cause = error;
                        while (cause != null) {
                            if (cause instanceof javax.net.ssl.SSLException) { msg = "Secure connection failed (TLS handshake). Check camera TLS settings, certificate and port."; break; }
                            if (cause instanceof java.net.ConnectException) { msg = "Camera refused the RTSPS connection. Check the advertised TLS port."; break; }
                            if (cause instanceof java.net.SocketTimeoutException) { msg = "RTSPS connection timed out."; break; }
                            if (cause.getCause() == cause) break; cause = cause.getCause();
                        }
                    }
                    if (liveStatus != null) liveStatus.setText(msg + "\nTap Diagnose stream for details."); else message(msg);
                }
            });
            RtspMediaSource.Factory source = new RtspMediaSource.Factory().setForceUseRtpTcp(true);
            if (cameraTls != null) source.setSocketFactory(cameraTls);
            player.setMediaSource(source.createMediaSource(MediaItem.fromUri(stream))); player.prepare(); player.play();
        } catch (Exception e) { releasePlayer(); if (liveStatus != null) liveStatus.setText("Invalid or unsupported RTSP configuration."); else message("Invalid or unsupported RTSP configuration."); }
    }
    private void diagnoseStream() {
        if (liveCamera == null || !screen.equals("live")) return;
        if (busyGeneration == generation) return;
        CameraRecord snapshot = liveCamera.copy();
        String previous = lastPlaybackDiagnostic;
        String sdp = lastSdpDiagnostic;
        releasePlayer();
        runTask(liveStatus, "Checking TLS, RTSP and SDP...", () -> StreamDiagnostics.probe(snapshot), report -> {
            if (liveStatus != null) liveStatus.setText("Diagnostic complete. Reconnect to resume playback.");
            String details = (previous.isEmpty() ? "" : "Playback error:\n" + previous + "\n\n") + (sdp.isEmpty() ? "" : "Playback media description:\n" + sdp + "\n") + report;
            TextView view = text(details, 14, TEXT, false);
            view.setPadding(dp(16),dp(12),dp(16),dp(12)); view.setTextIsSelectable(true);
            ScrollView scroll = new ScrollView(this); scroll.addView(view);
            new AlertDialog.Builder(this).setTitle("Stream diagnostic").setView(scroll)
                .setNeutralButton("Copy report", (d,w) -> {
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Camera diagnostic",details));
                }).setPositiveButton("Close", null).show();
        });
    }
    private void showCertificateApproval(String endpoint, String fingerprint) {
        if (liveCamera == null || !screen.equals("live") || !endpoint.equals(Protocol.tlsEndpoint(liveCamera.rtsp))) return;
        String formatted = fingerprint.replaceAll("(.{2})(?!$)", "$1:").toUpperCase(Locale.ROOT);
        new AlertDialog.Builder(this).setTitle("Unverified camera certificate")
            .setMessage("This camera certificate is not trusted by Android or does not match its IP address. Verify its SHA-256 fingerprint using the camera's trusted documentation or a trusted direct connection before approving it.\n\nEndpoint: " + endpoint + "\n\nSHA-256:\n" + formatted + "\n\nApproving pins only this exact certificate to this camera; no other certificate will be accepted.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("I verified the fingerprint", (d,w) -> {
                if (liveCamera == null || !screen.equals("live") || !endpoint.equals(Protocol.tlsEndpoint(liveCamera.rtsp))) return;
                liveCamera.tlsPin = fingerprint; liveCamera.tlsPinEndpoint = endpoint;
                List<CameraRecord> next = new ArrayList<>(cameras);
                for (int i=0; i<next.size(); i++) {
                    CameraRecord saved = next.get(i);
                    if (saved.id.equals(liveCamera.id) && endpoint.equals(Protocol.tlsEndpoint(saved.rtsp))) {
                        CameraRecord copy = saved.copy(); copy.tlsPin = fingerprint; copy.tlsPinEndpoint = endpoint;
                        next.set(i,copy); persist(next); break;
                    }
                }
                startPlayer();
            }).show();
    }
    private void startCompat() {
        if (liveCamera == null || playerView == null) return;
        playerView.setVisibility(View.GONE);
        if (compatView == null) {
            compatView = new android.view.SurfaceView(this);
            android.view.ViewGroup parent = (android.view.ViewGroup)playerView.getParent();
            parent.addView(compatView,parent.indexOfChild(playerView),new LinearLayout.LayoutParams(-1,0,1));
            compatView.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(android.view.SurfaceHolder holder) { if (preferCompat && screen.equals("live")) launchCompat(holder.getSurface()); }
                @Override public void surfaceChanged(android.view.SurfaceHolder holder,int format,int w,int h) {}
                @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) { if (compat != null) { compat.close(); compat = null; } }
            });
        }
        compatView.setVisibility(View.VISIBLE);
        if (compatView.getHolder().getSurface().isValid()) launchCompat(compatView.getHolder().getSurface());
        if (liveStatus != null && compat == null) liveStatus.setText("Waiting for video surface...");
    }
    private void launchCompat(android.view.Surface surface) {
        if (compat != null || liveCamera == null || !surface.isValid()) return;
        final int page = generation;
        H264Compat.Listener callbacks = new H264Compat.Listener() {
            @Override public void status(String message) { runOnUiThread(() -> {
                if (generation != page || !preferCompat || compat == null) return;
                if (liveStatus != null) liveStatus.setText(message); else message(message);
                if (message.startsWith("Compatibility mode failed")) lastPlaybackDiagnostic = message;
            }); }
            @Override public void description(String report) { runOnUiThread(() -> {
                if (generation == page && preferCompat && compat != null) lastSdpDiagnostic = report;
            }); }
            @Override public void certificate(String endpoint,String fingerprint) { runOnUiThread(() -> {
                if (generation == page && preferCompat && compat != null) showCertificateApproval(endpoint,fingerprint);
            }); }
        };
        compat = new H264Compat(liveCamera,surface,callbacks);
        compat.start();
    }
    private void releasePlayer() { if (compat != null) { compat.close(); compat = null; } if (player != null) { if (playerView != null) playerView.setPlayer(null); player.release(); player = null; } }
    private void ptz(float x, float y) {
        CameraRecord r = liveCamera.copy(); runTask(ptzStatus, "Sending PTZ command...", () -> { Onvif.move(r, x, y); return true; }, ok -> ptzStatus.setText("PTZ command complete"));
    }
    private <T> void runTask(TextView status, String pending, Callable<T> task, java.util.function.Consumer<T> success) {
        if (busyGeneration == generation) { message("A camera operation is already running."); return; }
        int page = generation; busyGeneration = page; if (status != null) status.setText(pending);
        worker.submit(() -> {
            try {
                T result = task.call(); runOnUiThread(() -> { if (isFinishing() || isDestroyed() || page != generation) return; busyGeneration = -1; success.accept(result); });
            } catch (Exception error) {
                if (error instanceof StreamUri.Invalid) {
                    StreamUri.Invalid invalid = (StreamUri.Invalid) error;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || page != generation) return;
                        busyGeneration = -1;
                        if (status != null) status.setText(invalid.getMessage());
                        AlertDialog.Builder diagnostic = new AlertDialog.Builder(this)
                            .setTitle("Camera stream address")
                            .setMessage(invalid.getMessage() + "\n\nONVIF profiles were found, but the camera returned an unusable stream address.")
                            .setPositiveButton("OK", null);
                        if (!invalid.raw.isEmpty()) diagnostic.setNeutralButton("Inspect raw response", (dialog, which) -> {
                            TextView raw = text(invalid.raw, 14, TEXT, false);
                            raw.setTextIsSelectable(true); raw.setPadding(dp(20), dp(12), dp(20), dp(12));
                            new AlertDialog.Builder(this).setTitle("Private camera response (may contain credentials)")
                                .setView(raw).setPositiveButton("Close", null).show();
                        });
                        diagnostic.show();
                    });
                    return;
                }
                // Do not print camera URLs, QR contents or credentials in error messages.
                String reason = error instanceof java.net.SocketTimeoutException ? "Connection timed out. Check camera IP, Wi-Fi and ONVIF port." : error instanceof java.net.ConnectException ? "Camera refused the connection. Check its address and ONVIF service." : error instanceof java.net.UnknownHostException ? "Camera host could not be resolved." : error.getClass() == java.io.IOException.class || error.getClass() == IllegalArgumentException.class ? error.getMessage() : "Camera operation failed. Check compatibility, network and credentials.";
                final String safe = reason == null ? "Camera operation failed" : reason;
                runOnUiThread(() -> { if (isFinishing() || isDestroyed() || page != generation) return; busyGeneration = -1; if (status != null) status.setText(safe); message(safe); });
            }
        });
    }
    private void message(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
