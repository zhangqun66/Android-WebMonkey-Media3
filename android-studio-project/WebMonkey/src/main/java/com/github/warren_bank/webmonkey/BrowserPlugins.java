package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.settings.SettingsUtils;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

import at.pardus.android.webview.gm.model.Script;
import at.pardus.android.webview.gm.store.ScriptStore;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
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
    final Script[] list = scripts;
    String[] items = new String[list.length + 1];
    items[0] = "无痕标签运行插件：" + (runInIncognito(activity) ? "开" : "关（默认）");
    for (int i = 0; i < list.length; i++) {
      Script s = list[i];
      StringBuilder sb = new StringBuilder();
      sb.append(s.isEnabled() ? "● " : "○ ");
      sb.append(s.getName());
      if (s.getVersion() != null && s.getVersion().length() > 0) {
        sb.append("  v").append(s.getVersion());
      }
      sb.append("\n").append(matchSummary(s));
      items[i + 1] = sb.toString();
    }
    new AlertDialog.Builder(activity)
        .setTitle("插件（" + list.length + "）")
        .setItems(items, new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            if (which == 0) {
              boolean now = !runInIncognito(activity);
              SettingsUtils.getPrefs(activity).edit()
                  .putBoolean(PREF_INCOGNITO, now).apply();
              SpiderLog.log("browser-plugin-fix1 incognito plugins=" + now);
              Toast.makeText(activity,
                  "无痕标签运行插件已" + (now ? "开启" : "关闭") + "，新页面生效",
                  Toast.LENGTH_SHORT).show();
              show(activity);
            } else {
              showActions(activity, store, list[which - 1]);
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
        "删除"
    };
    new AlertDialog.Builder(activity)
        .setTitle(script.getName())
        .setMessage(matchSummary(script)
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
}
