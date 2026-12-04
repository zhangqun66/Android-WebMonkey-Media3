package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public class TermuxServiceDashboard {

    // 仅用于后台 nohup 防暴毙的环境变量
    private static final String TERMUX_ENV = "export HOME=/data/data/com.termux/files/home; export PATH=/data/data/com.termux/files/usr/bin:$PATH; export LD_LIBRARY_PATH=/data/data/com.termux/files/usr/lib:$LD_LIBRARY_PATH; ";

    private static final String TTYD_WEB_URL = "http://127.0.0.1:7681";
    private static final String TTYD_WS_URL = "ws://127.0.0.1:7681/ws";
    
    // 全量统一托管配置文件路径
    private static final String JSON_PATH = "/storage/emulated/0/lz/services.json";

    private static final Object JSON_LOCK = new Object();
    private static final OkHttpClient okHttpClient = new OkHttpClient();
    private static final Handler serviceHandler = new Handler(Looper.getMainLooper());
    private static boolean sAutoStarted = false;

    // 回调保存监听器
    private interface OnPresetSaveListener {
        void onSave(String title, String cmd);
    }

    // 预设命令模型
    public static class CommandPreset {
        public String title;
        public String cmd;

        public CommandPreset(String title, String cmd) {
            this.title = title;
            this.cmd = cmd;
        }
    }

    public static class ServiceItem {
        public String id;
        public String title;
        public String icon;
        public String killKeyword;
        public String defaultPort;
        public String defaultCmd;
        public String logFile;
        public String webUrl;
        public boolean autostart;
        public boolean isDaemon;
        public List<CommandPreset> presets = new ArrayList<>();

        public EditText cmdInput;
        public String detectedPort = "";
        public Runnable checkStatusRunnable;
        public Button startBtnRef;

        public ServiceItem(String id, String title, String icon, String killKeyword, String defaultPort, String defaultCmd, String logFile, String webUrl, boolean autostart, boolean isDaemon) {
            this.id = id;
            this.title = title;
            this.icon = icon;
            this.killKeyword = killKeyword;
            this.defaultPort = defaultPort;
            this.defaultCmd = defaultCmd;
            this.webUrl = webUrl;
            this.autostart = autostart;
            this.isDaemon = isDaemon;
            // 优先使用配置文件中的 log_file；若无则以 id 命名，彻底脱钩避免受 killKeyword 影响
            if (logFile != null && !logFile.trim().isEmpty()) {
                this.logFile = logFile.trim();
            } else {
                this.logFile = "/storage/emulated/0/lz/logs/" + id + ".log";
            }
        }
    }

    public static View buildDashboardView(Activity activity) {
        ScrollView scrollView = new ScrollView(activity);
        scrollView.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scrollView.setVerticalScrollBarEnabled(false);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, dp(activity, 4), 0, dp(activity, 20));
        scrollView.addView(root);

        TextView tipTv = new TextView(activity);
        tipTv.setText("⚡ 智能守护控制台：配置完全以 services.json 为准，支持热加载与独立预设。");
        tipTv.setTextColor(Color.argb(200, 180, 210, 255));
        tipTv.setTextSize(12);
        tipTv.setPadding(dp(activity, 4), 0, 0, dp(activity, 8));
        root.addView(tipTv);

        List<ServiceItem> items = loadOrGenerateServicesJson(activity);

        for (ServiceItem item : items) {
            root.addView(createCard(activity, item));
        }

        // 队列式模拟点击自启动
        runAutoStartClickQueue(activity, items);

        // 动态全量一键强杀（彻底重构升级）
        Button killAllBtn = new Button(activity);
        killAllBtn.setText("🛑 紧急一键强杀全部后台服务与二进制进程");
        killAllBtn.setTextColor(Color.WHITE);
        killAllBtn.setTextSize(12);
        killAllBtn.setTypeface(null, Typeface.BOLD);
        killAllBtn.setBackground(makeRoundBg(dp(activity, 8), Color.argb(200, 211, 47, 47), 0, 0));
        killAllBtn.setPadding(0, dp(activity, 10), 0, dp(activity, 10));
        LinearLayout.LayoutParams killAllLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        killAllLp.topMargin = dp(activity, 12);
        root.addView(killAllBtn, killAllLp);

        killAllBtn.setOnClickListener(v -> {
            StringBuilder killShell = new StringBuilder();

            // 1. 优先使用 fuser 瞬间释放并击杀所有占用端口的进程（最有效最安全）
            for (ServiceItem it : items) {
                String p = !it.detectedPort.isEmpty() ? it.detectedPort : it.defaultPort;
                if (p != null && !p.trim().isEmpty()) {
                    killShell.append("fuser -k -9 ").append(p.trim()).append("/tcp 2>/dev/null; ");
                }
            }

            // 2. 批量使用 pkill 与 killall 精准清理（带 -- 终止符防止符号参数报错）
            for (ServiceItem it : items) {
                String kw = it.killKeyword.replace("./", "").trim();
                if (!kw.isEmpty()) {
                    killShell.append("pkill -9 -f -- '").append(kw).append("' 2>/dev/null; ");
                    killShell.append("killall -9 -- '").append(kw).append("' 2>/dev/null; ");
                }
            }

            // 3. 终极兜底绝杀：直接扫荡所有残留后台解释器与常见二进制
            killShell.append("killall -9 node php python python3 mihomo alist juku 2>/dev/null; ");

            executeRawCommand(activity, killShell.toString(), () -> {
                Toast.makeText(activity, "🛑 正在彻底清场全部后台服务...", Toast.LENGTH_SHORT).show();
                // 两次延迟检测，确保所有服务徽章准时变红变已停止
                serviceHandler.postDelayed(() -> {
                    for (ServiceItem it : items) {
                        if (it.checkStatusRunnable != null) it.checkStatusRunnable.run();
                    }
                }, 1000);
                serviceHandler.postDelayed(() -> {
                    for (ServiceItem it : items) {
                        if (it.checkStatusRunnable != null) it.checkStatusRunnable.run();
                    }
                }, 2500);
            });
        });

        return scrollView;
    }

    private static LinearLayout createCard(Activity activity, ServiceItem item) {
        boolean isService = item.isDaemon;
        final String[] lastSaved = new String[]{item.defaultCmd};

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRoundBg(dp(activity, 12), Color.argb(70, 25, 45, 85), dp(activity, 1), Color.argb(120, 80, 140, 220)));
        card.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(activity, 10);
        card.setLayoutParams(cardLp);

        // 标题行
        LinearLayout titleRow = new LinearLayout(activity);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(activity);
        title.setText(item.icon + " " + item.title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(13);
        title.setTypeface(null, Typeface.BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView statusBadge = new TextView(activity);
        statusBadge.setTextSize(11);
        statusBadge.setPadding(dp(activity, 8), dp(activity, 3), dp(activity, 8), dp(activity, 3));

        if (isService) {
            statusBadge.setText("○ 自动探测中...");
            statusBadge.setTextColor(Color.argb(180, 180, 200, 240));
            statusBadge.setBackground(makeRoundBg(dp(activity, 6), Color.argb(60, 255, 255, 255), 0, 0));
        } else {
            statusBadge.setText("⚡ 交互程序 / 脚本");
            statusBadge.setTextColor(Color.parseColor("#FFD54F"));
            statusBadge.setBackground(makeRoundBg(dp(activity, 6), Color.argb(80, 100, 80, 20), 0, 0));
        }
        titleRow.addView(statusBadge);
        card.addView(titleRow);

        // 命令输入栏
        TextView cmdLabel = new TextView(activity);
        cmdLabel.setText(isService ? "后台常驻命令 (手机目录二进制自动提权运行):" : "运行命令 / 脚本 (点交互运行可使用本任务专有命令清单):");
        cmdLabel.setTextColor(Color.argb(180, 150, 190, 240));
        cmdLabel.setTextSize(11);
        cmdLabel.setPadding(0, dp(activity, 6), 0, dp(activity, 2));
        card.addView(cmdLabel);

        item.cmdInput = new EditText(activity);
        item.cmdInput.setText(item.defaultCmd);
        item.cmdInput.setTextColor(Color.WHITE);
        item.cmdInput.setTextSize(11);
        item.cmdInput.setTypeface(Typeface.MONOSPACE);
        item.cmdInput.setBackground(makeRoundBg(dp(activity, 6), Color.argb(120, 15, 25, 45), dp(activity, 1), Color.argb(100, 70, 110, 180)));
        item.cmdInput.setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6));
        card.addView(item.cmdInput);

        // 按钮栏
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 32));
        btnRowLp.topMargin = dp(activity, 8);
        btnRow.setLayoutParams(btnRowLp);

        Button saveBtn = createActionBtn(activity, "💾 保存", "#1E293B", "#64748B");
        saveBtn.setEnabled(false);

        Runnable checkDirtyState = () -> {
            String curCmd = item.cmdInput.getText().toString().trim();
            boolean isModified = !curCmd.equals(lastSaved[0]);
            if (isModified) {
                saveBtn.setEnabled(true);
                saveBtn.setTextColor(Color.WHITE);
                saveBtn.setBackground(makeRoundBg(dp(activity, 6), Color.parseColor("#F59E0B"), 0, 0));
            } else {
                saveBtn.setEnabled(false);
                saveBtn.setTextColor(Color.parseColor("#64748B"));
                saveBtn.setBackground(makeRoundBg(dp(activity, 6), Color.parseColor("#1E293B"), 0, 0));
            }
        };

        if (isService) {
            Button startBtn = createActionBtn(activity, "▶ 启动", "#1E88E5", "#FFFFFF");
            Button stopBtn = createActionBtn(activity, "■ 停止", "#D32F2F", "#FFFFFF");
            Button logBtn = createActionBtn(activity, "📄 日志", "#2E7D32", "#FFFFFF");
            Button checkBtn = createActionBtn(activity, "↻ 测活", "#37474F", "#80D8FF");

            item.startBtnRef = startBtn;

            btnRow.addView(startBtn);
            btnRow.addView(stopBtn);
            btnRow.addView(saveBtn);
            btnRow.addView(logBtn);
            btnRow.addView(checkBtn);

            if (item.webUrl != null && !item.webUrl.trim().isEmpty()) {
                Button webBtn = createActionBtn(activity, "🌐 Web", "#0288D1", "#FFFFFF");
                btnRow.addView(webBtn);
                webBtn.setOnClickListener(v -> {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(item.webUrl));
                        activity.startActivity(intent);
                    } catch (Exception e) {
                        Toast.makeText(activity, "无法调起浏览器: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            }

            item.checkStatusRunnable = () -> {
                new Thread(() -> {
                    String currentCmd = item.cmdInput.getText().toString().trim();
                    int livePort = detectServiceLivePort(item.defaultPort, currentCmd, item.logFile);

                    serviceHandler.post(() -> {
                        if (livePort > 0) {
                            item.detectedPort = String.valueOf(livePort);
                            statusBadge.setText("● 运行中 (:" + livePort + ")");
                            statusBadge.setTextColor(Color.parseColor("#40FFB0"));
                            statusBadge.setBackground(makeRoundBg(dp(activity, 6), Color.argb(120, 20, 100, 60), dp(activity, 1), Color.parseColor("#40FFB0")));
                        } else {
                            item.detectedPort = "";
                            statusBadge.setText("○ 已停止");
                            statusBadge.setTextColor(Color.parseColor("#FF8A80"));
                            statusBadge.setBackground(makeRoundBg(dp(activity, 6), Color.argb(120, 90, 30, 30), 0, 0));
                        }
                    });
                }).start();
            };

            item.cmdInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) { checkDirtyState.run(); }
            });

            saveBtn.setOnClickListener(v -> {
                String curCmd = item.cmdInput.getText().toString().trim();
                saveSingleServiceToJson(item.id, curCmd, null);
                lastSaved[0] = curCmd;
                checkDirtyState.run();
                Toast.makeText(activity, "✅ [" + item.title + "] 命令已存入 services.json", Toast.LENGTH_SHORT).show();
            });

            startBtn.setOnClickListener(v -> {
                String cmd = item.cmdInput.getText().toString().trim();
                if (cmd.isEmpty()) {
                    Toast.makeText(activity, "⚠️ 命令不能为空", Toast.LENGTH_SHORT).show();
                    return;
                }

                new Thread(() -> {
                    boolean ttydOk = isPortReachable(7681);
                    activity.runOnUiThread(() -> {
                        if (!ttydOk) {
                            new AlertDialog.Builder(activity)
                                    .setTitle("❌ 启动失败")
                                    .setMessage("未检测到 ttyd (7681) 终端守护进程！\n请先在 Termux 中启动ttyd\n然后彻底关闭影视壳后，再打开影视壳")
                                    .setPositiveButton("我知道了", null)
                                    .show();
                            return;
                        }

                        if (!cmd.equals(lastSaved[0])) {
                            saveSingleServiceToJson(item.id, cmd, null);
                            lastSaved[0] = cmd;
                            checkDirtyState.run();
                        }

                        File logDir = new File(item.logFile).getParentFile();
                        if (logDir != null && !logDir.exists()) logDir.mkdirs();

                        String bridgedCmd = autoBridgePhoneBinaryCmd(cmd);
                        String escapedCmd = bridgedCmd.replace("'", "'\\''");
                        String runShell = "nohup sh -c '" + TERMUX_ENV + escapedCmd + "' </dev/null > " + item.logFile + " 2>&1 &";

                        executeRawCommand(activity, runShell, () -> {
                            Toast.makeText(activity, "🚀 [" + item.title + "] 启动指令已发送", Toast.LENGTH_SHORT).show();
                            serviceHandler.postDelayed(item.checkStatusRunnable, 1500);
                            serviceHandler.postDelayed(item.checkStatusRunnable, 3500);
                            serviceHandler.postDelayed(item.checkStatusRunnable, 6000);
                        });
                    });
                }).start();
            });

            stopBtn.setOnClickListener(v -> {
                String targetPort = !item.detectedPort.isEmpty() ? item.detectedPort : item.defaultPort;

                if (!targetPort.isEmpty()) {
                    try {
                        int p = Integer.parseInt(targetPort);
                        new Thread(() -> {
                            try (Socket s = new Socket()) {
                                s.connect(new InetSocketAddress("127.0.0.1", p), 100);
                            } catch (Throwable ignored) {}
                        }).start();
                    } catch (Exception ignored) {}
                }

                String cleanKw = item.killKeyword.replace("./", "").trim();
                String portKill = (!targetPort.isEmpty()) ? "fuser -k -9 " + targetPort + "/tcp 2>/dev/null; " : "";
                // 增强点杀：grep 使用 -e 保护，pkill 与 killall 使用 -- 终止符保护
                String procKill = "for f in /proc/[0-9]*/cmdline; do if grep -qa -e '" + cleanKw + "' \"$f\" 2>/dev/null; then kill -9 $(echo \"$f\" | cut -d/ -f3) 2>/dev/null; fi; done; ";
                String killShell = "killall -9 -- '" + cleanKw + "' 2>/dev/null; pkill -9 -f -- '" + cleanKw + "' 2>/dev/null; " + portKill + procKill;

                executeRawCommand(activity, killShell, () -> {
                    Toast.makeText(activity, "🛑 已清理进程: " + cleanKw, Toast.LENGTH_SHORT).show();
                    serviceHandler.postDelayed(item.checkStatusRunnable, 600);
                });
            });

            logBtn.setOnClickListener(v -> showLogDialog(activity, item.title, item.logFile));
            checkBtn.setOnClickListener(v -> item.checkStatusRunnable.run());

            item.checkStatusRunnable.run();

        } else {
            // 交互程序卡片
            Button runInteractiveBtn = createActionBtn(activity, "⚡ 交互运行", "#00897B", "#FFFFFF");
            Button stopTaskBtn = createActionBtn(activity, "■ 中断", "#D32F2F", "#FFFFFF");
            Button runBgBtn = createActionBtn(activity, "▶ 静默跑", "#546E7A", "#FFFFFF");

            btnRow.addView(runInteractiveBtn);
            btnRow.addView(stopTaskBtn);
            btnRow.addView(saveBtn);
            btnRow.addView(runBgBtn);

            item.cmdInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) { checkDirtyState.run(); }
            });

            saveBtn.setOnClickListener(v -> {
                String curCmd = item.cmdInput.getText().toString().trim();
                saveSingleServiceToJson(item.id, curCmd, null);
                lastSaved[0] = curCmd;
                checkDirtyState.run();
                Toast.makeText(activity, "✅ [" + item.title + "] 命令已存入 services.json", Toast.LENGTH_SHORT).show();
            });

            runInteractiveBtn.setOnClickListener(v -> {
                String cmd = item.cmdInput.getText().toString().trim();
                showInteractiveTerminalDialog(activity, item, cmd);
            });

            stopTaskBtn.setOnClickListener(v -> {
                String cleanKw = item.killKeyword.replace("./", "").trim();
                String killCmd = "killall -9 -- '" + cleanKw + "' 2>/dev/null; pkill -9 -f -- '" + cleanKw + "' 2>/dev/null;";
                executeRawCommand(activity, killCmd, () -> Toast.makeText(activity, "🛑 中断信号已下发", Toast.LENGTH_SHORT).show());
            });

            runBgBtn.setOnClickListener(v -> {
                String cmd = item.cmdInput.getText().toString().trim();
                File logDir = new File(item.logFile).getParentFile();
                if (logDir != null && !logDir.exists()) logDir.mkdirs();

                String bridgedCmd = autoBridgePhoneBinaryCmd(cmd);
                String escapedCmd = bridgedCmd.replace("'", "'\\''");
                String runShell = "nohup sh -c '" + TERMUX_ENV + escapedCmd + "' </dev/null > " + item.logFile + " 2>&1 &";
                executeRawCommand(activity, runShell, () -> Toast.makeText(activity, "已转入后台静默运行", Toast.LENGTH_SHORT).show());
            });
        }

        card.addView(btnRow);
        return card;
    }

    public static String autoBridgePhoneBinaryCmd(String cmd) {
        if (cmd == null || cmd.trim().isEmpty()) return cmd;
        String trimmed = cmd.trim();

        if (trimmed.contains("/storage/") || trimmed.contains("/sdcard/")) {
            if (trimmed.startsWith("cd ") || trimmed.startsWith("cd\t")) {
                int splitIdx = -1;
                String sep = "";
                if (trimmed.contains("&&")) {
                    splitIdx = trimmed.indexOf("&&");
                    sep = "&&";
                } else if (trimmed.contains(";")) {
                    splitIdx = trimmed.indexOf(";");
                    sep = ";";
                }

                if (splitIdx > 0) {
                    String cdPart = trimmed.substring(0, splitIdx).trim();
                    String runPart = trimmed.substring(splitIdx + sep.length()).trim();

                    String testCmd = runPart;
                    if (testCmd.startsWith("exec ")) testCmd = testCmd.substring(5).trim();

                    if (testCmd.startsWith("./")) {
                        String workDir = cdPart.substring(2).trim();
                        String binWithArgs = testCmd.substring(2).trim();

                        String binName = binWithArgs;
                        String args = "";
                        int space = binWithArgs.indexOf(' ');
                        if (space > 0) {
                            binName = binWithArgs.substring(0, space).trim();
                            args = binWithArgs.substring(space);
                        }

                        String sourcePath = (workDir.endsWith("/") ? workDir : workDir + "/") + binName;

                        return "mkdir -p $HOME/sj/bin && cp -f \"" + sourcePath + "\" $HOME/sj/bin/" + binName +
                                " && chmod +x $HOME/sj/bin/" + binName +
                                " && cd \"" + workDir + "\" && exec $HOME/sj/bin/" + binName + args;
                    }
                }
            }
        }

        return cmd;
    }

    private static synchronized void runAutoStartClickQueue(Activity activity, List<ServiceItem> items) {
        if (sAutoStarted) return;
        sAutoStarted = true;

        serviceHandler.postDelayed(() -> {
            List<ServiceItem> toStart = new ArrayList<>();
            for (ServiceItem item : items) {
                if (item.isDaemon && item.autostart && item.startBtnRef != null) {
                    toStart.add(item);
                }
            }

            for (int i = 0; i < toStart.size(); i++) {
                final ServiceItem it = toStart.get(i);
                long delay = (long) i * 1800L;

                serviceHandler.postDelayed(() -> {
                    if (activity == null || activity.isFinishing()) return;

                    new Thread(() -> {
                        int liveP = detectServiceLivePort(it.defaultPort, it.defaultCmd, it.logFile);
                        if (liveP <= 0) {
                            activity.runOnUiThread(() -> {
                                if (it.startBtnRef != null) {
                                    it.startBtnRef.performClick();
                                }
                            });
                        }
                    }).start();

                }, delay);
            }
        }, 1200);
    }

    public static int detectServiceLivePort(String configuredPort, String cmd, String logFilePath) {
        if (configuredPort != null && !configuredPort.trim().isEmpty()) {
            try {
                int p = Integer.parseInt(configuredPort.trim());
                if (isPortReachable(p)) return p;
            } catch (Exception ignored) {}
        }

        String portFromCmd = extractPortFromCmd(cmd);
        if (portFromCmd != null) {
            try {
                int p = Integer.parseInt(portFromCmd);
                if (isPortReachable(p)) return p;
            } catch (Exception ignored) {}
        }

        if (logFilePath != null) {
            int portFromLog = sniffPortFromLogFile(logFilePath);
            if (portFromLog > 0 && isPortReachable(portFromLog)) {
                return portFromLog;
            }
        }

        return -1;
    }

    private static boolean isPortReachable(int port) {
        if (port <= 0 || port > 65535) return false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 350);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int sniffPortFromLogFile(String logFilePath) {
        File f = new File(logFilePath);
        if (!f.exists()) return -1;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line;
            List<String> recentLines = new ArrayList<>();
            while ((line = br.readLine()) != null) recentLines.add(line);
            int start = Math.max(0, recentLines.size() - 60);

            Pattern pattern = Pattern.compile("(?i)(?:http://[\\w\\.\\-]+:|port\\s*[:=]?\\s*)(\\d{2,5})\\b");
            for (int i = recentLines.size() - 1; i >= start; i--) {
                Matcher m = pattern.matcher(recentLines.get(i));
                if (m.find()) {
                    int p = Integer.parseInt(m.group(1));
                    if (p >= 80 && p <= 65535) return p;
                }
            }
        } catch (Exception ignored) {}
        return -1;
    }

    public static void saveSingleServiceToJson(String serviceId, String newCmd, String newPort) {
        new Thread(() -> {
            synchronized (JSON_LOCK) {
                File file = new File(JSON_PATH);
                if (!file.exists()) return;
                try {
                    BufferedReader br = new BufferedReader(new FileReader(file));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    JSONObject root = new JSONObject(sb.toString());
                    JSONArray arr = root.optJSONArray("services");
                    if (arr == null) return;

                    boolean modified = false;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject obj = arr.getJSONObject(i);
                        if (serviceId.equals(obj.optString("id"))) {
                            if (newCmd != null && !newCmd.equals(obj.optString("cmd"))) {
                                obj.put("cmd", newCmd);
                                modified = true;
                            }
                            if (newPort != null && !newPort.equals(obj.optString("port"))) {
                                obj.put("port", newPort);
                                modified = true;
                            }
                            break;
                        }
                    }

                    if (modified) {
                        try (OutputStream out = new FileOutputStream(file)) {
                            String cleanJson = root.toString(2).replace("\\/", "/");
                            out.write(cleanJson.getBytes("UTF-8"));
                        }
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    public static void saveServicePresetsToJson(String serviceId, List<CommandPreset> presets) {
        new Thread(() -> {
            synchronized (JSON_LOCK) {
                File file = new File(JSON_PATH);
                if (!file.exists()) return;
                try {
                    BufferedReader br = new BufferedReader(new FileReader(file));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    JSONObject root = new JSONObject(sb.toString());
                    JSONArray arr = root.optJSONArray("services");
                    if (arr == null) return;

                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject obj = arr.getJSONObject(i);
                        if (serviceId.equals(obj.optString("id"))) {
                            JSONArray presetArr = new JSONArray();
                            for (CommandPreset p : presets) {
                                JSONObject pObj = new JSONObject();
                                pObj.put("title", p.title);
                                pObj.put("cmd", p.cmd);
                                presetArr.put(pObj);
                            }
                            obj.put("presets", presetArr);
                            break;
                        }
                    }

                    try (OutputStream out = new FileOutputStream(file)) {
                        String cleanJson = root.toString(2).replace("\\/", "/");
                        out.write(cleanJson.getBytes("UTF-8"));
                    }
                } catch (Exception ignored) {}
            }
        }).start();
    }

    private static String extractPortFromCmd(String cmd) {
        if (cmd == null || cmd.isEmpty()) return null;
        try {
            Matcher m1 = Pattern.compile("[:/](\\d{2,5})\\b").matcher(cmd);
            while (m1.find()) {
                int p = Integer.parseInt(m1.group(1));
                if (p >= 80 && p <= 65535) return String.valueOf(p);
            }
            Matcher m2 = Pattern.compile("(?:--port|-p|PORT=)\\s*(\\d{2,5})\\b", Pattern.CASE_INSENSITIVE).matcher(cmd);
            if (m2.find()) {
                int p = Integer.parseInt(m2.group(1));
                if (p >= 80 && p <= 65535) return String.valueOf(p);
            }
        } catch (Exception ignored) {}
        return null;
    }

    public static void showInteractiveTerminalDialog(Activity activity, ServiceItem item, String runCmd) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(makeRoundBg(dp(activity, 14), Color.argb(250, 15, 23, 42), dp(activity, 1), Color.argb(160, 70, 130, 230)));
        root.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));

        // 顶部标题栏
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(activity, 2), 0, dp(activity, 2), dp(activity, 8));

        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(activity);
        titleTv.setText("⚡ " + item.title + " · 专属终端");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(13);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleBox.addView(titleTv);

        TextView subTip = new TextView(activity);
        subTip.setText("实时运行中 · 支持本卡片专属清单点选与编辑");
        subTip.setTextColor(Color.argb(150, 148, 163, 184));
        subTip.setTextSize(10);
        subTip.setPadding(0, dp(activity, 2), 0, 0);
        titleBox.addView(subTip);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button ctrlCBtn = createActionBtn(activity, "🛑 中断", "#E11D48", "#FFFFFF");
        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(dp(activity, 64), dp(activity, 26));
        ccLp.rightMargin = dp(activity, 8);
        ctrlCBtn.setLayoutParams(ccLp);
        header.addView(ctrlCBtn);

        TextView closeIconBtn = new TextView(activity);
        closeIconBtn.setText("✕");
        closeIconBtn.setTextColor(Color.argb(200, 255, 160, 160));
        closeIconBtn.setTextSize(16);
        closeIconBtn.setTypeface(null, Typeface.BOLD);
        closeIconBtn.setPadding(dp(activity, 6), 0, dp(activity, 4), 0);
        header.addView(closeIconBtn);

        root.addView(header);

        // 终端 WebView 容器
        FrameLayout wvContainer = new FrameLayout(activity);
        wvContainer.setBackground(makeRoundBg(dp(activity, 8), Color.argb(240, 8, 13, 26), dp(activity, 1), Color.argb(120, 40, 60, 100)));
        wvContainer.setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2));

        WebView webView = new WebView(activity);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setTextZoom(100);

        final boolean[] cmdInjected = new boolean[]{false};
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!cmdInjected[0] && runCmd != null && !runCmd.trim().isEmpty()) {
                    cmdInjected[0] = true;
                    serviceHandler.postDelayed(() -> {
                        String bridged = autoBridgePhoneBinaryCmd(runCmd);
                        sendKeyToTargetWebView(view, bridged + "\r");
                    }, 400);
                }
            }
        });

        webView.loadUrl(TTYD_WEB_URL);

        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int terminalH = (int) (screenH * 0.44f);
        wvContainer.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(wvContainer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, terminalH));

        // 快捷栏
        HorizontalScrollView keyScroll = new HorizontalScrollView(activity);
        keyScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout keyBar = new LinearLayout(activity);
        keyBar.setOrientation(LinearLayout.HORIZONTAL);
        keyBar.setPadding(0, dp(activity, 6), 0, dp(activity, 6));

        EditText quickInput = new EditText(activity);

        TextView menuBtn = new TextView(activity);
        menuBtn.setText("📋 任务清单 ▾");
        menuBtn.setTextColor(Color.WHITE);
        menuBtn.setTextSize(11);
        menuBtn.setTypeface(null, Typeface.BOLD);
        menuBtn.setBackground(makeRoundBg(dp(activity, 4), Color.parseColor("#4F46E5"), 0, 0));
        menuBtn.setPadding(dp(activity, 10), dp(activity, 4), dp(activity, 10), dp(activity, 4));
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        menuLp.rightMargin = dp(activity, 8);
        menuBtn.setLayoutParams(menuLp);
        menuBtn.setOnClickListener(v -> showCommandPresetListDialog(activity, item, webView, quickInput));
        keyBar.addView(menuBtn);

        addQuickKey(keyBar, activity, "y ↵", "y\r", "#40FFB0", webView);
        addQuickKey(keyBar, activity, "n ↵", "n\r", "#FF8A80", webView);
        addQuickKey(keyBar, activity, "回车 ↵", "\r", "#90CAF9", webView);
        addQuickKey(keyBar, activity, "空格", " ", "#E2E8F0", webView);
        addQuickKey(keyBar, activity, "Tab", "\t", "#FFD54F", webView);
        addQuickKey(keyBar, activity, "ESC", "\u001b", "#CBD5E1", webView);

        keyScroll.addView(keyBar);
        root.addView(keyScroll);

        // 底部快速输入栏
        LinearLayout inputBar = new LinearLayout(activity);
        inputBar.setOrientation(LinearLayout.HORIZONTAL);
        inputBar.setGravity(Gravity.CENTER_VERTICAL);

        quickInput.setHint("输入内容 (或点上方📋任务清单选择)...");
        quickInput.setHintTextColor(Color.argb(120, 148, 163, 184));
        quickInput.setTextColor(Color.WHITE);
        quickInput.setTextSize(11);
        quickInput.setTypeface(Typeface.MONOSPACE);
        quickInput.setBackground(makeRoundBg(dp(activity, 6), Color.argb(140, 15, 23, 42), dp(activity, 1), Color.argb(140, 70, 120, 200)));
        quickInput.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));
        inputBar.addView(quickInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button sendInputBtn = createActionBtn(activity, "发送↵", "#2563EB", "#FFFFFF");
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(activity, 64), dp(activity, 32));
        sendLp.leftMargin = dp(activity, 6);
        sendInputBtn.setLayoutParams(sendLp);
        inputBar.addView(sendInputBtn);

        root.addView(inputBar);

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int cardW = (int) (screenW * 0.94f);

        FrameLayout wrapper = new FrameLayout(activity);
        wrapper.addView(root, new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        dialog.setContentView(wrapper, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.argb(140, 0, 0, 15)));
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        dialog.show();

        closeIconBtn.setOnClickListener(v -> {
            webView.loadUrl("about:blank");
            webView.destroy();
            dialog.dismiss();
        });

        sendInputBtn.setOnClickListener(v -> {
            String text = quickInput.getText().toString();
            sendKeyToTargetWebView(webView, text + "\r");
            quickInput.setText("");
        });

        ctrlCBtn.setOnClickListener(v -> {
            sendKeyToTargetWebView(webView, "\u0003");
            Toast.makeText(activity, "已发送 Ctrl+C 中断信号", Toast.LENGTH_SHORT).show();
        });
    }

    private static void showCommandPresetListDialog(Activity activity, ServiceItem item, WebView targetWv, EditText quickInput) {
        Dialog presetDialog = new Dialog(activity);
        presetDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(makeRoundBg(dp(activity, 14), Color.argb(252, 15, 23, 42), dp(activity, 1), Color.argb(160, 99, 102, 241)));
        root.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(0, 0, 0, dp(activity, 8));

        LinearLayout topTitleRow = new LinearLayout(activity);
        topTitleRow.setOrientation(LinearLayout.HORIZONTAL);
        topTitleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(activity);
        titleTv.setText("📜 [" + item.title + "] 专属命令清单");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(13);
        titleTv.setTypeface(null, Typeface.BOLD);
        topTitleRow.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView tip = new TextView(activity);
        tip.setText("💡 点击直接运行 | 长按回填");
        tip.setTextColor(Color.parseColor("#38BDF8"));
        tip.setTextSize(10);
        topTitleRow.addView(tip);
        header.addView(topTitleRow);

        TextView pathTip = new TextView(activity);
        pathTip.setText("存储位置: services.json -> " + item.id + " -> presets");
        pathTip.setTextColor(Color.argb(120, 148, 163, 184));
        pathTip.setTextSize(9);
        pathTip.setTypeface(Typeface.MONOSPACE);
        pathTip.setPadding(0, dp(activity, 2), 0, 0);
        header.addView(pathTip);

        root.addView(header);

        ScrollView sv = new ScrollView(activity);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout listContainer = new LinearLayout(activity);
        listContainer.setOrientation(LinearLayout.VERTICAL);

        List<CommandPreset> presets = item.presets;
        final Runnable[] refreshRef = new Runnable[1];

        refreshRef[0] = () -> {
            listContainer.removeAllViews();
            if (presets.isEmpty()) {
                TextView emptyTv = new TextView(activity);
                emptyTv.setText("暂无专属命令，可点击下方【➕ 新增】进行添加");
                emptyTv.setTextColor(Color.argb(140, 148, 163, 184));
                emptyTv.setTextSize(11);
                emptyTv.setPadding(0, dp(activity, 20), 0, dp(activity, 20));
                emptyTv.setGravity(Gravity.CENTER);
                listContainer.addView(emptyTv);
                return;
            }

            for (int i = 0; i < presets.size(); i++) {
                final int index = i;
                final CommandPreset preset = presets.get(i);

                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(makeRoundBg(dp(activity, 8), Color.argb(120, 30, 41, 59), dp(activity, 1), Color.argb(80, 51, 65, 85)));
                row.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));

                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.bottomMargin = dp(activity, 6);
                row.setLayoutParams(rowLp);

                LinearLayout rowHeader = new LinearLayout(activity);
                rowHeader.setOrientation(LinearLayout.HORIZONTAL);
                rowHeader.setGravity(Gravity.CENTER_VERTICAL);

                TextView nameTv = new TextView(activity);
                nameTv.setText(preset.title);
                nameTv.setTextColor(Color.parseColor("#38BDF8"));
                nameTv.setTextSize(12);
                nameTv.setTypeface(null, Typeface.BOLD);
                rowHeader.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

                TextView editBtn = new TextView(activity);
                editBtn.setText("✏️ 编辑");
                editBtn.setTextColor(Color.parseColor("#FBBF24"));
                editBtn.setTextSize(10);
                editBtn.setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2));
                editBtn.setOnClickListener(ev -> {
                    showEditPresetDialog(activity, preset, (newTitle, newCmd) -> {
                        preset.title = newTitle;
                        preset.cmd = newCmd;
                        saveServicePresetsToJson(item.id, presets);
                        if (refreshRef[0] != null) refreshRef[0].run();
                        Toast.makeText(activity, "✅ 已更新: " + preset.title, Toast.LENGTH_SHORT).show();
                    });
                });
                rowHeader.addView(editBtn);

                TextView delBtn = new TextView(activity);
                delBtn.setText("🗑️ 删除");
                delBtn.setTextColor(Color.parseColor("#EF4444"));
                delBtn.setTextSize(10);
                delBtn.setPadding(dp(activity, 6), dp(activity, 2), dp(activity, 6), dp(activity, 2));
                delBtn.setOnClickListener(delV -> {
                    new AlertDialog.Builder(activity)
                            .setTitle("确认删除")
                            .setMessage("确定要从此任务中移除【" + preset.title + "】吗？")
                            .setPositiveButton("删除", (d, w) -> {
                                presets.remove(index);
                                saveServicePresetsToJson(item.id, presets);
                                if (refreshRef[0] != null) refreshRef[0].run();
                                Toast.makeText(activity, "已删除", Toast.LENGTH_SHORT).show();
                            })
                            .setNegativeButton("取消", null)
                            .show();
                });
                rowHeader.addView(delBtn);

                row.addView(rowHeader);

                TextView cmdTv = new TextView(activity);
                cmdTv.setText(preset.cmd);
                cmdTv.setTextColor(Color.argb(220, 226, 232, 240));
                cmdTv.setTextSize(10);
                cmdTv.setTypeface(Typeface.MONOSPACE);
                cmdTv.setPadding(0, dp(activity, 3), 0, 0);
                row.addView(cmdTv);

                row.setOnClickListener(v -> {
                    String finalCmd = autoBridgePhoneBinaryCmd(preset.cmd);
                    sendKeyToTargetWebView(targetWv, finalCmd + "\r");
                    Toast.makeText(activity, "🚀 已下发指令: " + preset.title, Toast.LENGTH_SHORT).show();
                    presetDialog.dismiss();
                });

                row.setOnLongClickListener(v -> {
                    quickInput.setText(preset.cmd);
                    quickInput.setSelection(preset.cmd.length());
                    Toast.makeText(activity, "已填入输入框，可按需修改后发送", Toast.LENGTH_SHORT).show();
                    presetDialog.dismiss();
                    return true;
                });

                listContainer.addView(row);
            }
        };

        refreshRef[0].run();
        sv.addView(listContainer);

        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int listH = (int) (screenH * 0.45f);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listH));

        LinearLayout footer = new LinearLayout(activity);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding(0, dp(activity, 8), 0, 0);

        Button addBtn = createActionBtn(activity, "➕ 新增专属预设", "#0D9488", "#FFFFFF");
        Button cancelBtn = createActionBtn(activity, "关闭", "#334155", "#FFFFFF");

        footer.addView(addBtn);
        footer.addView(cancelBtn);
        root.addView(footer);

        addBtn.setOnClickListener(v -> {
            showEditPresetDialog(activity, null, (newTitle, newCmd) -> {
                presets.add(0, new CommandPreset(newTitle, newCmd));
                saveServicePresetsToJson(item.id, presets);
                if (refreshRef[0] != null) refreshRef[0].run();
                Toast.makeText(activity, "✅ 已新增: " + newTitle, Toast.LENGTH_SHORT).show();
            });
        });

        cancelBtn.setOnClickListener(v -> presetDialog.dismiss());

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int cardW = (int) (screenW * 0.88f);
        presetDialog.setContentView(root, new ViewGroup.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (presetDialog.getWindow() != null) {
            presetDialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        presetDialog.show();
    }

    private static void showEditPresetDialog(Activity activity, final CommandPreset targetPreset, final OnPresetSaveListener listener) {
        final boolean isEdit = (targetPreset != null);
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackground(makeRoundBg(dp(activity, 12), Color.argb(250, 15, 23, 42), dp(activity, 1), Color.argb(150, 56, 189, 248)));
        layout.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));

        TextView tv = new TextView(activity);
        tv.setText(isEdit ? "✏️ 编辑此任务预设命令" : "➕ 新增专属预设命令");
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(13);
        tv.setTypeface(null, Typeface.BOLD);
        layout.addView(tv);

        EditText nameEt = new EditText(activity);
        nameEt.setHint("命令标题 (如: 快速更新 / 检查状态)");
        nameEt.setHintTextColor(Color.argb(120, 148, 163, 184));
        nameEt.setTextColor(Color.WHITE);
        nameEt.setTextSize(11);
        if (isEdit) nameEt.setText(targetPreset.title);
        nameEt.setBackground(makeRoundBg(dp(activity, 6), Color.argb(140, 30, 41, 59), 0, 0));
        nameEt.setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(activity, 10);
        layout.addView(nameEt, lp1);

        EditText cmdEt = new EditText(activity);
        cmdEt.setHint("Shell 命令");
        cmdEt.setHintTextColor(Color.argb(120, 148, 163, 184));
        cmdEt.setTextColor(Color.WHITE);
        cmdEt.setTextSize(11);
        cmdEt.setTypeface(Typeface.MONOSPACE);
        if (isEdit) cmdEt.setText(targetPreset.cmd);
        cmdEt.setBackground(makeRoundBg(dp(activity, 6), Color.argb(140, 30, 41, 59), 0, 0));
        cmdEt.setPadding(dp(activity, 8), dp(activity, 6), dp(activity, 8), dp(activity, 6));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(activity, 8);
        layout.addView(cmdEt, lp2);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 32));
        btnRowLp.topMargin = dp(activity, 12);
        btnRow.setLayoutParams(btnRowLp);

        Button saveBtn = createActionBtn(activity, "保存存盘", "#2563EB", "#FFFFFF");
        Button cancelBtn = createActionBtn(activity, "取消", "#475569", "#FFFFFF");
        btnRow.addView(saveBtn);
        btnRow.addView(cancelBtn);
        layout.addView(btnRow);

        saveBtn.setOnClickListener(v -> {
            String name = nameEt.getText().toString().trim();
            String cmd = cmdEt.getText().toString().trim();
            if (name.isEmpty() || cmd.isEmpty()) {
                Toast.makeText(activity, "标题和命令均不能为空", Toast.LENGTH_SHORT).show();
                return;
            }

            dialog.dismiss();
            if (listener != null) {
                listener.onSave(name, cmd);
            }
        });

        cancelBtn.setOnClickListener(v -> dialog.dismiss());

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        dialog.setContentView(layout, new ViewGroup.LayoutParams((int) (screenW * 0.85f), ViewGroup.LayoutParams.WRAP_CONTENT));
        if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
    }

    private static List<ServiceItem> loadOrGenerateServicesJson(Context ctx) {
        List<ServiceItem> list = new ArrayList<>();
        File file = new File(JSON_PATH);

        if (!file.exists()) {
            File dir = file.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            writeDefaultFullServicesJson(file);
        }

        try {
            BufferedReader br = new BufferedReader(new FileReader(file));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();

            JSONObject root = new JSONObject(sb.toString());
            JSONArray arr = root.optJSONArray("services");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    boolean enabled = obj.optBoolean("enabled", true);
                    if (!enabled) continue;

                    String id = obj.optString("id");
                    String title = obj.optString("name");
                    String icon = obj.optString("icon", "⚙️");
                    String killKeyword = obj.optString("kill_keyword", id);
                    String port = obj.optString("port", "");
                    String cmd = obj.optString("cmd", "");
                    String logFile = obj.optString("log_file", "");
                    String webUrl = obj.optString("web_url", "");
                    boolean autostart = obj.optBoolean("autostart", false);
                    boolean isDaemon = obj.optBoolean("is_daemon", true);

                    ServiceItem item = new ServiceItem(id, title, icon, killKeyword, port, cmd, logFile, webUrl, autostart, isDaemon);

                    JSONArray presetArr = obj.optJSONArray("presets");
                    if (presetArr != null) {
                        for (int j = 0; j < presetArr.length(); j++) {
                            JSONObject pObj = presetArr.getJSONObject(j);
                            item.presets.add(new CommandPreset(pObj.optString("title"), pObj.optString("cmd")));
                        }
                    } else {
                        populateDefaultPresetsForTask(item);
                    }

                    list.add(item);
                }
            }
        } catch (final Exception e) {
            if (ctx instanceof Activity) {
                ((Activity) ctx).runOnUiThread(() -> {
                    new AlertDialog.Builder(ctx)
                            .setTitle("⚠️ services.json 解析异常")
                            .setMessage("检测到 " + JSON_PATH + " 存在语法或符号错误，请检查 JSON 格式！\n\n错误信息: " + e.getMessage() + "\n\n(系统已拦截自动覆盖保护，未损坏您的文件)")
                            .setPositiveButton("我知道了", null)
                            .show();
                });
            }
        }

        return list;
    }

    private static void populateDefaultPresetsForTask(ServiceItem item) {
        String id = item.id.toLowerCase();
        if (id.contains("git")) {
            item.presets.add(new CommandPreset("🔄 拉取更新 (git pull)", "git pull"));
            item.presets.add(new CommandPreset("📊 仓库状态 (git status)", "git status"));
            item.presets.add(new CommandPreset("📜 提交记录 (git log)", "git log -n 5 --oneline"));
        } else if (id.contains("pip")) {
            item.presets.add(new CommandPreset("📦 安装依赖", "pip install -r /storage/emulated/0/lz/py/requirements.txt"));
            item.presets.add(new CommandPreset("📋 列出已装包 (pip list)", "pip list"));
        } else if (id.contains("top")) {
            item.presets.add(new CommandPreset("📊 监视进程 (top)", "top -m 5 -s cpu"));
            item.presets.add(new CommandPreset("🧠 内存占用 (free -m)", "free -m"));
        } else {
            item.presets.add(new CommandPreset("📊 实时负载 (htop)", "htop"));
            item.presets.add(new CommandPreset("💾 存储空间 (df -h)", "df -h"));
            item.presets.add(new CommandPreset("🧹 终端清屏 (clear)", "clear"));
            item.presets.add(new CommandPreset("🔒 保持唤醒 (Wake Lock)", "termux-wake-lock"));
        }
    }

    private static void writeDefaultFullServicesJson(File file) {
        String json = "{\n" +
                "  \"version\": \"2.3\",\n" +
                "  \"comment\": \"Termux 服务托管总配置 (支持每项专属交互预设清单)\",\n" +
                "  \"services\": [\n" +
                "    {\n" +
                "      \"id\": \"php\",\n" +
                "      \"name\": \"PHP Web 服务\",\n" +
                "      \"icon\": \"🐘\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"8088\",\n" +
                "      \"cmd\": \"cd /storage/emulated/0/lz/www && php -S 0.0.0.0:8088\",\n" +
                "      \"kill_keyword\": \"php\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/php.log\",\n" +
                "      \"web_url\": \"http://127.0.0.1:8088\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"python\",\n" +
                "      \"name\": \"Python 常驻接口\",\n" +
                "      \"icon\": \"🐍\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"\",\n" +
                "      \"cmd\": \"cd /storage/emulated/0/ && python ysp-live.py\",\n" +
                "      \"kill_keyword\": \"ysp-live.py\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/python.log\",\n" +
                "      \"web_url\": \"\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"node\",\n" +
                "      \"name\": \"Node.js 后台\",\n" +
                "      \"icon\": \"🟢\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"9527\",\n" +
                "      \"cmd\": \"cd ~/lxserver && node index.js\",\n" +
                "      \"kill_keyword\": \"node\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/node.log\",\n" +
                "      \"web_url\": \"http://127.0.0.1:9527\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"mihomo\",\n" +
                "      \"name\": \"Mihomo (Clash) 代理\",\n" +
                "      \"icon\": \"✈️\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"9090\",\n" +
                "      \"cmd\": \"cd /storage/emulated/0/lz/mihomo && ./mihomo -d .\",\n" +
                "      \"kill_keyword\": \"mihomo\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/mihomo.log\",\n" +
                "      \"web_url\": \"http://127.0.0.1:9090/ui\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"alist\",\n" +
                "      \"name\": \"Alist 网盘挂载\",\n" +
                "      \"icon\": \"📦\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"5244\",\n" +
                "      \"cmd\": \"cd /storage/emulated/0/lz/bin && ./alist server --no-prefix\",\n" +
                "      \"kill_keyword\": \"alist\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/alist.log\",\n" +
                "      \"web_url\": \"http://127.0.0.1:5244\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"duanju\",\n" +
                "      \"name\": \"短剧聚合服务\",\n" +
                "      \"icon\": \"📦\",\n" +
                "      \"is_daemon\": true,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": true,\n" +
                "      \"port\": \"8998\",\n" +
                "      \"cmd\": \"cd ~/ds/bin && exec ./juku\",\n" +
                "      \"kill_keyword\": \"juku\",\n" +
                "      \"log_file\": \"/storage/emulated/0/lz/logs/juku.log\",\n" +
                "      \"web_url\": \"http://127.0.0.1:8998\",\n" +
                "      \"presets\": []\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"pip\",\n" +
                "      \"name\": \"Python 依赖安装 (pip)\",\n" +
                "      \"icon\": \"📦\",\n" +
                "      \"is_daemon\": false,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": false,\n" +
                "      \"port\": \"\",\n" +
                "      \"cmd\": \"pip install -r /storage/emulated/0/lz/py/requirements.txt\",\n" +
                "      \"kill_keyword\": \"pip\",\n" +
                "      \"log_file\": \"\",\n" +
                "      \"web_url\": \"\",\n" +
                "      \"presets\": [\n" +
                "        {\"title\": \"📦 安装 requirements 依赖\", \"cmd\": \"pip install -r /storage/emulated/0/lz/py/requirements.txt\"},\n" +
                "        {\"title\": \"📋 查看当前已安装库\", \"cmd\": \"pip list\"}\n" +
                "      ]\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"git\",\n" +
                "      \"name\": \"Git 仓库拉取更新\",\n" +
                "      \"icon\": \"🔄\",\n" +
                "      \"is_daemon\": false,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": false,\n" +
                "      \"port\": \"\",\n" +
                "      \"cmd\": \"cd /storage/emulated/0/lz && git pull\",\n" +
                "      \"kill_keyword\": \"git\",\n" +
                "      \"log_file\": \"\",\n" +
                "      \"web_url\": \"\",\n" +
                "      \"presets\": [\n" +
                "        {\"title\": \"🔄 拉取最新代码 (git pull)\", \"cmd\": \"git pull\"},\n" +
                "        {\"title\": \"📊 查看本地修改状态 (git status)\", \"cmd\": \"git status\"},\n" +
                "        {\"title\": \"📜 最近 5 次提交 (git log)\", \"cmd\": \"git log -n 5 --oneline\"}\n" +
                "      ]\n" +
                "    },\n" +
                "    {\n" +
                "      \"id\": \"top\",\n" +
                "      \"name\": \"系统资源监控 (top)\",\n" +
                "      \"icon\": \"📊\",\n" +
                "      \"is_daemon\": false,\n" +
                "      \"enabled\": true,\n" +
                "      \"autostart\": false,\n" +
                "      \"port\": \"\",\n" +
                "      \"cmd\": \"top -m 5 -s cpu\",\n" +
                "      \"kill_keyword\": \"top\",\n" +
                "      \"log_file\": \"\",\n" +
                "      \"web_url\": \"\",\n" +
                "      \"presets\": [\n" +
                "        {\"title\": \"📊 实时 top 监视\", \"cmd\": \"top -m 5 -s cpu\"},\n" +
                "        {\"title\": \"🧠 内存可用量 (free -m)\", \"cmd\": \"free -m\"}\n" +
                "      ]\n" +
                "    }\n" +
                "  ]\n" +
                "}";
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(json.getBytes("UTF-8"));
        } catch (Exception ignored) {}
    }

    private static void addQuickKey(LinearLayout parent, Context c, String label, String sendCode, String colorHex, WebView wv) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(colorHex));
        tv.setTextSize(11);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setBackground(makeRoundBg(dp(c, 4), Color.argb(120, 30, 41, 59), dp(c, 1), Color.argb(140, 71, 85, 105)));
        tv.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(c, 6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> sendKeyToTargetWebView(wv, sendCode));
        parent.addView(tv);
    }

    private static void sendKeyToTargetWebView(WebView targetWebView, String data) {
        if (targetWebView == null) return;
        String escaped = JSONObject.quote(data);
        String js = "javascript:(function() {" +
                "   var d = " + escaped + ";" +
                "   if (window.term) {" +
                "       if (window.term._core && window.term._core.coreService) {" +
                "           window.term._core.coreService.triggerDataEvent(d);" +
                "       } else if (typeof window.term.paste === 'function') {" +
                "           window.term.paste(d);" +
                "       }" +
                "       window.term.scrollToBottom && window.term.scrollToBottom();" +
                "   }" +
                "})();";
        targetWebView.loadUrl(js);
    }

    private static void showLogDialog(Activity a, String title, String logFilePath) {
        Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(makeRoundBg(dp(a, 12), Color.argb(250, 15, 23, 42), dp(a, 1), Color.argb(160, 70, 130, 230)));
        root.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));

        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(a, 2), 0, dp(a, 2), dp(a, 8));

        LinearLayout titleBox = new LinearLayout(a);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(a);
        titleTv.setText("📄 " + title + " · 实时运行日志");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(13);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleBox.addView(titleTv);

        TextView pathTv = new TextView(a);
        pathTv.setText(logFilePath);
        pathTv.setTextColor(Color.argb(150, 148, 163, 184));
        pathTv.setTextSize(10);
        pathTv.setTypeface(Typeface.MONOSPACE);
        pathTv.setPadding(0, dp(a, 2), 0, 0);
        titleBox.addView(pathTv);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        TextView closeIconBtn = new TextView(a);
        closeIconBtn.setText("✕");
        closeIconBtn.setTextColor(Color.argb(200, 255, 160, 160));
        closeIconBtn.setTextSize(16);
        closeIconBtn.setTypeface(null, Typeface.BOLD);
        closeIconBtn.setPadding(dp(a, 8), 0, dp(a, 4), 0);
        closeIconBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeIconBtn);
        root.addView(header);

        ScrollView sv = new ScrollView(a);
        sv.setBackground(makeRoundBg(dp(a, 8), Color.argb(200, 8, 13, 26), dp(a, 1), Color.argb(120, 40, 60, 100)));
        sv.setPadding(dp(a, 10), dp(a, 8), dp(a, 10), dp(a, 8));
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(true);

        TextView tv = new TextView(a);
        tv.setTextColor(Color.parseColor("#40FFB0"));
        tv.setTextSize(11);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(dp(a, 2), 1.1f);
        tv.setTextIsSelectable(true);
        tv.setFocusable(true);
        sv.addView(tv);

        int screenH = a.getResources().getDisplayMetrics().heightPixels;
        int logBoxH = (int) (screenH * 0.52f);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, logBoxH));

        File f = new File(logFilePath);

        Runnable refreshAction = () -> {
            StringBuilder sb = new StringBuilder();
            if (!f.exists()) {
                sb.append("⚠️ 日志文件尚不存在: ").append(logFilePath).append("\n[系统] 服务可能尚未启动或未产生任何输出，请先点击【▶ 启动】。");
            } else {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String line;
                    List<String> lines = new ArrayList<>();
                    while ((line = br.readLine()) != null) lines.add(line);
                    int start = Math.max(0, lines.size() - 120);
                    for (int i = start; i < lines.size(); i++) sb.append(lines.get(i)).append("\n");
                    if (sb.length() == 0) sb.append("(日志文件已生成，但目前内容为空)");
                } catch (Exception e) {
                    sb.append("❌ 读取日志失败: ").append(e.getMessage());
                }
            }
            tv.setText(sb.toString());
            sv.post(() -> sv.fullScroll(ScrollView.FOCUS_DOWN));
        };

        LinearLayout bottomBar = new LinearLayout(a);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 32)));
        ((LinearLayout.LayoutParams) bottomBar.getLayoutParams()).topMargin = dp(a, 10);

        Button copyAllBtn = createActionBtn(a, "📋 复制全部", "#1E88E5", "#FFFFFF");
        Button refreshBtn = createActionBtn(a, "↻ 刷新", "#00897B", "#FFFFFF");
        Button clearLogBtn = createActionBtn(a, "🗑️ 清空日志", "#546E7A", "#FFFFFF");
        Button closeDialogBtn = createActionBtn(a, "✕ 关闭", "#37474F", "#FFFFFF");

        bottomBar.addView(copyAllBtn);
        bottomBar.addView(refreshBtn);
        bottomBar.addView(clearLogBtn);
        bottomBar.addView(closeDialogBtn);
        root.addView(bottomBar);

        copyAllBtn.setOnClickListener(v -> {
            String text = tv.getText().toString();
            if (text.isEmpty() || text.startsWith("⚠️")) {
                Toast.makeText(a, "暂无可复制的内容", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("service_log", text));
                    Toast.makeText(a, "✅ 已复制 " + text.length() + " 字符到剪贴板", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(a, "复制失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        refreshBtn.setOnClickListener(v -> {
            refreshAction.run();
            Toast.makeText(a, "已刷新最新日志", Toast.LENGTH_SHORT).show();
        });

        clearLogBtn.setOnClickListener(v -> {
            new AlertDialog.Builder(a)
                    .setTitle("提示")
                    .setMessage("确定要清空该日志文件吗？")
                    .setPositiveButton("确定清空", (d, w) -> {
                        if (f.exists()) f.delete();
                        refreshAction.run();
                        Toast.makeText(a, "日志已清空", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        closeDialogBtn.setOnClickListener(v -> dialog.dismiss());

        int screenW = a.getResources().getDisplayMetrics().widthPixels;
        int cardW = (int) (screenW * 0.92f);

        FrameLayout wrapper = new FrameLayout(a);
        wrapper.addView(root, new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        dialog.setContentView(wrapper, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.argb(120, 0, 0, 15)));
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        dialog.show();
        refreshAction.run();
    }

    public static void executeRawCommand(Activity activity, String rawShell, Runnable onSuccess) {
        sendSilentWsCommand(rawShell);
        try {
            PureTermuxSpider.sendCommandToTerminal(rawShell);
        } catch (Throwable ignored) {}

        if (activity != null) {
            activity.runOnUiThread(() -> {
                if (onSuccess != null) onSuccess.run();
            });
        }
    }

    private static void sendSilentWsCommand(String rawShell) {
        try {
            String fullShell = rawShell;
            String b64 = Base64.encodeToString(fullShell.getBytes(), Base64.NO_WRAP);
            // 关键升级：通过 ( ... ) >/dev/null 2>&1 & 彻底脱钩后台运行，彻底杜绝 WebSocket 中途断开导致命令被连带掐死
            String sendPayload = "0(echo " + b64 + " | base64 -d | sh) >/dev/null 2>&1 &\r";

            Request request = new Request.Builder()
                    .url(TTYD_WS_URL)
                    .header("Origin", "http://127.0.0.1:7681")
                    .header("Host", "127.0.0.1:7681")
                    .header("Sec-WebSocket-Protocol", "tty")
                    .build();

            okHttpClient.newWebSocket(request, new WebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    webSocket.send(sendPayload);
                    // 保持连接 1200ms，确保数据帧完整送达 ttyd
                    serviceHandler.postDelayed(() -> {
                        try {
                            webSocket.close(1000, "Done");
                        } catch (Exception ignored) {}
                    }, 1200);
                }
            });
        } catch (Exception ignored) {}
    }

    private static Button createActionBtn(Activity a, String text, String bgColor, String textColor) {
        Button btn = new Button(a);
        btn.setText(text);
        btn.setTextColor(Color.parseColor(textColor));
        btn.setTextSize(10);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setAllCaps(false);
        btn.setBackground(makeRoundBg(dp(a, 6), Color.parseColor(bgColor), 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        lp.rightMargin = dp(a, 4);
        btn.setLayoutParams(lp);
        return btn;
    }

    private static GradientDrawable makeRoundBg(int radius, int fillColor, int strokeWidth, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(radius);
        g.setColor(fillColor);
        if (strokeWidth > 0 && strokeColor != 0) g.setStroke(strokeWidth, strokeColor);
        return g;
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}