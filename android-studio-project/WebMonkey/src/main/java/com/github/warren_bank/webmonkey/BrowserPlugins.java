package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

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
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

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
    final int header = 4;
    String[] items = new String[list.length + header];
    items[0] = "插件库（Greasy Fork / OpenUserJS）▸";
    items[1] = "搜索已装插件" + (keyword == null ? "" : "：" + keyword);
    items[2] = "备份：导出 / 导入全部脚本";
    items[3] = "无痕标签运行插件：" + (runInIncognito(activity) ? "开" : "关（默认）");
    for (int i = 0; i < list.length; i++) {
      Script s = list[i];
      StringBuilder sb = new StringBuilder();
      sb.append(s.isEnabled() ? "● " : "○ ");
      sb.append(s.getName());
      if (s.getVersion() != null && s.getVersion().length() > 0) {
        sb.append("  v").append(s.getVersion());
      }
      sb.append("\n").append(sourceSummary(s));
      sb.append("\n").append(matchSummary(s));
      items[i + header] = sb.toString();
    }
    new AlertDialog.Builder(activity)
        .setTitle("插件管理（" + list.length + "）")
        .setItems(items, new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (which == 0) {
              showLibrary(activity);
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
            } else if (which == 3) {
              boolean now = !runInIncognito(activity);
              SettingsUtils.getPrefs(activity).edit()
                  .putBoolean(PREF_INCOGNITO, now).apply();
              SpiderLog.log("browser-plugin-fix1 incognito plugins=" + now);
              Toast.makeText(activity,
                  "无痕标签运行插件已" + (now ? "开启" : "关闭") + "，新页面生效",
                  Toast.LENGTH_SHORT).show();
              show(activity);
            } else {
              showActions(activity, store, list[which - header]);
            }
          }
        })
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
    final String[] actions = new String[] {
        script.isEnabled() ? "禁用" : "启用",
        "查看源码",
        "编辑",
        "检查更新",
        "导出此脚本（剪贴板）",
        "删除"
    };
    new AlertDialog.Builder(activity)
        .setTitle(script.getName())
        .setMessage(sourceSummary(script) + "\n" + matchSummary(script)
            + (script.getDescription() == null || script.getDescription().length() == 0
                ? "" : "\n" + script.getDescription()))
        .setItems(actions, new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (which == 0) {
              if (script.isEnabled()) store.disable(script);
              else store.enable(script);
              SpiderLog.log("browser-plugin-fix1 toggle " + script.getName()
                  + " enabled=" + !script.isEnabled());
              Toast.makeText(activity, "已" + (script.isEnabled() ? "禁用" : "启用")
                  + "，新页面生效", Toast.LENGTH_SHORT).show();
              show(activity);
            } else if (which == 1) {
              showSource(activity, script);
            } else if (which == 2) {
              activity.openScriptEditor(script);
            } else if (which == 3) {
              checkUpdate(activity, store, script);
            } else if (which == 4) {
              copyToClipboard(activity, script.getContent());
              Toast.makeText(activity, "脚本已复制到剪贴板", Toast.LENGTH_SHORT).show();
            } else if (which == 5) {
              new AlertDialog.Builder(activity)
                  .setTitle("删除插件")
                  .setMessage("确定删除「" + script.getName() + "」？")
                  .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                      store.delete(script);
                      SpiderLog.log("browser-plugin-fix1 deleted " + script.getName());
                      show(activity);
                    }
                  })
                  .setNegativeButton("取消", null)
                  .show();
            }
          }
        })
        .setNegativeButton("返回", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            show(activity);
          }
        })
        .show();
  }

  private static void showSource(BrowserActivity_Base activity, Script script) {
    TextView tv = new TextView(activity);
    tv.setText(script.getContent());
    tv.setTextSize(12);
    tv.setTextIsSelectable(true);
    int p = (int) (16 * activity.getResources().getDisplayMetrics().density + 0.5f);
    tv.setPadding(p, p, p, p);
    ScrollView sv = new ScrollView(activity);
    sv.addView(tv);
    new AlertDialog.Builder(activity)
        .setTitle(script.getName())
        .setView(sv)
        .setPositiveButton("关闭", null)
        .show();
  }

  private static void showInstall(final BrowserActivity_Base activity,
                                  final ScriptStore store) {
    String[] ways = new String[] {"粘贴脚本 URL", "选择本地 .user.js 文件", "粘贴代码"};
    new AlertDialog.Builder(activity)
        .setTitle("安装插件")
        .setItems(ways, new DialogInterface.OnClickListener() {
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
        })
        .setNegativeButton("取消", null)
        .show();
  }

  private interface TextCallback {
    void onText(String text);
  }

  private static void promptText(final BrowserActivity_Base activity, String title,
                                 String hint, boolean multiline,
                                 final TextCallback callback) {
    final EditText et = new EditText(activity);
    et.setHint(hint);
    if (multiline) {
      et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
      et.setMinLines(6);
      et.setGravity(android.view.Gravity.TOP);
    } else {
      et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
      et.setSingleLine(true);
    }
    new AlertDialog.Builder(activity)
        .setTitle(title)
        .setView(et)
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
    new AlertDialog.Builder(activity)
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

  private static void showLibrary(final BrowserActivity_Base activity) {
    final String[] names = new String[] {
        "Greasy Fork（油叉）脚本库",
        "OpenUserJS 脚本库"
    };
    final String[] urls = new String[] {
        "https://greasyfork.org/zh-CN/scripts",
        "https://openuserjs.org/"
    };
    new AlertDialog.Builder(activity)
        .setTitle("插件库")
        .setMessage("在新标签打开脚本库，点脚本页的安装按钮即可安装，"
            + "安装前会弹确认。只装可信脚本。")
        .setItems(names, new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            SpiderLog.log("browser-plugin-fix3 library open " + urls[which]);
            activity.openNewTab(urls[which], true);
          }
        })
        .setNegativeButton("返回", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            show(activity);
          }
        })
        .show();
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
    new AlertDialog.Builder(activity)
        .setTitle("插件备份")
        .setItems(ways, new DialogInterface.OnClickListener() {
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
        })
        .setNegativeButton("返回", new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            show(activity);
          }
        })
        .show();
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
