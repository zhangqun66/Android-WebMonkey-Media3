package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Environment;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.fongmi.vodplus.module.ExternalResult;
import com.fongmi.vodplus.module.HostServices;
import com.fongmi.vodplus.module.ModuleSource;
import com.fongmi.vodplus.module.ModuleEntry;
import com.fongmi.vodplus.module.ModuleEnvironment;
import com.fongmi.vodplus.module.ModulePage;
import com.fongmi.vodplus.module.PageHost;
import com.fongmi.vodplus.module.PageWidgets;
import com.fongmi.vodplus.module.MediaCard;
import com.fongmi.vodplus.module.VpnControl;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;

/**
 * vpm-host-fix38: .vpm plugin host, compatible with FongMi vodplus modules.
 * A .vpm is a zip: manifest.json + classes.dex + assets + signer.pub +
 * signature.sig (RSA over manifest.json, manifest carries per-file SHA-256).
 * Plugins live in Download/lz/plugins (also scanned: Download root).
 * Tap a plugin to verify, extract and open its page in this activity.
 */
public class VpmPluginActivity extends Activity implements PageHost {

    private static final int REQ_LAUNCH = 7101;
    private static final int REQ_PERM = 7102;

    private LinearLayout listBox;
    private ModuleEntry entry;
    private ModulePage page;
    private Consumer<ExternalResult> launchCallback;
    private Consumer<java.util.Map<String, Boolean>> permCallback;
    private ModuleEnvironment environment;
    private File pluginDir;
    private File pendingDir;
    private ModuleEnvironment pendingEnvironment;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void log(String msg) {
        try { SpiderLog.log("vpm-host-fix38 " + msg); } catch (Throwable ignored) {}
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // vpm-host-fix38: gradient backdrop with a floating card window.
        android.widget.FrameLayout backdrop = new android.widget.FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#1B2A4A"), Color.parseColor("#3A1C5C"),
                        Color.parseColor("#0E3A3A")});
        backdrop.setBackground(bg);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#E61E1E24"));
        cardBg.setCornerRadius(dp(20));
        card.setBackground(cardBg);
        card.setPadding(dp(18), dp(16), dp(18), dp(12));
        android.widget.FrameLayout.LayoutParams cardLp =
                new android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT);
        cardLp.setMargins(dp(14), dp(36), dp(14), dp(36));
        backdrop.addView(card, cardLp);

        TextView title = new TextView(this);
        title.setText("插件");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        card.addView(title);

        TextView hint = new TextView(this);
        hint.setText(".vpm 放到 Download/lz/plugins/，点卡片打开，退出自动清数据");
        hint.setTextColor(Color.parseColor("#B0BEC5"));
        hint.setTextSize(12);
        hint.setPadding(0, dp(4), 0, dp(12));
        card.addView(hint);

        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        card.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(backdrop);
        render();
        // a=lz action=plugin：带 pluginKey 直接打开那个插件窗体，
        // 按 manifest id/name 或文件名匹配；没找到就停在选择窗。
        String pluginKey = getIntent() == null ? null
                : getIntent().getStringExtra("pluginKey");
        if (pluginKey != null && pluginKey.length() > 0) {
            File hit = findPlugin(pluginKey);
            log("lz-link plugin key=" + pluginKey + " hit="
                    + (hit == null ? "none" : hit.getName()));
            if (hit != null) openPlugin(hit);
            else Toast.makeText(this, "没找到插件 " + pluginKey,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private File findPlugin(String key) {
        String k = key.toLowerCase();
        for (File f : scanPlugins()) {
            if (f.getName().toLowerCase().contains(k)) return f;
            try {
                ZipFile zip = new ZipFile(f);
                try {
                    ZipEntry me = zip.getEntry("manifest.json");
                    if (me != null) {
                        JSONObject m = new JSONObject(new String(
                                readAll(zip.getInputStream(me)), "UTF-8"));
                        if (k.equals(m.optString("id", "").toLowerCase())
                                || k.equals(m.optString("name", "").toLowerCase())) {
                            return f;
                        }
                    }
                } finally {
                    zip.close();
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private List<File> scanPlugins() {
        List<File> out = new ArrayList<>();
        File dl = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        File[] dirs = new File[]{new File(dl, "lz/plugins"), dl};
        for (File dir : dirs) {
            try {
                File[] fs = dir.listFiles();
                if (fs == null) continue;
                for (File f : fs) {
                    if (f.isFile() && f.getName().toLowerCase().endsWith(".vpm")
                            && !out.contains(f)) {
                        out.add(f);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private void render() {
        listBox.removeAllViews();
        List<File> plugins = scanPlugins();
        if (plugins.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无插件");
            empty.setTextColor(Color.parseColor("#B0BEC5"));
            empty.setTextSize(15);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(4), dp(32), dp(4), dp(32));
            listBox.addView(empty);
            return;
        }
        for (final File f : plugins) {
            listBox.addView(pluginCard(f));
        }
    }

    private View pluginCard(final File f) {
        String name = f.getName();
        String desc = "";
        String version = "";
        android.graphics.Bitmap icon = null;
        try {
            ZipFile zip = new ZipFile(f);
            try {
                ZipEntry me = zip.getEntry("manifest.json");
                if (me != null) {
                    JSONObject m = new JSONObject(
                            new String(readAll(zip.getInputStream(me)), "UTF-8"));
                    name = m.optString("name", name);
                    desc = m.optString("description", "");
                    version = m.optString("version", "");
                    String iconPath = m.optString("icon", "");
                    ZipEntry ie = iconPath.length() > 0 ? zip.getEntry(iconPath) : null;
                    if (ie != null) {
                        byte[] bytes = readAll(zip.getInputStream(ie));
                        icon = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    }
                }
            } finally {
                zip.close();
            }
        } catch (Throwable ignored) {}

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable rowBg = new GradientDrawable();
        rowBg.setColor(Color.parseColor("#2A2A33"));
        rowBg.setCornerRadius(dp(14));
        row.setBackground(rowBg);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, 0, 0, dp(10));
        row.setLayoutParams(rowLp);

        ImageView iv = new ImageView(this);
        if (icon != null) {
            iv.setImageBitmap(icon);
        } else {
            GradientDrawable ph = new GradientDrawable();
            ph.setColor(Color.parseColor("#455A64"));
            ph.setCornerRadius(dp(10));
            iv.setBackground(ph);
        }
        row.addView(iv, new LinearLayout.LayoutParams(dp(48), dp(48)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView nameView = new TextView(this);
        nameView.setText(version.length() > 0 ? name + "  v" + version : name);
        nameView.setTextColor(Color.WHITE);
        nameView.setTextSize(16);
        nameView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        texts.addView(nameView);
        if (desc.length() > 0) {
            TextView descView = new TextView(this);
            descView.setText(desc);
            descView.setTextColor(Color.parseColor("#B0BEC5"));
            descView.setTextSize(12);
            descView.setMaxLines(2);
            texts.addView(descView);
        }
        TextView fileView = new TextView(this);
        fileView.setText(f.getName());
        fileView.setTextColor(Color.parseColor("#78909C"));
        fileView.setTextSize(11);
        texts.addView(fileView);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openPlugin(f);
            }
        });
        return row;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private void openPlugin(final File vpm) {
        Toast.makeText(this, "加载插件…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final ModuleEntry loaded = loadPlugin(vpm);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            showPlugin(loaded);
                        }
                    });
                } catch (final Throwable e) {
                    log("load fail " + vpm.getName() + " " + e);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(VpmPluginActivity.this,
                                    "插件加载失败: " + e.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }).start();
    }

    private ModuleEntry loadPlugin(File vpm) throws Exception {
        ZipFile zip = new ZipFile(vpm);
        try {
            ZipEntry manifestEntry = zip.getEntry("manifest.json");
            if (manifestEntry == null) throw new Exception("no manifest.json");
            byte[] manifestBytes = readAll(zip.getInputStream(manifestEntry));
            JSONObject manifest = new JSONObject(new String(manifestBytes, "UTF-8"));
            String id = manifest.optString("id", vpm.getName());
            String entryClass = manifest.optString("entry", "");
            if (entryClass.length() == 0) throw new Exception("no entry in manifest");

            // Verify per-file hashes from the manifest.
            JSONObject files = manifest.optJSONObject("files");
            if (files != null) {
                Iterator<String> keys = files.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    ZipEntry ze = zip.getEntry(name);
                    if (ze == null) throw new Exception("missing " + name);
                    String actual = sha256Hex(readAll(zip.getInputStream(ze)));
                    if (!actual.equalsIgnoreCase(files.optString(name))) {
                        throw new Exception("hash mismatch " + name);
                    }
                }
            }

            // Verify RSA signature over manifest.json when present.
            ZipEntry sigEntry = zip.getEntry("signature.sig");
            ZipEntry pubEntry = zip.getEntry("signer.pub");
            if (sigEntry != null && pubEntry != null) {
                byte[] sig = Base64.decode(
                        new String(readAll(zip.getInputStream(sigEntry)), "UTF-8").trim(),
                        Base64.DEFAULT);
                byte[] pub = Base64.decode(
                        new String(readAll(zip.getInputStream(pubEntry)), "UTF-8").trim(),
                        Base64.DEFAULT);
                PublicKey key = KeyFactory.getInstance("RSA")
                        .generatePublic(new X509EncodedKeySpec(pub));
                Signature verifier = Signature.getInstance("SHA256withRSA");
                verifier.initVerify(key);
                verifier.update(manifestBytes);
                if (!verifier.verify(sig)) throw new Exception("signature invalid");
                log("signature ok " + id);
            }

            // Extract to private storage.
            File dir = new File(getFilesDir(), "vpm/" + id.replaceAll("[^A-Za-z0-9_.-]", "_"));
            pendingDir = dir;
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                if (ze.isDirectory()) continue;
                File out = new File(dir, ze.getName());
                String canonicalDir = dir.getCanonicalPath();
                if (!out.getCanonicalPath().startsWith(canonicalDir)) continue;
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                if (out.exists()) out.setWritable(true);
                FileOutputStream fos = new FileOutputStream(out);
                fos.write(readAll(zip.getInputStream(ze)));
                fos.close();
            }
            File dex = new File(dir, "classes.dex");
            if (!dex.exists()) throw new Exception("no classes.dex");
            StringBuilder dexPath = new StringBuilder();
            File[] dexFiles = dir.listFiles();
            if (dexFiles != null) {
                java.util.Arrays.sort(dexFiles);
                for (File df : dexFiles) {
                    if (df.getName().matches("classes\\d*\\.dex")) {
                        df.setReadOnly();
                        if (dexPath.length() > 0) dexPath.append(File.pathSeparator);
                        dexPath.append(df.getAbsolutePath());
                    }
                }
            }
            if (dexPath.length() == 0) dexPath.append(dex.getAbsolutePath());
            File optDir = new File(dir, "opt");
            optDir.mkdirs();
            File nativeDirEarly = new File(dir, "native");
            nativeDirEarly.mkdirs();
            File libDir = new File(dir, "lib");
            java.util.ArrayDeque<File> stack = new java.util.ArrayDeque<File>();
            if (libDir.exists()) stack.push(libDir);
            while (!stack.isEmpty()) {
                File cur = stack.pop();
                File[] kids = cur.listFiles();
                if (kids == null) continue;
                for (File kid : kids) {
                    if (kid.isDirectory()) {
                        stack.push(kid);
                    } else if (kid.getName().endsWith(".so")) {
                        File dst = new File(nativeDirEarly, kid.getName());
                        if (dst.exists()) dst.setWritable(true);
                        java.io.FileInputStream in = new java.io.FileInputStream(kid);
                        FileOutputStream out = new FileOutputStream(dst);
                        out.write(readAll(in));
                        in.close();
                        out.close();
                        dst.setExecutable(true, false);
                        log("native lib " + dst.getName() + " bytes=" + dst.length());
                    }
                }
            }
            DexClassLoader loader = new DexClassLoader(
                    dexPath.toString(), optDir.getAbsolutePath(),
                    nativeDirEarly.getAbsolutePath(), getClassLoader());
            Class<?> cls = loader.loadClass(entryClass);
            Object obj = cls.getDeclaredConstructor().newInstance();
            if (!(obj instanceof ModuleEntry)) {
                throw new Exception("entry does not implement ModuleEntry");
            }
            final File archiveFile = vpm;
            final File nativeDir = new File(dir, "native");
            nativeDir.mkdirs();
            final File assetsDir = new File(dir, "assets");
            final File dataDir = new File(dir, "data");
            dataDir.mkdirs();
            final String moduleId = id;
            ModuleEntry moduleEntry = (ModuleEntry) obj;
            pendingEnvironment = new ModuleEnvironment() {
                @Override public Context context() {
                    return VpmPluginActivity.this;
                }
                @Override public File assetsDirectory() {
                    return assetsDir;
                }
                @Override public File dataDirectory() {
                    return dataDir;
                }
                @Override public String moduleId() {
                    return moduleId;
                }
                @Override public String abi() {
                    String[] abis = android.os.Build.SUPPORTED_ABIS;
                    return abis != null && abis.length > 0 ? abis[0] : "arm64-v8a";
                }
                @Override public File nativeDirectory() {
                    return nativeDir;
                }
                @Override public File archive() {
                    return archiveFile;
                }
                @Override public HostServices host() {
                    return new HostServices() {
                        @Override public void log(String mid, String message) {
                            VpmPluginActivity.this.log("module " + mid + " " + message);
                        }
                        @Override public String request(String method, String url,
                                java.util.Map<String, String> headers, String body) throws Exception {
                            java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                                    new java.net.URL(url).openConnection();
                            conn.setConnectTimeout(15000);
                            conn.setReadTimeout(15000);
                            if (method != null && method.length() > 0) conn.setRequestMethod(method);
                            if (headers != null) for (java.util.Map.Entry<String, String> e : headers.entrySet())
                                conn.setRequestProperty(e.getKey(), e.getValue());
                            if (body != null && body.length() > 0) {
                                conn.setDoOutput(true);
                                java.io.OutputStream os = conn.getOutputStream();
                                os.write(body.getBytes("UTF-8")); os.close();
                            }
                            java.io.InputStream in = conn.getResponseCode() >= 400
                                    ? conn.getErrorStream() : conn.getInputStream();
                            return in == null ? "" : new String(readAll(in), "UTF-8");
                        }
                        @Override public void registerSource(ModuleSource source) {
                            VpmPluginActivity.this.log("registerSource " + (source == null ? "" : source.instanceId));
                            VpmEngineRegistry.registerSource(source);
                        }
                        @Override public void removeSource(String mid, String instanceId) {
                            VpmPluginActivity.this.log("removeSource " + instanceId);
                            VpmEngineRegistry.removeSource(mid, instanceId);
                        }
                    };
                }
            };
            moduleEntry.attach(pendingEnvironment);
            log("vpm-sdk12 attach " + id);
            // 官方生命周期顺序：首次 attach -> onInstall -> onEnable -> onHostReady；
            // 之后冷启动 attach -> onHostReady。安装标记按模块 id 存。
            try {
                android.content.SharedPreferences lp =
                        getSharedPreferences("vpm_lifecycle", MODE_PRIVATE);
                if (!lp.getBoolean("installed_" + id, false)) {
                    moduleEntry.onInstall();
                    lp.edit().putBoolean("installed_" + id, true).apply();
                    log("vpm-sdk12 onInstall " + id);
                    moduleEntry.onEnable();
                    log("vpm-sdk12 onEnable " + id);
                }
                moduleEntry.onHostReady();
                log("vpm-sdk12 onHostReady " + id);
            } catch (Throwable e) { log("vpm-sdk12 lifecycle fail " + id + " " + e); }
            try { VpmEngineRegistry.register(moduleEntry.engine()); } catch (Throwable ignored) {}
            log("loaded " + id + " entry=" + entryClass);
            return moduleEntry;
        } finally {
            try { zip.close(); } catch (Throwable ignored) {}
        }
    }


    // 插件页底部安全区：插件自己的底栏不能沉到系统导航栏下面。
    // 容器吃掉底部 inset 做 padding，插件视图整体上移。
    private View wrapPluginView(View view) {
        android.widget.FrameLayout container = new android.widget.FrameLayout(this);
        container.addView(view, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        container.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public android.view.WindowInsets onApplyWindowInsets(
                    View v, android.view.WindowInsets insets) {
                v.setPadding(0, 0, 0, insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        container.requestApplyInsets();
        return container;
    }

    private void showPlugin(ModuleEntry loaded) {
        try {
            closePlugin();
            entry = loaded;
            pluginDir = pendingDir;
            environment = pendingEnvironment;
            String route = "home";
            try {
                if (entry.tabs() != null && !entry.tabs().isEmpty()
                        && entry.tabs().get(0).route != null) {
                    route = entry.tabs().get(0).route;
                }
            } catch (Throwable ignored) {}
            try {
                android.media.AudioManager am = (android.media.AudioManager)
                        getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    am.dispatchMediaKeyEvent(new android.view.KeyEvent(
                            android.view.KeyEvent.ACTION_DOWN,
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE));
                    am.dispatchMediaKeyEvent(new android.view.KeyEvent(
                            android.view.KeyEvent.ACTION_UP,
                            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE));
                }
            } catch (Throwable ignored) {}
            com.fongmi.android.tv.player.PlayerManager.getInstance().getPlayer(this);
            try { stopService(new Intent(this,
                    com.github.warren_bank.webmonkey.BrowserKeepAliveService.class)); } catch (Throwable ignored) {}
            page = entry.pages().create(route, "");
            View view = page.createView(this, new android.os.Bundle());
            if (view == null) throw new Exception("plugin returned no view");
            setContentView(wrapPluginView(view));
            fixPluginWebViews(view);
            final View pluginView = view;
            view.postDelayed(new Runnable() {
                @Override public void run() { fixPluginWebViews(pluginView); }
            }, 3000);
            view.postDelayed(new Runnable() {
                @Override public void run() { fixPluginWebViews(pluginView); }
            }, 8000);
            view.postDelayed(new Runnable() {
                @Override public void run() { stopStuckWebViews(pluginView); }
            }, 3000);
            try { page.onVisible(); } catch (Throwable ignored) {}
            log("page shown route=" + route);
        } catch (Throwable e) {
            log("show fail " + e);
            Toast.makeText(this, "插件打开失败: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void fixPluginWebViews(View root) {
        try {
            if (root instanceof android.webkit.WebView) {
                android.webkit.WebView wv = (android.webkit.WebView) root;
                android.webkit.WebSettings ws = wv.getSettings();
                ws.setJavaScriptEnabled(true);
                ws.setDomStorageEnabled(true);
                ws.setMixedContentMode(
                        android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                ws.setAllowFileAccess(true);
                ws.setAllowContentAccess(true);
                ws.setMediaPlaybackRequiresUserGesture(false);
                log("webview settings fixed url=" + wv.getUrl() + " progress=" + wv.getProgress());
                wv.setWebChromeClient(new android.webkit.WebChromeClient() {
                    @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                        log("webview console " + m.messageLevel() + " " + m.message()
                                + " @" + m.sourceId() + ":" + m.lineNumber());
                        return true;
                    }
                });
            }
            if (root instanceof android.view.ViewGroup) {
                android.view.ViewGroup group = (android.view.ViewGroup) root;
                for (int i = 0; i < group.getChildCount(); i++) {
                    fixPluginWebViews(group.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {}
    }

    private void stopStuckWebViews(View root) {
        try {
            if (root instanceof android.webkit.WebView) {
                android.webkit.WebView wv = (android.webkit.WebView) root;
                if (wv.getUrl() != null && wv.getUrl().contains("127.0.0.1")) {
                    startOwnBackend();
                    log("own backend, open in browser " + wv.getUrl());
                    Intent in = new Intent(Intent.ACTION_VIEW,
                            android.net.Uri.parse(wv.getUrl()));
                    in.setClassName(getPackageName(),
                            "com.github.warren_bank.webmonkey.BrowserActivity");
                    startActivity(in);
                }
            }
            if (root instanceof android.view.ViewGroup) {
                android.view.ViewGroup group = (android.view.ViewGroup) root;
                for (int i = 0; i < group.getChildCount(); i++) {
                    stopStuckWebViews(group.getChildAt(i));
                }
            }
        } catch (Throwable ignored) {}
    }

    private void startOwnBackend() {
        try {
            if (pluginDir == null) return;
            File nativeDir = new File(pluginDir, "native");
            File[] libs = nativeDir.listFiles();
            if (libs == null) return;
            for (File lib : libs) {
                if (!lib.getName().endsWith(".so")) continue;
                lib.setExecutable(true, false);
                new ProcessBuilder("/system/bin/linker64", lib.getAbsolutePath())
                        .directory(pluginDir).redirectErrorStream(true).start();
                log("own backend started " + lib.getName());
            }
        } catch (Throwable e) { log("own backend fail " + e); }
    }

    private void closePlugin() {
        boolean hadPlugin = page != null || entry != null;
        if (page != null) {
            try { page.onHidden(); } catch (Throwable ignored) {}
            try { page.destroy(); } catch (Throwable ignored) {}
            page = null;
        }
        boolean keepEngine = false;
        if (entry != null) {
            try { keepEngine = entry.engine() != null; } catch (Throwable ignored) {}
            try { if (!keepEngine) { entry.onDisable(); entry.close(); } } catch (Throwable ignored) {}
            entry = null;
        }
        if (hadPlugin) environment = null;
        if (hadPlugin && pluginDir != null && !keepEngine) {
            // vpm-host-fix38: exiting a plugin clears all its extracted
            // files and data; the .vpm package itself stays.
            deleteTree(pluginDir);
            log("plugin data cleared " + pluginDir.getName());
            pluginDir = null;
        } else if (keepEngine) {
            log("vpm-sdk12 engine resident, data kept");
            pluginDir = null;
        }
    }

    private static void deleteTree(File f) {
        try {
            if (f.isDirectory()) {
                File[] children = f.listFiles();
                if (children != null) {
                    for (File c : children) deleteTree(c);
                }
            }
            f.setWritable(true);
            f.delete();
        } catch (Throwable ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (page != null) {
            boolean handled = false;
            try { handled = page.onBack(); } catch (Throwable ignored) {}
            if (handled) return;
            closePlugin();
            recreate();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (page != null) {
            try { page.onVisible(); } catch (Throwable ignored) {}
        }
    }

    @Override
    protected void onPause() {
        if (page != null) {
            try { page.onHidden(); } catch (Throwable ignored) {}
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        closePlugin();
        super.onDestroy();
    }

    // PageHost

    @Override
    public Context context() {
        return this;
    }

    @Override
    public ModuleEnvironment environment() {
        return environment;
    }

    @Override
    public void back() {
        onBackPressed();
    }

    @Override
    public void image(final String url, final ImageView view) {
        if (url == null || view == null) return;
        view.setTag(url);
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    byte[] bytes;
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        java.net.HttpURLConnection conn =
                                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                        conn.setConnectTimeout(10000);
                        conn.setReadTimeout(10000);
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
                        bytes = readAll(conn.getInputStream());
                    } else {
                        bytes = readAll(new FileInputStream(new File(url)));
                    }
                    final android.graphics.Bitmap bmp =
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bmp == null) return;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (url.equals(view.getTag())) view.setImageBitmap(bmp);
                        }
                    });
                } catch (Throwable ignored) {}
            }
        }).start();
    }

    @Override
    public <T> void request(final java.util.concurrent.Callable<T> task,
                            final java.util.function.Consumer<T> onSuccess,
                            final java.util.function.Consumer<Throwable> onError) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final T result = task.call();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (onSuccess != null) onSuccess.accept(result);
                        }
                    });
                } catch (final Throwable e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (onError != null) onError.accept(e);
                        }
                    });
                }
            }
        }).start();
    }

    @Override
    public void openDetail(String siteKey, String vodId, String name, String pic) {
        log("openDetail " + siteKey + " " + vodId + " " + name);
        Toast.makeText(this, name == null ? "详情" : name, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void message(String message) {
        if (message != null && message.length() > 0) {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void launch(Intent intent, Consumer<ExternalResult> callback) {
        launchCallback = callback;
        try {
            startActivityForResult(intent, REQ_LAUNCH);
        } catch (Throwable e) {
            if (callback != null) callback.accept(new ExternalResult(RESULT_CANCELED, null));
        }
    }

    @Override
    public void permissions(String[] permissions, Consumer<java.util.Map<String, Boolean>> callback) {
        permCallback = callback;
        try {
            requestPermissions(permissions, REQ_PERM);
        } catch (Throwable e) {
            if (callback != null) {
                callback.accept(new java.util.HashMap<String, Boolean>());
            }
        }
    }


    @Override public String instanceId() {
        return environment == null ? "" : environment.moduleId();
    }
    @Override public void openPage(String route, String title) { openModulePage(route); }
    @Override public void openSheet(String route, String instanceId) { openModulePage(route); }
    private void openModulePage(String route) {
        try {
            if (entry == null || entry.pages() == null) return;
            if (page != null) { try { page.onHidden(); } catch (Throwable ignored) {}
                try { page.destroy(); } catch (Throwable ignored) {} }
            page = entry.pages().create(route, "");
            View view = page.createView(this, new android.os.Bundle());
            if (view != null) { setContentView(wrapPluginView(view)); fixPluginWebViews(view); }
            try { page.onVisible(); } catch (Throwable ignored) {}
        } catch (Throwable e) { log("openPage fail " + route + " " + e); }
    }
    @Override public void play(String url, String title) {
        log("play " + title + " " + url);
        try {
            Intent in = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
            in.setClassName(getPackageName(),
                    "com.github.warren_bank.webmonkey.BrowserActivity");
            startActivity(in);
        } catch (Throwable e) { message(title == null ? "播放" : title); }
    }
    @Override public void style(View view) {}
    @Override public PageWidgets widgets() {
        return new PageWidgets() {
            public TextView text(String value, Text style) {
                TextView tv = new TextView(VpmPluginActivity.this);
                tv.setText(value); tv.setTextColor(Color.WHITE);
                tv.setTextSize(style == Text.TITLE ? 20 : style == Text.HEADING ? 17
                        : style == Text.CAPTION ? 11 : 14);
                return tv;
            }
            public TextView chip(String value, final Runnable click) {
                TextView tv = text(value, Text.BODY);
                tv.setPadding(dp(12), dp(6), dp(12), dp(6));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor("#2A2A33")); bg.setCornerRadius(dp(16));
                tv.setBackground(bg);
                if (click != null) tv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { click.run(); } });
                return tv;
            }
            public ImageView icon(Icon icon, String description, final Runnable click) {
                ImageView iv = new ImageView(VpmPluginActivity.this);
                iv.setContentDescription(description);
                if (click != null) iv.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { click.run(); } });
                return iv;
            }
            public android.widget.EditText search(String hint) {
                android.widget.EditText et = new android.widget.EditText(VpmPluginActivity.this);
                et.setHint(hint); et.setSingleLine(true);
                return et;
            }
            public void surface(View view) {}
            public android.graphics.drawable.Drawable vector(String path, int sizeDp) { return null; }
            public View categories(java.util.List<String> labels, int current,
                    final java.util.function.IntConsumer selected) {
                LinearLayout row = new LinearLayout(VpmPluginActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int i = 0; i < labels.size(); i++) {
                    final int idx = i;
                    TextView chip = chip(labels.get(i), new Runnable() {
                        @Override public void run() { if (selected != null) selected.accept(idx); } });
                    row.addView(chip);
                }
                return row;
            }
            public void mediaSurface(View view) {}
            public void floatingAction(TextView action) {}
            public MediaCard mediaCard(int widthDp, int imageHeightDp) {
                final LinearLayout box = new LinearLayout(VpmPluginActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                final ImageView iv = new ImageView(VpmPluginActivity.this);
                box.addView(iv, new LinearLayout.LayoutParams(dp(widthDp), dp(imageHeightDp)));
                final TextView tv = text("", Text.BODY); box.addView(tv);
                return new MediaCard() {
                    public View view() { return box; }
                    public void bind(String id, String title, String poster, int progress,
                            final Runnable click) {
                        tv.setText(title);
                        if (poster != null) image(poster, iv);
                        box.setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) { if (click != null) click.run(); } });
                    }
                    public void recycle() {}
                };
            }
        };
    }
    @Override public VpnControl vpn() {
        return new VpnControl() {
            public void start(Bundle options, Consumer<Boolean> accepted) {
                if (accepted != null) accepted.accept(false);
            }
            public void stop() {}
            public boolean isRunning() { return false; }
        };
    }
    @Override public void dialog(String title, View content, String confirm,
            final Runnable onConfirm) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this)
                .setTitle(title).setView(content);
        if (onConfirm != null) b.setPositiveButton(confirm == null ? "确定" : confirm,
                new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        onConfirm.run(); } });
        b.setNegativeButton("关闭", null).show();
    }
    @Override public void choose(String title, String[] items,
            final java.util.function.IntConsumer selected) {
        new android.app.AlertDialog.Builder(this).setTitle(title)
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) {
                        if (selected != null) selected.accept(w); } })
                .setNegativeButton("取消", null).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LAUNCH && launchCallback != null) {
            Consumer<ExternalResult> cb = launchCallback;
            launchCallback = null;
            cb.accept(new ExternalResult(resultCode, data));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM && permCallback != null) {
            java.util.Map<String, Boolean> out = new java.util.HashMap<String, Boolean>();
            for (int i = 0; i < permissions.length; i++) {
                out.put(permissions[i], i < grantResults.length
                        && grantResults[i] == PackageManager.PERMISSION_GRANTED);
            }
            Consumer<java.util.Map<String, Boolean>> cb = permCallback;
            permCallback = null;
            cb.accept(out);
        }
    }
}
