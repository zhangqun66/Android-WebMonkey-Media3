package com.github.warren_bank.webmonkey.settings;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/**
 * settings-modern-fix1: 现代风格统一设置页。
 * 以前两套：主页图标行「设置」进旧 Preference 分支列表，
 * 底栏菜单里又散着同一批设置项。现在统一这一页：白底
 * 明亮、圆角卡片分组（影视/阅读/浏览器/通用），图标圆+
 * 标题+当前值，开关直接切换。两个入口都打开这里，菜单里
 * 重复设置项去掉只留快捷动作。原设置项逐项保留，键名和
 * 存储位置不变（AI 三项存 spider_ui 的 stt_ai_*）。
 */
public class SettingsActivity extends Activity {
  private LinearLayout content;

  private int dp(float v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  private SharedPreferences prefs() {
    return PreferenceManager.getDefaultSharedPreferences(this);
  }

  @Override public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    SpiderLog.log("settings-modern-fix1 open");
    ScrollView scroll = new ScrollView(this);
    scroll.setBackgroundColor(0xFFF2F5F7);
    scroll.setFitsSystemWindows(true);
    content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(dp(16), dp(16), dp(16), dp(28));
    scroll.addView(content, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
    setContentView(scroll);
    build();
  }

  @Override protected void onResume() {
    super.onResume();
    if (content != null) build();
  }

  private void build() {
    content.removeAllViews();
    content.addView(header());

    LinearLayout media = group("影视", 0xFF0FA3A3);
    addEdit(media, "🎬", 0xFF0FA3A3, "TMDB Key",
            emptyLabel("pref_tmdb_key", ""), "pref_tmdb_key", "",
            InputType.TYPE_CLASS_TEXT, null);
    addSwitch(media, "▶", 0xFF2E9E5B, "点视频直接播放",
            "开启跳过 TMDB 直接进播放界面",
            "pref_direct_play_skip_tmdb", false, null);
    addList(media, "🎨", 0xFF7B61C9, "播放背景", "pref_player_bg", "0",
            R.array.pref_player_bg_names, R.array.pref_player_bg_values, null);
    addSwitch(media, "📺", 0xFF3E7CB1, "Media3 播放器",
            "网页视频用 Media3 接管播放", "pref_media3_enabled", true, null);
    addSwitch(media, "⏵", 0xFFE08A2E, "接管自动播放视频",
            "自动播放的视频也接管", "pref_media3_autoplay", false, null);
    addEdit(media, "📁", 0xFF5B8C5A, "文件播放目录",
            valueOr("pref_file_play_dir", "/storage/emulated/0/Movies"),
            "pref_file_play_dir", "/storage/emulated/0/Movies",
            InputType.TYPE_CLASS_TEXT, null);
    addAiEdit(media, "🤖", 0xFF4A6FA5, "AI地址", "stt_ai_base_url",
            "https://apihub.agnes-ai.com/v1", false);
    addAiEdit(media, "🔑", 0xFFC95D7B, "AI Key", "stt_ai_key", "", true);
    addAiEdit(media, "🧠", 0xFF6C8EBF, "AI模型", "stt_ai_model",
            "agnes-3.0-flash", false);
    content.addView(media);

    LinearLayout reading = group("阅读", 0xFF3E7CB1);
    addAction(reading, "📖", 0xFF3E7CB1, "阅读设置",
            "书源、字体、朗读在阅读界面内设置", new Runnable() {
              @Override public void run() {
                try {
                  startActivity(new Intent(SettingsActivity.this,
                          com.github.warren_bank.webmonkey.reading
                                  .ReadingHomeActivity.class));
                } catch (Throwable ignored) {}
              }
            });
    content.addView(reading);

    LinearLayout browser = group("浏览器", 0xFFE08A2E);
    addList(browser, "🏠", 0xFF2E9E5B, "启动主页", "pref_homepage",
            getString(R.string.pref_homepage_default),
            R.array.pref_homepage_array_names,
            R.array.pref_homepage_array_values, null);
    addEdit(browser, "🌐", 0xFF3E7CB1, "自定义主页",
            valueOr("pref_custom_homepage",
                    getString(R.string.pref_custom_homepage_default)),
            "pref_custom_homepage",
            getString(R.string.pref_custom_homepage_default),
            InputType.TYPE_CLASS_TEXT, null);
    Runnable uaChanged = new Runnable() {
      @Override public void run() { WebViewSettingsMgr.updateUserAgent(); }
    };
    addList(browser, "🪪", 0xFF7B61C9, "用户代理", "pref_useragent",
            getString(R.string.pref_useragent_default),
            R.array.pref_useragent_array_names,
            R.array.pref_useragent_array_values, uaChanged);
    addEdit(browser, "✏", 0xFF5B8C5A, "自定义用户代理",
            valueOr("pref_custom_useragent",
                    getString(R.string.pref_custom_useragent_default)),
            "pref_custom_useragent",
            getString(R.string.pref_custom_useragent_default),
            InputType.TYPE_CLASS_TEXT, uaChanged);
    addList(browser, "⏱", 0xFFE08A2E, "脚本运行时机",
            "pref_run_at_document_end_implementation",
            getString(R.string.pref_run_at_document_end_implementation_default),
            R.array.pref_run_at_document_end_implementation_array_names,
            R.array.pref_run_at_document_end_implementation_array_values, null);
    addList(browser, "🔒", 0xFFC95D7B, "HTTPS 证书错误",
            "pref_badssl_pageloadbehavior",
            getString(R.string.pref_badssl_pageloadbehavior_default),
            R.array.pref_pageloadbehavior_array_names,
            R.array.pref_pageloadbehavior_array_values, null);
    addEdit(browser, "🔄", 0xFF4A6FA5, "脚本更新间隔（天）",
            valueOr("pref_updateinterval", "1"), "pref_updateinterval", "1",
            InputType.TYPE_CLASS_NUMBER, null);
    addEdit(browser, "🗝", 0xFF8A6D3B, "共享密钥",
            emptyLabel("pref_sharedsecret", ""), "pref_sharedsecret", "",
            InputType.TYPE_CLASS_TEXT, null);
    addSwitch(browser, "🛡", 0xFF2E9E5B, "广告拦截",
            "拦截广告/跟踪/恶意主机", "pref_adblock_enable", true, null);
    String blockUrl = "https://pgl.yoyo.org/adservers/serverlist.php"
            + "?hostformat=nohtml&showintro=0&mimetype=plaintext";
    addEdit(browser, "📋", 0xFF3E7CB1, "自定义拦截列表地址",
            valueOr("pref_adblock_custom_blocklist_url", blockUrl),
            "pref_adblock_custom_blocklist_url", blockUrl,
            InputType.TYPE_CLASS_TEXT, null);
    addEdit(browser, "📅", 0xFF7B61C9, "拦截列表更新间隔（天）",
            valueOr("pref_adblock_custom_blocklist_updateinterval", "7"),
            "pref_adblock_custom_blocklist_updateinterval", "7",
            InputType.TYPE_CLASS_NUMBER, null);
    addSwitch(browser, "🐞", 0xFFC95D7B, "远程调试",
            "允许电脑调试网页", "pref_enableremotedebugger", false,
            new Runnable() {
              @Override public void run() {
                WebViewSettingsMgr.updateRemoteDebugger();
              }
            });
    content.addView(browser);

    LinearLayout general = group("通用", 0xFF7B61C9);
    String themeLabel = "";
    try { themeLabel = SpiderTheme.load(this).label; } catch (Throwable ignored) {}
    addAction(general, "🎨", 0xFF7B61C9, "主题背景（公共）", themeLabel,
            new Runnable() {
              @Override public void run() { showThemePicker(); }
            });
    content.addView(general);
  }

  private View header() {
    LinearLayout head = new LinearLayout(this);
    head.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable bg = new GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            new int[]{0xFF0FA3A3, 0xFF2E9E5B});
    bg.setCornerRadius(dp(20));
    head.setBackground(bg);
    head.setPadding(dp(20), dp(18), dp(20), dp(18));
    TextView title = new TextView(this);
    title.setText("设置");
    title.setTextColor(Color.WHITE);
    title.setTextSize(24);
    title.setTypeface(Typeface.DEFAULT_BOLD);
    head.addView(title);
    TextView sub = new TextView(this);
    sub.setText("影视 · 阅读 · 浏览器 · 通用");
    sub.setTextColor(0xE6FFFFFF);
    sub.setTextSize(13);
    sub.setPadding(0, dp(4), 0, 0);
    head.addView(sub);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(16);
    head.setLayoutParams(lp);
    return head;
  }

  private LinearLayout group(String title, int color) {
    LinearLayout wrap = new LinearLayout(this);
    wrap.setOrientation(LinearLayout.VERTICAL);
    TextView label = new TextView(this);
    label.setText(title);
    label.setTextColor(color);
    label.setTextSize(14);
    label.setTypeface(Typeface.DEFAULT_BOLD);
    label.setPadding(dp(4), 0, 0, dp(8));
    wrap.addView(label);
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.WHITE);
    bg.setCornerRadius(dp(18));
    card.setBackground(bg);
    card.setPadding(dp(6), dp(6), dp(6), dp(6));
    wrap.addView(card);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.bottomMargin = dp(18);
    wrap.setLayoutParams(lp);
    return wrap;
  }

  private LinearLayout row(LinearLayout group, String icon, int color,
                           String title, String summary) {
    LinearLayout card = (LinearLayout) group.getChildAt(1);
    if (card.getChildCount() > 0) {
      View divider = new View(this);
      divider.setBackgroundColor(0xFFF0F2F4);
      LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
      dlp.leftMargin = dp(56);
      card.addView(divider, dlp);
    }
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(10), dp(12), dp(10), dp(12));
    TextView iconView = new TextView(this);
    iconView.setText(icon);
    iconView.setTextSize(16);
    iconView.setGravity(Gravity.CENTER);
    GradientDrawable circle = new GradientDrawable();
    circle.setShape(GradientDrawable.OVAL);
    circle.setColor((color & 0x00FFFFFF) | 0x22000000);
    iconView.setBackground(circle);
    row.addView(iconView, new LinearLayout.LayoutParams(dp(38), dp(38)));
    LinearLayout texts = new LinearLayout(this);
    texts.setOrientation(LinearLayout.VERTICAL);
    texts.setPadding(dp(12), 0, dp(8), 0);
    TextView t = new TextView(this);
    t.setText(title);
    t.setTextColor(0xFF1A1D21);
    t.setTextSize(16);
    texts.addView(t);
    if (summary != null && summary.length() > 0) {
      TextView s = new TextView(this);
      s.setText(summary);
      s.setTextColor(0xFF8A939C);
      s.setTextSize(12);
      s.setPadding(0, dp(2), 0, 0);
      s.setMaxLines(2);
      texts.addView(s);
    }
    row.addView(texts, new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    card.addView(row);
    return row;
  }

  private void chevron(LinearLayout row) {
    TextView c = new TextView(this);
    c.setText("›");
    c.setTextColor(0xFFC3CAD1);
    c.setTextSize(22);
    row.addView(c);
  }

  private String valueOr(String key, String def) {
    String v = prefs().getString(key, def);
    return v == null ? "" : v;
  }

  private String emptyLabel(String key, String def) {
    String v = prefs().getString(key, def);
    return v != null && v.length() > 0 ? "已设置" : "未设置";
  }

  private void addSwitch(LinearLayout group, String icon, int color,
                         String title, String summary, final String key,
                         boolean def, final Runnable after) {
    boolean on = prefs().getBoolean(key, def);
    LinearLayout row = row(group, icon, color, title,
            summary + " · " + (on ? "已开启" : "已关闭"));
    final Switch sw = new Switch(this);
    sw.setChecked(on);
    sw.setOnCheckedChangeListener(
            new android.widget.CompoundButton.OnCheckedChangeListener() {
              @Override public void onCheckedChanged(
                      android.widget.CompoundButton b, boolean checked) {
                prefs().edit().putBoolean(key, checked).apply();
                if (after != null) after.run();
                build();
              }
            });
    row.addView(sw);
    row.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { sw.toggle(); }
    });
  }

  private void addList(LinearLayout group, String icon, int color,
                       final String title, final String key,
                       final String def, int namesRes, int valuesRes,
                       final Runnable after) {
    final String[] names = getResources().getStringArray(namesRes);
    final String[] values = getResources().getStringArray(valuesRes);
    String cur = prefs().getString(key, def);
    String curName = cur;
    for (int i = 0; i < values.length; i++) {
      if (values[i].equals(cur)) curName = names[i];
    }
    LinearLayout row = row(group, icon, color, title, curName);
    chevron(row);
    row.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) {
        String now = prefs().getString(key, def);
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
          if (values[i].equals(now)) checked = i;
        }
        new AlertDialog.Builder(SettingsActivity.this)
                .setTitle(title)
                .setSingleChoiceItems(names, checked,
                        new DialogInterface.OnClickListener() {
                          @Override public void onClick(
                                  DialogInterface d, int which) {
                            prefs().edit().putString(key, values[which]).apply();
                            if (after != null) after.run();
                            d.dismiss();
                            build();
                          }
                        })
                .setNegativeButton("取消", null).show();
      }
    });
  }

  private interface EditSaver { void save(String value); }

  private void addEdit(LinearLayout group, String icon, int color,
                       final String title, String summary,
                       final String key, final String def,
                       final int inputType, final Runnable after) {
    LinearLayout row = row(group, icon, color, title, summary);
    chevron(row);
    row.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) {
        showEdit(title, prefs().getString(key, def), inputType,
                new EditSaver() {
                  @Override public void save(String value) {
                    prefs().edit().putString(key, value).apply();
                    if (after != null) after.run();
                    build();
                  }
                });
      }
    });
  }

  private void addAiEdit(LinearLayout group, String icon, int color,
                         final String title, final String key,
                         final String def, final boolean secret) {
    final SharedPreferences ai =
            getSharedPreferences("spider_ui", Context.MODE_PRIVATE);
    String cur = ai.getString(key, def);
    String summary = secret
            ? (cur != null && cur.length() > 0 ? "已设置" : "未设置") : cur;
    LinearLayout row = row(group, icon, color, title, summary);
    chevron(row);
    row.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) {
        showEdit(title, ai.getString(key, def), InputType.TYPE_CLASS_TEXT,
                new EditSaver() {
                  @Override public void save(String value) {
                    ai.edit().putString(key,
                            value.length() == 0 ? def : value).apply();
                    build();
                  }
                });
      }
    });
  }

  private void addAction(LinearLayout group, String icon, int color,
                         String title, String summary,
                         final Runnable action) {
    LinearLayout row = row(group, icon, color, title, summary);
    chevron(row);
    row.setOnClickListener(new View.OnClickListener() {
      @Override public void onClick(View v) { action.run(); }
    });
  }

  private void showEdit(String title, String cur, int inputType,
                        final EditSaver saver) {
    final EditText input = new EditText(this);
    input.setSingleLine(true);
    input.setInputType(inputType);
    input.setText(cur == null ? "" : cur);
    input.setSelection(input.getText().length());
    int pad = dp(16);
    input.setPadding(pad, pad, pad, pad);
    new AlertDialog.Builder(this)
            .setTitle(title).setView(input)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
              @Override public void onClick(DialogInterface d, int which) {
                saver.save(input.getText().toString().trim());
              }
            })
            .setNegativeButton("取消", null).show();
  }

  private void showThemePicker() {
    try {
      SpiderTheme cur = SpiderTheme.load(this);
      String[] labels = new String[SpiderTheme.ALL.length];
      int checked = 0;
      for (int i = 0; i < SpiderTheme.ALL.length; i++) {
        labels[i] = SpiderTheme.ALL[i].label;
        if (SpiderTheme.ALL[i].key.equals(cur.key)) checked = i;
      }
      new AlertDialog.Builder(this)
              .setTitle("主题背景（公共）")
              .setSingleChoiceItems(labels, checked,
                      new DialogInterface.OnClickListener() {
                        @Override public void onClick(
                                DialogInterface d, int which) {
                          SpiderTheme.saveTheme(SettingsActivity.this,
                                  SpiderTheme.ALL[which].key);
                          d.dismiss();
                          build();
                        }
                      })
              .setNegativeButton("取消", null).show();
    } catch (Throwable ignored) {}
  }
}
