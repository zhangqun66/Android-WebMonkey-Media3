package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import at.pardus.android.webview.gm.model.Script;
import at.pardus.android.webview.gm.store.ScriptStore;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Button;
import android.widget.ListView;
import android.widget.Toast;
import android.view.View;
import android.widget.AdapterView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 浏览器插件（油猴用户脚本）管理：browser-plugin-fix1。
 * 底层就是已有的 GM 脚本库（ScriptStore），这里补一个中文入口：
 * 列表/开关/删除/看源码/编辑，安装支持 URL、本地文件、粘贴代码，
 * 安装前先确认名称与匹配范围。原生划词/整页翻译在 BrowserTranslate，
 * 不再预置内置划词翻译插件（browser-plugin-fix2）。
 */
public class BrowserPlugins {

  public static final int REQUEST_CODE_PLUGIN_FILE = 7201;

  private static final String PREF_BUILTIN_REMOVED = "browser_plugin_builtin_removed_v1";
  private static final String PREF_INCOGNITO = "browser_plugin_incognito";

  private static final String BUILTIN_NAME = "划词翻译（内置）";
  private static final String BUILTIN_NAMESPACE = "webmonkey.builtin";

  /** 无痕标签是否运行插件（默认关，插件页里可开）。 */
  public static boolean runInIncognito(android.content.Context context) {
    try {
      return SettingsUtils.getPrefs(context).getBoolean(PREF_INCOGNITO, false);
    } catch (Throwable ignored) {
      return false;
    }
  }

  /**
   * browser-plugin-fix2：内置划词翻译插件与原生划词翻译重复且常报网络问题，
   * 已移除预置与自动开启。升级后一次性删除已装机的内置脚本
   * （按名称 + namespace 标记识别），用户自装脚本不动。
   * 方法名保留 ensureBuiltin，调用点（启动/插件页）不变。
   */
  public static void ensureBuiltin(BrowserActivity_Base activity, ScriptStore store) {
    try {
      SharedPreferences prefs = SettingsUtils.getPrefs(activity);
      if (prefs.getBoolean(PREF_BUILTIN_REMOVED, false)) return;
      Script[] scripts = store.getAll();
      int removed = 0;
      if (scripts != null) {
        for (int i = 0; i < scripts.length; i++) {
          Script script = scripts[i];
          if (script != null
              && BUILTIN_NAME.equals(script.getName())
              && BUILTIN_NAMESPACE.equals(script.getNamespace())) {
            store.delete(script);
            removed++;
          }
        }
      }
      prefs.edit().putBoolean(PREF_BUILTIN_REMOVED, true).apply();
      SpiderLog.log("browser-plugin-fix2 builtin translate removed count=" + removed);
    } catch (Throwable e) {
      SpiderLog.log("browser-plugin-fix2 builtin remove fail: " + e);
    }
  }

  public static void show(final BrowserActivity_Base activity) {
    final ScriptStore store = activity.getPluginScriptStore();
    if (store == null) {
      Toast.makeText(activity, "插件库还没准备好", Toast.LENGTH_SHORT).show();
      return;
    }
    ensureBuiltin(activity, store);
    Script[] scripts = store.getAll();
    if (scripts == null) scripts = new Script[0];
    showList(activity, store, scripts, null);
  }

  private static void showList(final BrowserActivity_Base activity,
                               final ScriptStore store, Script[] scripts,
                               final String keyword) {
    java.util.ArrayList<Script> filtered = new java.util.ArrayList<Script>();
    for (int i = 0; i < scripts.length; i++) {
      if (keyword == null || keyword.length() == 0
          || (scripts[i].getName() != null
              && scripts[i].getName().toLowerCase(java.util.Locale.US)
                  .contains(keyword.toLowerCase(java.util.Locale.US)))) {
        filtered.add(scripts[i]);
      }
    }
    final Script[] list = filtered.toArray(new Script[filtered.size()]);
    // browser-plugin-fix5：列表行右侧直接放「删除」按钮，不再藏进二级弹窗最后一项。
    SpiderLog.log("browser-plugin-fix5 list shown count=" + list.length
        + " delete entry visible");
    final SpiderTheme theme = SpiderTheme.load(activity);
    int pad = dpPx(activity, 16);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(theme.bg);
    root.setPadding(pad, dpPx(activity, 8), pad, dpPx(activity, 8));
    final AlertDialog[] holder = new AlertDialog[1];
    String[] headers = new String[] {
        "插件库（Greasy Fork / OpenUserJS）▸",
        "搜索已装插件" + (keyword == null ? "" : "：" + keyword),
        "备份：导出 / 导入全部脚本",
        "无痕标签运行插件：" + (runInIncognito(activity) ? "开" : "关（默认）")
    };
    for (int i = 0; i < headers.length; i++) {
      final int which = i;
      TextView tv = new TextView(activity);
      tv.setText(headers[i]);
      tv.setTextSize(16);
      tv.setTextColor(theme.text);
      tv.setPadding(0, dpPx(activity, 12), 0, dpPx(activity, 12));
      tv.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          if (which == 0) {
            showLibrary(activity, store);
          } else if (which == 1) {
            promptText(activity, "搜索已装插件", "输入名称关键词", false,
                new TextCallback() {
                  @Override
                  public void onText(String text) {
                    Script[] all = store.getAll();
                    showList(activity, store,
                        all == null ? new Script[0] : all, text.trim());
                  }
                });
          } else if (which == 2) {
            showBackup(activity, store);
          } else {
            boolean now = !runInIncognito(activity);
            SettingsUtils.getPrefs(activity).edit()
                .putBoolean(PREF_INCOGNITO, now).apply();
            SpiderLog.log("browser-plugin-fix1 incognito plugins=" + now);
            Toast.makeText(activity,
                "无痕标签运行插件已" + (now ? "开启" : "关闭") + "，新页面生效",
                Toast.LENGTH_SHORT).show();
            show(activity);
          }
        }
      });
      root.addView(tv);
    }
    if (list.length == 0) {
      TextView tvEmpty = new TextView(activity);
      tvEmpty.setText("暂无已装插件");
      tvEmpty.setTextSize(14);
      tvEmpty.setTextColor(theme.textSub);
      tvEmpty.setPadding(0, dpPx(activity, 12), 0, dpPx(activity, 12));
      root.addView(tvEmpty);
    }
    for (int i = 0; i < list.length; i++) {
      final Script script = list[i];
      LinearLayout row = new LinearLayout(activity);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setGravity(android.view.Gravity.CENTER_VERTICAL);
      row.setPadding(0, dpPx(activity, 8), 0, dpPx(activity, 8));
      StringBuilder sb = new StringBuilder();
      sb.append(script.isEnabled() ? "● " : "○ ");
      sb.append(script.getName());
      if (script.getVersion() != null && script.getVersion().length() > 0) {
        sb.append("  v").append(script.getVersion());
      }
      sb.append("\n").append(sourceSummary(script));
      sb.append("\n").append(matchSummary(script));
      TextView tv = new TextView(activity);
      tv.setText(sb.toString());
      tv.setTextSize(15);
      tv.setTextColor(theme.text);
      LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
          0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
      row.addView(tv, tvLp);
      TextView tvDelete = new TextView(activity);
      tvDelete.setText("删除");
      tvDelete.setTextSize(15);
      tvDelete.setTextColor(deleteColor(theme));
      tvDelete.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      tvDelete.setPadding(dpPx(activity, 16), dpPx(activity, 12),
          dpPx(activity, 4), dpPx(activity, 12));
      tvDelete.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          confirmDelete(activity, store, script);
        }
      });
      row.addView(tvDelete);
      row.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          showActions(activity, store, script);
        }
      });
      row.setOnLongClickListener(new View.OnLongClickListener() {
        @Override
        public boolean onLongClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          confirmDelete(activity, store, script);
          return true;
        }
      });
      root.addView(row);
    }
    ScrollView sv = new ScrollView(activity);
    sv.addView(root);
    holder[0] = new ThemedBuilder(activity)
        .setTitle("插件管理（" + list.length + "）")
        .setView(sv)
        .setPositiveButton("安装插件", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            showInstall(activity, store);
          }
        })
        .setNegativeButton("关闭", null)
        .show();
  }

  private static String matchSummary(Script s) {
    StringBuilder sb = new StringBuilder();
    appendPatterns(sb, s.getMatch());
    appendPatterns(sb, s.getInclude());
    return sb.length() == 0 ? "匹配：所有页面" : "匹配：" + sb.toString();
  }

  private static void appendPatterns(StringBuilder sb, String[] patterns) {
    if (patterns == null) return;
    for (String p : patterns) {
      if (p == null || p.length() == 0) continue;
      if (sb.length() > 0) sb.append("、");
      sb.append(p.length() > 40 ? p.substring(0, 40) + "…" : p);
      if (sb.length() > 90) return;
    }
  }

  private static void showActions(final BrowserActivity_Base activity,
                                  final ScriptStore store, final Script script) {
    // browser-plugin-fix5：原 setMessage + setItems 同用时长说明把列表挤出屏外，
    // 「删除」又在最后一项，用户看不见。改自定义视图：说明在上，操作行在下，
    // 「删除」第二行红色粗体，长按/列表行按钮也可直达。
    SpiderLog.log("browser-plugin-fix5 actions shown " + script.getName());
    final SpiderTheme theme = SpiderTheme.load(activity);
    int pad = dpPx(activity, 16);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(theme.bg);
    root.setPadding(pad, dpPx(activity, 8), pad, dpPx(activity, 8));
    TextView tvSummary = new TextView(activity);
    tvSummary.setText(sourceSummary(script) + "\n" + matchSummary(script)
        + (script.getDescription() == null || script.getDescription().length() == 0
            ? "" : "\n" + script.getDescription()));
    tvSummary.setTextSize(13);
    tvSummary.setTextColor(theme.textSub);
    tvSummary.setPadding(0, dpPx(activity, 4), 0, dpPx(activity, 8));
    root.addView(tvSummary);
    final String[] actions = new String[] {
        script.isEnabled() ? "禁用" : "启用",
        "删除",
        "查看源码",
        "编辑",
        "检查更新",
        "导出此脚本（剪贴板）"
    };
    final AlertDialog[] holder = new AlertDialog[1];
    for (int i = 0; i < actions.length; i++) {
      final int which = i;
      TextView tv = new TextView(activity);
      tv.setText(actions[i]);
      tv.setTextSize(16);
      if (which == 1) {
        tv.setTextColor(deleteColor(theme));
        tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
      } else {
        tv.setTextColor(theme.text);
      }
      tv.setPadding(0, dpPx(activity, 12), 0, dpPx(activity, 12));
      tv.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          if (which == 0) {
            if (script.isEnabled()) store.disable(script);
            else store.enable(script);
            SpiderLog.log("browser-plugin-fix1 toggle " + script.getName()
                + " enabled=" + !script.isEnabled());
            Toast.makeText(activity, "已" + (script.isEnabled() ? "禁用" : "启用")
                + "，新页面生效", Toast.LENGTH_SHORT).show();
            show(activity);
          } else if (which == 1) {
            confirmDelete(activity, store, script);
          } else if (which == 2) {
            showSource(activity, script);
          } else if (which == 3) {
            activity.openScriptEditor(script);
          } else if (which == 4) {
            checkUpdate(activity, store, script);
          } else {
            copyToClipboard(activity, script.getContent());
            Toast.makeText(activity, "脚本已复制到剪贴板", Toast.LENGTH_SHORT).show();
          }
        }
      });
      root.addView(tv);
    }
    ScrollView sv = new ScrollView(activity);
    sv.addView(root);
    holder[0] = new ThemedBuilder(activity)
        .setTitle(script.getName())
        .setView(sv)
        .setNegativeButton("返回", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            show(activity);
          }
        })
        .show();
  }

  /** browser-plugin-fix5：删除二次确认，列表行按钮/长按/操作弹窗共用。 */
  private static void confirmDelete(final BrowserActivity_Base activity,
                                    final ScriptStore store, final Script script) {
    new ThemedBuilder(activity)
        .setTitle("删除插件")
        .setMessage("确定删除「" + script.getName() + "」？")
        .setPositiveButton("删除", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface d, int w) {
            store.delete(script);
            SpiderLog.log("browser-plugin-fix5 deleted " + script.getName());
            Toast.makeText(activity, "已删除「" + script.getName() + "」",
                Toast.LENGTH_SHORT).show();
            show(activity);
          }
        })
        .setNegativeButton("取消", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface d, int w) {
            show(activity);
          }
        })
        .show();
  }

  private static void showSource(BrowserActivity_Base activity, Script script) {
    SpiderTheme theme = SpiderTheme.load(activity);
    TextView tv = new TextView(activity);
    tv.setText(script.getContent());
    tv.setTextColor(theme.text);
    tv.setBackgroundColor(theme.bg);
    tv.setTextSize(12);
    tv.setTextIsSelectable(true);
    int p = (int) (16 * activity.getResources().getDisplayMetrics().density + 0.5f);
    tv.setPadding(p, p, p, p);
    ScrollView sv = new ScrollView(activity);
    sv.addView(tv);
    new ThemedBuilder(activity)
        .setTitle(script.getName())
        .setView(sv)
        .setPositiveButton("关闭", null)
        .show();
  }

  private static void showInstall(final BrowserActivity_Base activity,
                                  final ScriptStore store) {
    String[] ways = new String[] {"粘贴脚本 URL", "选择本地 .user.js 文件", "粘贴代码"};
    showChoice(activity, "安装插件", ways, "取消",
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (which == 0) {
              promptText(activity, "粘贴脚本 URL", "https://…/xxx.user.js", false,
                  new TextCallback() {
                    @Override
                    public void onText(String text) {
                      downloadAndConfirm(activity, store, text.trim());
                    }
                  });
            } else if (which == 1) {
              try {
                Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                in.addCategory(Intent.CATEGORY_OPENABLE);
                in.setType("*/*");
                activity.startActivityForResult(in, REQUEST_CODE_PLUGIN_FILE);
              } catch (Throwable e) {
                Toast.makeText(activity, "打不开文件选择", Toast.LENGTH_SHORT).show();
              }
            } else {
              promptText(activity, "粘贴插件代码", "// ==UserScript== …", true,
                  new TextCallback() {
                    @Override
                    public void onText(String text) {
                      confirmInstall(activity, store, text, null);
                    }
                  });
            }
          }
        }, null);
  }

  private interface TextCallback {
    void onText(String text);
  }

  private static void promptText(final BrowserActivity_Base activity, String title,
                                 String hint, boolean multiline,
                                 final TextCallback callback) {
    SpiderTheme theme = SpiderTheme.load(activity);
    final EditText et = new EditText(activity);
    et.setHint(hint);
    et.setTextColor(theme.text);
    et.setHintTextColor(theme.textSub);
    et.setBackground(SpiderTheme.roundedStroke(
        activity, theme.inputBg, theme.border, 12));
    et.setPadding(dpPx(activity, 14), dpPx(activity, 12),
        dpPx(activity, 14), dpPx(activity, 12));
    if (multiline) {
      et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
      et.setMinLines(6);
      et.setGravity(android.view.Gravity.TOP);
    } else {
      et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
      et.setSingleLine(true);
    }
    new ThemedBuilder(activity)
        .setTitle(title)
        .setView(wrapPadded(activity, theme, et))
        .setPositiveButton("下一步", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            String text = et.getText() == null ? "" : et.getText().toString();
            if (text.trim().length() == 0) {
              Toast.makeText(activity, "内容为空", Toast.LENGTH_SHORT).show();
              return;
            }
            callback.onText(text);
          }
        })
        .setNegativeButton("取消", null)
        .show();
  }

  private static void downloadAndConfirm(final BrowserActivity_Base activity,
                                         final ScriptStore store, final String url) {
    Toast.makeText(activity, "正在下载插件…", Toast.LENGTH_SHORT).show();
    new Thread(new Runnable() {
      @Override
      public void run() {
        String code = null;
        String error = null;
        HttpURLConnection conn = null;
        try {
          conn = (HttpURLConnection) new URL(url).openConnection();
          conn.setConnectTimeout(15000);
          conn.setReadTimeout(30000);
          conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile)");
          int status = conn.getResponseCode();
          if (status < 200 || status >= 300) {
            error = "下载失败 HTTP " + status;
          } else {
            code = readAll(conn.getInputStream());
          }
        } catch (Throwable e) {
          error = "下载失败：" + e.getMessage();
        } finally {
          if (conn != null) conn.disconnect();
        }
        final String finalCode = code;
        final String finalError = error;
        activity.runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (finalCode == null) {
              Toast.makeText(activity, finalError, Toast.LENGTH_LONG).show();
            } else {
              confirmInstall(activity, store, finalCode, url);
            }
          }
        });
      }
    }).start();
  }

  /** 本地文件选择结果（BrowserActivity_Base.onActivityResult 转发）。 */
  public static boolean onFileResult(final BrowserActivity_Base activity,
                                     int requestCode, int resultCode, Intent data) {
    if (requestCode != REQUEST_CODE_PLUGIN_FILE) return false;
    if (resultCode != android.app.Activity.RESULT_OK || data == null
        || data.getData() == null) {
      return true;
    }
    final Uri uri = data.getData();
    final ScriptStore store = activity.getPluginScriptStore();
    if (store == null) return true;
    new Thread(new Runnable() {
      @Override
      public void run() {
        String code = null;
        try {
          InputStream in = activity.getContentResolver().openInputStream(uri);
          if (in != null) {
            code = readAll(in);
            in.close();
          }
        } catch (Throwable ignored) {}
        final String finalCode = code;
        activity.runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (finalCode == null || finalCode.trim().length() == 0) {
              Toast.makeText(activity, "读不到这个文件", Toast.LENGTH_LONG).show();
            } else {
              confirmInstall(activity, store, finalCode, null);
            }
          }
        });
      }
    }).start();
    return true;
  }

  private static String readAll(InputStream in) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    int n;
    while ((n = in.read(buf)) > 0) {
      out.write(buf, 0, n);
      if (out.size() > 4 * 1024 * 1024) break;
    }
    return new String(out.toByteArray(), "UTF-8");
  }

  /** 安装前确认：名称/版本/匹配范围，用户点头才入库。 */
  private static void confirmInstall(final BrowserActivity_Base activity,
                                     final ScriptStore store,
                                     String code, String url) {
    final Script script;
    try {
      script = Script.parse(code, url);
    } catch (Throwable e) {
      Toast.makeText(activity, "插件解析失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
      return;
    }
    if (script == null || script.getName() == null) {
      Toast.makeText(activity, "这不是有效的用户脚本（缺 ==UserScript== 头）",
          Toast.LENGTH_LONG).show();
      return;
    }
    boolean exists = store.get(script) != null;
    StringBuilder msg = new StringBuilder();
    msg.append("名称：").append(script.getName()).append("\n");
    if (script.getVersion() != null && script.getVersion().length() > 0) {
      msg.append("版本：").append(script.getVersion()).append("\n");
    }
    msg.append(matchSummary(script)).append("\n");
    String grants = grantSummary(code);
    if (grants.length() > 0) msg.append("权限：").append(grants).append("\n");
    if (url != null && url.length() > 0) msg.append("来源：").append(url).append("\n");
    if (script.getDescription() != null && script.getDescription().length() > 0) {
      msg.append(script.getDescription()).append("\n");
    }
    if (exists) msg.append("已装同名插件，安装将覆盖。\n");
    msg.append("插件能在匹配页面运行脚本，只装可信来源。");
    new ThemedBuilder(activity)
        .setTitle("确认安装插件")
        .setMessage(msg.toString())
        .setPositiveButton("安装", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            store.add(script);
            SpiderLog.log("browser-plugin-fix1 installed " + script.getName());
            Toast.makeText(activity, "已安装「" + script.getName() + "」，新页面生效",
                Toast.LENGTH_SHORT).show();
            show(activity);
          }
        })
        .setNegativeButton("取消", null)
        .show();
  }

  // ===== browser-plugin-fix3：插件库 + 管理补齐 =====

  // ===== browser-plugin-fix4：原生插件库浏览界面 =====
  // 界面窗体与浏览器设置/历史页同一套 SpiderTheme：主题底色、
  // 顶栏（‹ 返回 accent + 20sp 粗标题）、胶囊搜索框、chip 切换、
  // 卡片行（card 底 + border + 12dp 圆角 + 涟漪），不自创格式。

  private static int dpPx(Context ctx, int v) {
    return Math.round(v * ctx.getResources().getDisplayMetrics().density);
  }

  /**
   * browser-plugin-fix7：窗体形状/标题/按钮仍是翻译弹窗同款原生
   * AlertDialog，但窗体底色必须跟 SpiderTheme 走。原先 styleDialog
   * 是空的：10/11 主题是深色白字，系统弹窗却是浅底，白字落在
   * 浅底上看不清（对比度约 1:1）。刷主题底后主字 13-20:1、
   * 次要字 4.9-8.5:1、按钮 accent 4.9-14.3:1（11 主题实算）。
   * 须在 dialog.show() 之后调用，按钮/标题/正文才已创建。
   */
  private static void styleDialog(final BrowserActivity_Base activity,
                                  final AlertDialog dialog) {
    try {
      SpiderTheme theme = SpiderTheme.load(activity);
      if (dialog.getWindow() != null) {
        dialog.getWindow().setBackgroundDrawable(
            SpiderTheme.rounded(activity, theme.bg, 16));
      }
      int titleId = activity.getResources().getIdentifier(
          "alertTitle", "id", "android");
      View title = titleId == 0 ? null : dialog.findViewById(titleId);
      if (title instanceof TextView) {
        ((TextView) title).setTextColor(theme.text);
      }
      View message = dialog.findViewById(android.R.id.message);
      if (message instanceof TextView) {
        ((TextView) message).setTextColor(theme.text);
      }
      int[] which = new int[] {AlertDialog.BUTTON_POSITIVE,
          AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL};
      for (int i = 0; i < which.length; i++) {
        Button b = dialog.getButton(which[i]);
        if (b != null) b.setTextColor(theme.accent);
      }
      SpiderLog.log("browser-plugin-fix7 dialog styled dark="
          + theme.isDark());
    } catch (Throwable ignored) {}
  }

  /** 删除红：深色主题用亮红（4.9-7.2:1），浅色用深红（4.7:1）。 */
  private static int deleteColor(SpiderTheme theme) {
    return theme.isDark() ? 0xFFFF6B6B : 0xFFD32F2F;
  }

  /** 输入框外包一层主题底 + 内边距，避免贴边。 */
  private static View wrapPadded(BrowserActivity_Base activity,
                                 SpiderTheme theme, View inner) {
    LinearLayout wrap = new LinearLayout(activity);
    wrap.setOrientation(LinearLayout.VERTICAL);
    wrap.setBackgroundColor(theme.bg);
    int pad = dpPx(activity, 16);
    wrap.setPadding(pad, dpPx(activity, 8), pad, dpPx(activity, 8));
    wrap.addView(inner, new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT));
    return wrap;
  }

  /**
   * browser-plugin-fix7：替代 setItems——系统列表行是系统文字色，
   * 刷了主题底后深色主题下黑字落在深底上同样看不清。改自定义行，
   * 文字色与管理列表一致。
   */
  private static void showChoice(final BrowserActivity_Base activity,
                                 String title, final String[] items,
                                 String negativeLabel,
                                 final DialogInterface.OnClickListener listener,
                                 final DialogInterface.OnClickListener negative) {
    SpiderTheme theme = SpiderTheme.load(activity);
    int pad = dpPx(activity, 16);
    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(theme.bg);
    root.setPadding(pad, dpPx(activity, 8), pad, dpPx(activity, 8));
    final AlertDialog[] holder = new AlertDialog[1];
    for (int i = 0; i < items.length; i++) {
      final int which = i;
      TextView tv = new TextView(activity);
      tv.setText(items[i]);
      tv.setTextSize(16);
      tv.setTextColor(theme.text);
      tv.setPadding(0, dpPx(activity, 12), 0, dpPx(activity, 12));
      tv.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          if (holder[0] != null) holder[0].dismiss();
          listener.onClick(holder[0], which);
        }
      });
      root.addView(tv);
    }
    ScrollView sv = new ScrollView(activity);
    sv.addView(root);
    holder[0] = new ThemedBuilder(activity)
        .setTitle(title)
        .setView(sv)
        .setNegativeButton(negativeLabel, negative)
        .show();
  }

  private static class ThemedBuilder extends AlertDialog.Builder {
    private final BrowserActivity_Base activity;
    ThemedBuilder(BrowserActivity_Base activity) {
      super(activity);
      this.activity = activity;
    }
    @Override
    public AlertDialog show() {
      AlertDialog dialog = create();
      dialog.show();
      styleDialog(activity, dialog);
      return dialog;
    }
  }

  private static AlertDialog themedDialog(BrowserActivity_Base activity,
                                          AlertDialog.Builder builder) {
    AlertDialog dialog = builder.create();
    dialog.show();
    styleDialog(activity, dialog);
    return dialog;
  }

  private static class LibItem {
    String name;
    String desc;
    String version;
    String meta;
    String codeUrl;
    String pageUrl;
  }

  private static class LibState {
    int source; // 0=Greasy Fork 1=OpenUserJS
    String query = "";
    int page = 1;
    boolean loading;
    boolean ended;
    final java.util.ArrayList<LibItem> items = new java.util.ArrayList<LibItem>();
  }

  private static void showLibrary(final BrowserActivity_Base activity,
                                  final ScriptStore store) {
    final SpiderTheme theme = SpiderTheme.load(activity);
    final LibState state = new LibState();
    int pad = dpPx(activity, 16);

    LinearLayout root = new LinearLayout(activity);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(theme.bg);
    root.setPadding(pad, pad, pad, 0);

    final TextView tvCount = new TextView(activity);
    tvCount.setTextSize(13);
    tvCount.setTextColor(theme.textSub);

    // 搜索框：胶囊（与历史页一致）
    final EditText etSearch = new EditText(activity);
    etSearch.setHint("搜索插件，如 adblock / 下载 / 翻译");
    etSearch.setSingleLine(true);
    etSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
    etSearch.setTextSize(15);
    etSearch.setTextColor(theme.text);
    etSearch.setHintTextColor(theme.textSub);
    etSearch.setBackground(SpiderTheme.roundedStroke(
        activity, theme.inputBg, theme.border, 20));
    etSearch.setPadding(dpPx(activity, 16), dpPx(activity, 12),
        dpPx(activity, 16), dpPx(activity, 12));
    LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT);
    searchLp.setMargins(0, dpPx(activity, 12), 0, 0);
    etSearch.setLayoutParams(searchLp);
    root.addView(etSearch);

    // 库切换 chip + 网页版
    LinearLayout chipRow = new LinearLayout(activity);
    chipRow.setOrientation(LinearLayout.HORIZONTAL);
    chipRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams chipRowLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT);
    chipRowLp.setMargins(0, dpPx(activity, 12), 0, 0);
    chipRow.setLayoutParams(chipRowLp);
    final TextView chipGf = libChip(activity, theme, "Greasy Fork");
    final TextView chipOu = libChip(activity, theme, "OpenUserJS");
    final TextView tvWeb = new TextView(activity);
    tvWeb.setText("网页版");
    tvWeb.setTextSize(14);
    tvWeb.setTextColor(theme.accent);
    tvWeb.setPadding(dpPx(activity, 16), dpPx(activity, 8), 0, dpPx(activity, 8));
    tvWeb.setForeground(SpiderTheme.ripple(activity, true));
    chipRow.addView(chipGf);
    chipRow.addView(chipOu);
    LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    TextView spacer = new TextView(activity);
    spacer.setLayoutParams(webLp);
    chipRow.addView(spacer);
    chipRow.addView(tvWeb);
    root.addView(chipRow);

    final TextView tvStatus = new TextView(activity);
    tvStatus.setTextSize(12);
    tvStatus.setTextColor(theme.textSub);
    LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT);
    statusLp.setMargins(0, dpPx(activity, 8), 0, 0);
    tvStatus.setLayoutParams(statusLp);
    root.addView(tvStatus);

    final ListView listView = new ListView(activity);
    listView.setDivider(new android.graphics.drawable.ColorDrawable(0));
    listView.setDividerHeight(dpPx(activity, 8));
    listView.setSelector(android.R.color.transparent);
    LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, dpPx(activity, 420));
    lvLp.setMargins(0, dpPx(activity, 12), 0, 0);
    listView.setLayoutParams(lvLp);
    root.addView(listView);

    final TextView tvMore = new TextView(activity);
    tvMore.setText("加载更多");
    tvMore.setTextSize(15);
    tvMore.setGravity(android.view.Gravity.CENTER);
    tvMore.setTextColor(theme.accentText);
    tvMore.setBackground(SpiderTheme.btnPrimary(activity, theme));
    tvMore.setForeground(SpiderTheme.ripple(activity, true));
    tvMore.setPadding(0, dpPx(activity, 12), 0, dpPx(activity, 12));
    LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT);
    moreLp.setMargins(0, dpPx(activity, 12), 0, 0);
    tvMore.setLayoutParams(moreLp);
    root.addView(tvMore);

    final LibAdapter adapter = new LibAdapter(activity, theme, store, state);
    listView.setAdapter(adapter);

    final AlertDialog dialog = new ThemedBuilder(activity)
        .setTitle("插件库")
        .setView(root)
        .setNegativeButton("返回", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface d, int which) {
            show(activity);
          }
        })
        .create();
    final Runnable refreshChips = new Runnable() {
      @Override
      public void run() {
        paintChip(activity, theme, chipGf, state.source == 0);
        paintChip(activity, theme, chipOu, state.source == 1);
        tvCount.setText(state.items.size() > 0 ? state.items.size() + " 个" : "");
      }
    };

    final Runnable loadPage = new Runnable() {
      @Override
      public void run() {
        loadLibraryPage(activity, store, state, adapter, tvStatus, tvMore,
            refreshChips);
      }
    };

    etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
      @Override
      public boolean onEditorAction(TextView v, int actionId,
                                    android.view.KeyEvent event) {
        state.query = etSearch.getText() == null
            ? "" : etSearch.getText().toString().trim();
        state.page = 1;
        state.ended = false;
        state.items.clear();
        adapter.notifyDataSetChanged();
        refreshChips.run();
        loadPage.run();
        return true;
      }
    });
    chipGf.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        if (state.source == 0) return;
        state.source = 0;
        state.page = 1;
        state.ended = false;
        state.items.clear();
        adapter.notifyDataSetChanged();
        refreshChips.run();
        loadPage.run();
      }
    });
    chipOu.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        if (state.source == 1) return;
        state.source = 1;
        state.page = 1;
        state.ended = false;
        state.items.clear();
        adapter.notifyDataSetChanged();
        refreshChips.run();
        loadPage.run();
      }
    });
    tvWeb.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        String url = state.source == 0
            ? "https://greasyfork.org/zh-CN/scripts"
            : "https://openuserjs.org/?orderBy=installs&orderDir=desc";
        SpiderLog.log("browser-plugin-fix4 library web open " + url);
        dialog.dismiss();
        activity.openNewTab(url, true);
      }
    });
    tvMore.setOnClickListener(new View.OnClickListener() {
      @Override
      public void onClick(View v) {
        if (state.loading) return;
        if (state.ended) {
          Toast.makeText(activity, "没有更多了", Toast.LENGTH_SHORT).show();
          return;
        }
        state.page++;
        loadPage.run();
      }
    });
    listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
      @Override
      public void onItemClick(AdapterView<?> parent, View view,
                              int position, long id) {
        if (position < 0 || position >= state.items.size()) return;
        showLibraryDetail(activity, store, state.items.get(position),
            new Runnable() {
              @Override
              public void run() {
                adapter.notifyDataSetChanged();
              }
            });
      }
    });

    dialog.show();
    styleDialog(activity, dialog);
    refreshChips.run();
    SpiderLog.log("browser-plugin-fix4 library ui open");
    loadPage.run();
  }

  private static TextView libChip(BrowserActivity_Base activity,
                                  SpiderTheme theme, String text) {
    TextView chip = new TextView(activity);
    chip.setText(text);
    chip.setTextSize(14);
    chip.setGravity(android.view.Gravity.CENTER);
    chip.setPadding(dpPx(activity, 16), dpPx(activity, 8),
        dpPx(activity, 16), dpPx(activity, 8));
    chip.setForeground(SpiderTheme.ripple(activity, true));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT);
    lp.setMargins(0, 0, dpPx(activity, 8), 0);
    chip.setLayoutParams(lp);
    return chip;
  }

  private static void paintChip(BrowserActivity_Base activity,
                                SpiderTheme theme, TextView chip, boolean on) {
    chip.setBackground(on ? SpiderTheme.chipOn(activity, theme)
        : SpiderTheme.chipOff(activity, theme));
    chip.setTextColor(on ? theme.accentText : theme.text);
  }

  /** 卡片行与历史页一致：card 底 + border + 12dp 圆角 + 涟漪。 */
  private static class LibAdapter extends android.widget.BaseAdapter {
    private final BrowserActivity_Base activity;
    private final SpiderTheme theme;
    private final ScriptStore store;
    private final LibState state;

    LibAdapter(BrowserActivity_Base activity, SpiderTheme theme,
               ScriptStore store, LibState state) {
      this.activity = activity;
      this.theme = theme;
      this.store = store;
      this.state = state;
    }

    @Override public int getCount() { return state.items.size(); }
    @Override public Object getItem(int position) { return state.items.get(position); }
    @Override public long getItemId(int position) { return position; }

    @Override
    public View getView(int position, View convertView, android.view.ViewGroup parent) {
      LinearLayout row;
      TextView tvName;
      TextView tvDesc;
      TextView tvMeta;
      if (convertView instanceof LinearLayout) {
        row = (LinearLayout) convertView;
        tvName = (TextView) row.getChildAt(0);
        tvDesc = (TextView) row.getChildAt(1);
        tvMeta = (TextView) row.getChildAt(2);
      } else {
        row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackground(SpiderTheme.card(activity, theme, 12));
        row.setForeground(SpiderTheme.ripple(activity, true));
        int p = dpPx(activity, 14);
        row.setPadding(p, p, p, p);
        tvName = new TextView(activity);
        tvName.setTextSize(16);
        tvName.setTextColor(theme.text);
        tvName.getPaint().setFakeBoldText(true);
        tvName.setSingleLine(true);
        tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(tvName);
        tvDesc = new TextView(activity);
        tvDesc.setTextSize(13);
        tvDesc.setTextColor(theme.textSub);
        tvDesc.setMaxLines(2);
        tvDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dpPx(activity, 4), 0, 0);
        tvDesc.setLayoutParams(descLp);
        row.addView(tvDesc);
        tvMeta = new TextView(activity);
        tvMeta.setTextSize(12);
        tvMeta.setTextColor(theme.textSub);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        metaLp.setMargins(0, dpPx(activity, 2), 0, 0);
        tvMeta.setLayoutParams(metaLp);
        row.addView(tvMeta);
      }
      LibItem item = state.items.get(position);
      String installed = installedVersion(store, item);
      tvName.setText(item.name
          + (installed == null ? ""
              : installed.equals(item.version) ? "  ✓已安装" : "  可更新"));
      tvDesc.setText(item.desc == null ? "" : item.desc);
      tvMeta.setText(item.meta == null ? "" : item.meta);
      return row;
    }
  }

  /** 已装同名/同来源脚本的版本，没装返回 null。 */
  private static String installedVersion(ScriptStore store, LibItem item) {
    try {
      Script[] scripts = store.getAll();
      if (scripts == null) return null;
      for (int i = 0; i < scripts.length; i++) {
        Script s = scripts[i];
        if (s == null) continue;
        boolean sameName = item.name != null && item.name.equals(s.getName());
        String src = firstNonEmpty(s.getInstallurl(), s.getDownloadurl(),
            s.getUpdateurl());
        boolean sameSrc = src != null && item.codeUrl != null
            && src.equals(item.codeUrl);
        if (sameName || sameSrc) {
          return s.getVersion() == null ? "" : s.getVersion();
        }
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private static void loadLibraryPage(final BrowserActivity_Base activity,
                                      final ScriptStore store,
                                      final LibState state,
                                      final LibAdapter adapter,
                                      final TextView tvStatus,
                                      final TextView tvMore,
                                      final Runnable refreshChips) {
    if (state.loading) return;
    state.loading = true;
    tvStatus.setText("正在加载"
        + (state.source == 0 ? " Greasy Fork" : " OpenUserJS")
        + " 第 " + state.page + " 页…");
    tvMore.setText("加载中…");
    final int source = state.source;
    final String query = state.query;
    final int page = state.page;
    new Thread(new Runnable() {
      @Override
      public void run() {
        java.util.ArrayList<LibItem> fetched = null;
        String error = null;
        try {
          fetched = source == 0
              ? fetchGreasyFork(query, page)
              : fetchOpenUserJs(query, page);
        } catch (Throwable e) {
          error = e.getMessage();
        }
        final java.util.ArrayList<LibItem> finalFetched = fetched;
        final String finalError = error;
        activity.runOnUiThread(new Runnable() {
          @Override
          public void run() {
            state.loading = false;
            tvMore.setText("加载更多");
            if (finalFetched == null) {
              if (state.page > 1) state.page--;
              tvStatus.setText("加载失败：" + finalError + "（点加载更多重试）");
              SpiderLog.log("browser-plugin-fix4 library load fail source="
                  + source + " page=" + page + " err=" + finalError);
              return;
            }
            if (finalFetched.size() == 0) {
              state.ended = true;
              tvStatus.setText(state.items.size() == 0
                  ? "没有找到插件，换个关键词试试" : "已经到底了");
            } else {
              state.items.addAll(finalFetched);
              tvStatus.setText((source == 0 ? "Greasy Fork" : "OpenUserJS")
                  + (query.length() == 0 ? " 热门" : " 搜索「" + query + "」")
                  + " · 点条目看详情安装");
            }
            adapter.notifyDataSetChanged();
            refreshChips.run();
            SpiderLog.log("browser-plugin-fix4 library loaded source=" + source
                + " page=" + page + " count=" + finalFetched.size()
                + " total=" + state.items.size());
          }
        });
      }
    }).start();
  }

  private static String httpGet(String url) throws Exception {
    HttpURLConnection conn = null;
    try {
      conn = (HttpURLConnection) new URL(url).openConnection();
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(30000);
      conn.setRequestProperty("User-Agent",
          "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36"
              + " (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
      conn.setRequestProperty("Accept", "application/json,text/html,*/*");
      conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
      int status;
      try {
        status = conn.getResponseCode();
      } catch (java.net.SocketTimeoutException e) {
        throw new Exception("连接超时，站点响应慢");
      }
      if (status < 200 || status >= 300) {
        throw new Exception("HTTP " + status);
      }
      return readAll(conn.getInputStream());
    } finally {
      if (conn != null) conn.disconnect();
    }
  }

  /** Greasy Fork 公开 JSON：api.greasyfork.org/zh-CN/scripts.json */
  private static java.util.ArrayList<LibItem> fetchGreasyFork(String query, int page)
      throws Exception {
    StringBuilder url = new StringBuilder(
        "https://api.greasyfork.org/zh-CN/scripts.json?per_page=30&page=");
    url.append(page);
    if (query != null && query.length() > 0) {
      url.append("&q=").append(java.net.URLEncoder.encode(query, "UTF-8"));
    }
    String text = httpGet(url.toString());
    JSONArray arr = new JSONArray(text);
    java.util.ArrayList<LibItem> out = new java.util.ArrayList<LibItem>();
    for (int i = 0; i < arr.length(); i++) {
      JSONObject o = arr.optJSONObject(i);
      if (o == null) continue;
      LibItem item = new LibItem();
      item.name = o.optString("name", "");
      item.desc = o.optString("description", "");
      item.version = o.optString("version", "");
      item.codeUrl = o.optString("code_url", "");
      item.pageUrl = o.optString("url", "");
      String updated = o.optString("code_updated_at", "");
      if (updated.length() > 10) updated = updated.substring(0, 10);
      item.meta = "v" + item.version
          + " · 安装 " + o.optLong("total_installs", 0)
          + " · 好评 " + o.optLong("good_ratings", 0)
          + (updated.length() > 0 ? " · 更新 " + updated : "");
      if (item.name.length() > 0 && item.codeUrl.length() > 0) out.add(item);
    }
    return out;
  }

  /**
   * OpenUserJS 无官方 API，解析搜索页列表行（browser-plugin-fix6）。
   * 实测：无关键词默认页服务器生成要 30-40 秒，超读超时打不开；
   * 按安装量排序页约 1 秒。分页参数是 p 不是 page（page 会被忽略、
   * 每页重复第一页）。部分行没有版本号 span，解析须容忍缺失。
   */
  private static java.util.ArrayList<LibItem> fetchOpenUserJs(String query, int page)
      throws Exception {
    StringBuilder url = new StringBuilder("https://openuserjs.org/?");
    if (query != null && query.length() > 0) {
      url.append("q=").append(java.net.URLEncoder.encode(query, "UTF-8"))
          .append("&");
    } else {
      url.append("orderBy=installs&orderDir=desc&");
    }
    url.append("p=").append(page);
    String html = null;
    Exception lastError = null;
    for (int attempt = 0; attempt < 2 && html == null; attempt++) {
      try {
        html = httpGet(url.toString());
      } catch (Exception e) {
        lastError = e;
        SpiderLog.log("browser-plugin-fix6 openuserjs attempt=" + attempt
            + " err=" + e.getMessage());
      }
    }
    if (html == null) {
      throw new Exception("OpenUserJS "
          + (lastError == null ? "加载失败" : lastError.getMessage()));
    }
    java.util.ArrayList<LibItem> out = new java.util.ArrayList<LibItem>();
    java.util.HashSet<String> seen = new java.util.HashSet<String>();
    java.util.regex.Pattern rowPattern = java.util.regex.Pattern.compile(
        "<a href=\"(/scripts/([^\"]+?)/([^\"]+?))\" class=\"tr-link-a\">"
            + "<b>(.*?)</b></a>(.*?)</td>",
        java.util.regex.Pattern.DOTALL);
    java.util.regex.Pattern versionPattern = java.util.regex.Pattern.compile(
        "<span class=\"script-version[^\"]*\">(.*?)</span>",
        java.util.regex.Pattern.DOTALL);
    java.util.regex.Pattern descPattern = java.util.regex.Pattern.compile(
        "<p>(.*?)</p>", java.util.regex.Pattern.DOTALL);
    java.util.regex.Matcher m = rowPattern.matcher(html);
    while (m.find()) {
      LibItem item = new LibItem();
      item.pageUrl = "https://openuserjs.org" + m.group(1);
      item.name = stripHtml(m.group(4));
      String rest = m.group(5) == null ? "" : m.group(5);
      java.util.regex.Matcher vm = versionPattern.matcher(rest);
      item.version = vm.find() ? stripHtml(vm.group(1)) : "";
      java.util.regex.Matcher dm = descPattern.matcher(rest);
      item.desc = dm.find() ? stripHtml(dm.group(1)) : "";
      item.codeUrl = "https://openuserjs.org/install/"
          + m.group(2) + "/" + m.group(3) + ".user.js";
      item.meta = (item.version.length() > 0 ? "v" + item.version + " · " : "")
          + "作者 " + m.group(2) + " · OpenUserJS";
      if (item.name.length() > 0 && seen.add(item.codeUrl)) out.add(item);
    }
    SpiderLog.log("browser-plugin-fix6 openuserjs page=" + page
        + " parsed=" + out.size() + " htmlLen=" + html.length());
    if (out.size() == 0 && page == 1) {
      throw new Exception("OpenUserJS 未解析到插件（页面结构可能已变化）");
    }
    return out;
  }

  private static String stripHtml(String text) {
    if (text == null) return "";
    String out = text.replaceAll("<[^>]+>", "");
    out = out.replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&nbsp;", " ");
    return out.trim();
  }

  private static void showLibraryDetail(final BrowserActivity_Base activity,
                                        final ScriptStore store,
                                        final LibItem item,
                                        final Runnable onInstalled) {
    String installed = installedVersion(store, item);
    StringBuilder msg = new StringBuilder();
    if (item.desc != null && item.desc.length() > 0) {
      msg.append(item.desc).append("\n\n");
    }
    msg.append(item.meta == null ? "" : item.meta).append("\n");
    if (installed != null) {
      msg.append(installed.equals(item.version)
          ? "状态：已安装 v" + installed
          : "状态：已装 v" + installed + "，可更新到 v" + item.version);
      msg.append("\n");
    }
    msg.append("点安装后会再弹确认（匹配范围/权限），只装可信脚本。");
    AlertDialog dialog = new ThemedBuilder(activity)
        .setTitle(item.name)
        .setMessage(msg.toString())
        .setPositiveButton(installed == null ? "安装"
            : installed.equals(item.version) ? "重新安装" : "更新",
            new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface dialog, int which) {
                SpiderLog.log("browser-plugin-fix4 library install "
                    + item.name + " " + item.codeUrl);
                downloadAndConfirm(activity, store, item.codeUrl);
                if (onInstalled != null) onInstalled.run();
              }
            })
        .setNeutralButton("网页打开", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (item.pageUrl != null && item.pageUrl.length() > 0) {
              activity.openNewTab(item.pageUrl, true);
            }
          }
        })
        .setNegativeButton("返回列表", null)
        .create();
    dialog.show();
    styleDialog(activity, dialog);
  }

  /** 页面点 .user.js 链接时走这里：下载后弹安装确认，不直接入库。 */
  public static void installFromUrl(final BrowserActivity_Base activity,
                                    final String url) {
    final ScriptStore store = activity.getPluginScriptStore();
    if (store == null) return;
    SpiderLog.log("browser-plugin-fix3 install link " + url);
    downloadAndConfirm(activity, store, url);
  }

  private static String sourceSummary(Script s) {
    String url = firstNonEmpty(s.getInstallurl(), s.getDownloadurl(), s.getUpdateurl());
    if (url == null) return "来源：本地/粘贴";
    try {
      String host = new URL(url).getHost();
      return "来源：" + (host == null ? url : host);
    } catch (Throwable e) {
      return "来源：" + url;
    }
  }

  private static String firstNonEmpty(String... values) {
    for (int i = 0; i < values.length; i++) {
      if (values[i] != null && values[i].length() > 0) return values[i];
    }
    return null;
  }

  private static String grantSummary(String code) {
    if (code == null) return "";
    StringBuilder sb = new StringBuilder();
    String[] lines = code.split("\n");
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i].trim();
      if (line.startsWith("// @grant")) {
        String grant = line.substring(9).trim();
        if (grant.length() > 0 && !"none".equals(grant)) {
          if (sb.length() > 0) sb.append("、");
          sb.append(grant);
        }
      }
      if (line.contains("==/UserScript==")) break;
    }
    return sb.toString();
  }

  private static void checkUpdate(final BrowserActivity_Base activity,
                                  final ScriptStore store, final Script script) {
    final String url = firstNonEmpty(script.getUpdateurl(),
        script.getDownloadurl(), script.getInstallurl());
    if (url == null) {
      Toast.makeText(activity, "此脚本没有更新地址", Toast.LENGTH_SHORT).show();
      return;
    }
    Toast.makeText(activity, "正在检查更新…", Toast.LENGTH_SHORT).show();
    new Thread(new Runnable() {
      @Override
      public void run() {
        String code = null;
        String error = null;
        HttpURLConnection conn = null;
        try {
          conn = (HttpURLConnection) new URL(url).openConnection();
          conn.setConnectTimeout(15000);
          conn.setReadTimeout(30000);
          conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile)");
          int status = conn.getResponseCode();
          if (status < 200 || status >= 300) error = "检查更新失败 HTTP " + status;
          else code = readAll(conn.getInputStream());
        } catch (Throwable e) {
          error = "检查更新失败：" + e.getMessage();
        } finally {
          if (conn != null) conn.disconnect();
        }
        final String finalCode = code;
        final String finalError = error;
        activity.runOnUiThread(new Runnable() {
          @Override
          public void run() {
            if (finalCode == null) {
              Toast.makeText(activity, finalError, Toast.LENGTH_LONG).show();
              return;
            }
            Script fresh = null;
            try { fresh = Script.parse(finalCode, url); } catch (Throwable ignored) {}
            if (fresh == null) {
              Toast.makeText(activity, "更新包解析失败", Toast.LENGTH_LONG).show();
              return;
            }
            String oldVer = script.getVersion() == null ? "" : script.getVersion();
            String newVer = fresh.getVersion() == null ? "" : fresh.getVersion();
            SpiderLog.log("browser-plugin-fix3 update check " + script.getName()
                + " " + oldVer + " -> " + newVer);
            if (newVer.equals(oldVer)) {
              Toast.makeText(activity, "已是最新版 v" + oldVer,
                  Toast.LENGTH_SHORT).show();
            } else {
              confirmInstall(activity, store, finalCode, url);
            }
          }
        });
      }
    }).start();
  }

  private static void showBackup(final BrowserActivity_Base activity,
                                 final ScriptStore store) {
    String[] ways = new String[] {
        "导出全部到剪贴板",
        "分享导出全部",
        "从剪贴板导入",
        "粘贴备份导入"
    };
    showChoice(activity, "插件备份", ways, "返回",
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (which == 0) {
              copyToClipboard(activity, exportAll(store));
              Toast.makeText(activity, "全部脚本已复制到剪贴板",
                  Toast.LENGTH_SHORT).show();
            } else if (which == 1) {
              Intent in = new Intent(Intent.ACTION_SEND);
              in.setType("text/plain");
              in.putExtra(Intent.EXTRA_TEXT, exportAll(store));
              try {
                activity.startActivity(Intent.createChooser(in, "导出插件备份"));
              } catch (Throwable e) {
                Toast.makeText(activity, "没有可分享的应用", Toast.LENGTH_SHORT).show();
              }
            } else if (which == 2) {
              String text = readClipboard(activity);
              if (text == null || text.trim().length() == 0) {
                Toast.makeText(activity, "剪贴板为空", Toast.LENGTH_SHORT).show();
              } else {
                importBackup(activity, store, text);
              }
            } else {
              promptText(activity, "粘贴插件备份", "// ==UserScript== …", true,
                  new TextCallback() {
                    @Override
                    public void onText(String text) {
                      importBackup(activity, store, text);
                    }
                  });
            }
          }
        }, new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            show(activity);
          }
        });
  }

  private static String exportAll(ScriptStore store) {
    StringBuilder sb = new StringBuilder();
    Script[] scripts = store.getAll();
    if (scripts != null) {
      for (int i = 0; i < scripts.length; i++) {
        if (scripts[i].getContent() == null) continue;
        sb.append(scripts[i].getContent()).append("\n\n");
      }
    }
    SpiderLog.log("browser-plugin-fix3 export count="
        + (scripts == null ? 0 : scripts.length));
    return sb.toString();
  }

  private static void importBackup(final BrowserActivity_Base activity,
                                   final ScriptStore store, String text) {
    int ok = 0;
    int fail = 0;
    String[] chunks = text.split("(?=// ==UserScript==)");
    for (int i = 0; i < chunks.length; i++) {
      String chunk = chunks[i].trim();
      if (!chunk.startsWith("// ==UserScript==")) continue;
      try {
        Script script = Script.parse(chunk, null);
        if (script != null && script.getName() != null) {
          store.add(script);
          ok++;
        } else {
          fail++;
        }
      } catch (Throwable e) {
        fail++;
      }
    }
    SpiderLog.log("browser-plugin-fix3 import ok=" + ok + " fail=" + fail);
    Toast.makeText(activity, "导入完成：成功 " + ok + "，失败 " + fail,
        Toast.LENGTH_LONG).show();
    show(activity);
  }

  private static void copyToClipboard(Context context, String text) {
    try {
      ClipboardManager cm = (ClipboardManager)
          context.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("plugins", text));
    } catch (Throwable ignored) {}
  }

  private static String readClipboard(Context context) {
    try {
      ClipboardManager cm = (ClipboardManager)
          context.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null && cm.hasPrimaryClip()
          && cm.getPrimaryClip().getItemCount() > 0) {
        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(context);
        return cs == null ? null : cs.toString();
      }
    } catch (Throwable ignored) {}
    return null;
  }
}
