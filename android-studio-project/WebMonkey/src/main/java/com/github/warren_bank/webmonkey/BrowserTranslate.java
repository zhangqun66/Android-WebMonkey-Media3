package com.github.warren_bank.webmonkey;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.spider.SpiderLog;
import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 浏览器翻译（browser-translate-fix3）：划词翻译 + 整页翻译。
 * 引擎用 Google 翻译免费端点（translate_a/single client=gtx），
 * 无需 key，不再用 AI 接口（限流）。无痕标签可用但不落缓存。
 */
public final class BrowserTranslate {

  private BrowserTranslate() {}

  public interface PageCallback {
    void onHtml(String html);
  }

  private static final String[] LANG_CODES = {"zh", "en", "ja", "ko"};
  private static final String[] LANG_NAMES = {"中文", "English", "日本語", "한국어"};
  // Google tl 代码：zh -> zh-CN，其余同名。
  private static final String[] LANG_GOOGLE = {"zh-CN", "en", "ja", "ko"};

  // 译文缓存：同段同目标语言不重复请求；无痕不进缓存。
  private static final Map<String, String> CACHE =
          new LinkedHashMap<String, String>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> e) {
              return size() > 200;
            }
          };

  private static TextToSpeech tts;
  private static boolean ttsReady;

  private static String targetLang(Context ctx) {
    try {
      SharedPreferences p = ctx.getSharedPreferences(
              SpiderTheme.PREFS, Context.MODE_PRIVATE);
      String v = p.getString("translate_target", "zh");
      for (String c : LANG_CODES) if (c.equals(v)) return v;
    } catch (Throwable ignored) {}
    return "zh";
  }

  private static void saveTargetLang(Context ctx, String code) {
    try {
      ctx.getSharedPreferences(SpiderTheme.PREFS, Context.MODE_PRIVATE)
              .edit().putString("translate_target", code).apply();
    } catch (Throwable ignored) {}
  }

  private static int langIndex(String code) {
    for (int i = 0; i < LANG_CODES.length; i++) {
      if (LANG_CODES[i].equals(code)) return i;
    }
    return 0;
  }

  // ---- Google 翻译调用（后台线程） ----

  private static class TrResult {
    String text;
    String error;
  }

  private static final String[] GOOGLE_HOSTS = {
      "translate.googleapis.com", "translate.google.com"};

  /** Google 免费端点单段翻译：POST 传 q（GET 长 q 编码后超 URL 长度回 500），
   * 双端点轮换，429/503/500 退避重试。 */
  private static TrResult callGoogle(String text, String lang) {
    TrResult r = new TrResult();
    String tl = LANG_GOOGLE[langIndex(lang)];
    long backoff = 1000;
    for (int attempt = 0; attempt < 4; attempt++) {
      HttpURLConnection conn = null;
      try {
        String host = GOOGLE_HOSTS[attempt % GOOGLE_HOSTS.length];
        String url = "https://" + host + "/translate_a/single"
                + "?client=gtx&sl=auto&tl=" + tl + "&dt=t";
        byte[] body = ("q=" + URLEncoder.encode(text, "UTF-8"))
                .getBytes("UTF-8");
        conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13; Mobile) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.0.0 Mobile Safari/537.36");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded; charset=UTF-8");
        conn.setRequestProperty("Content-Length",
                String.valueOf(body.length));
        java.io.OutputStream os = conn.getOutputStream();
        os.write(body);
        os.flush();
        try { os.close(); } catch (Throwable ignored) {}
        int code = conn.getResponseCode();
        if (code == 429 || code == 503 || code == 500) {
          SpiderLog.log("browser-translate-fix3 google code=" + code
                  + " host=" + host + " len=" + text.length()
                  + " attempt=" + attempt);
          if (attempt < 3) {
            try { Thread.sleep(backoff); } catch (InterruptedException ie) {
              Thread.currentThread().interrupt();
              r.error = "翻译已取消";
              return r;
            }
            backoff *= 2;
            continue;
          }
          r.error = "谷歌翻译限流（" + code + "），稍后再试";
          return r;
        }
        if (code != 200) {
          SpiderLog.log("browser-translate-fix3 google code=" + code
                  + " host=" + host + " len=" + text.length());
          r.error = "谷歌翻译返回 " + code + "，检查网络或代理";
          return r;
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = in.read(tmp)) > 0) buf.write(tmp, 0, n);
        try { in.close(); } catch (Throwable ignored) {}
        JSONArray root = new JSONArray(new String(buf.toByteArray(), "UTF-8"));
        JSONArray segs = root.optJSONArray(0);
        StringBuilder out = new StringBuilder();
        if (segs != null) {
          for (int i = 0; i < segs.length(); i++) {
            JSONArray seg = segs.optJSONArray(i);
            if (seg != null && !seg.isNull(0)) out.append(seg.optString(0, ""));
          }
        }
        if (out.length() > 0) {
          r.text = out.toString();
          return r;
        }
        r.error = "谷歌翻译没返回译文";
        return r;
      } catch (java.net.SocketTimeoutException e) {
        if (attempt < 1) continue;
        r.error = "翻译超时，检查网络或代理后重试";
        return r;
      } catch (Throwable e) {
        SpiderLog.log("browser-translate-fix3 google fail len="
                + text.length() + ": " + e);
        if (attempt < 1) continue;
        r.error = "翻译失败，检查网络或代理：" + e.getMessage();
        return r;
      } finally {
        if (conn != null) {
          try { conn.disconnect(); } catch (Throwable ignored) {}
        }
      }
    }
    r.error = "翻译失败，稍后再试";
    return r;
  }

  /** 单段翻译（带缓存）；长文本按 800 字分段顺序译。后台线程调用。 */
  private static TrResult translateText(Context ctx, String text,
                                        String lang, boolean incognito) {
    String cacheKey = lang + "\n" + text;
    if (!incognito) {
      synchronized (CACHE) {
        String hit = CACHE.get(cacheKey);
        if (hit != null) {
          TrResult r = new TrResult();
          r.text = hit;
          return r;
        }
      }
    }
    StringBuilder out = new StringBuilder();
    int pos = 0;
    while (pos < text.length()) {
      int end = Math.min(text.length(), pos + 800);
      if (end < text.length()) {
        int br = text.lastIndexOf('\n', end);
        if (br > pos + 300) end = br;
      }
      TrResult part = callGoogle(text.substring(pos, end), lang);
      if (part.error != null) return part;
      if (out.length() > 0) out.append('\n');
      out.append(part.text);
      pos = end;
      while (pos < text.length() && text.charAt(pos) == '\n') pos++;
    }
    TrResult r = new TrResult();
    r.text = out.toString();
    if (!incognito) {
      synchronized (CACHE) { CACHE.put(cacheKey, r.text); }
    }
    return r;
  }

  // ---- 划词翻译 ----

  public static void translateSelection(final Activity act, WebView webView,
                                        final boolean incognito,
                                        final Runnable openSettings) {
    if (act == null || webView == null) return;
    try {
      webView.evaluateJavascript(
              "(function(){try{var s=window.getSelection();"
                      + "return s?s.toString():'';}catch(e){return '';}})()",
              new android.webkit.ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                  String text = null;
                  try {
                    Object parsed = new org.json.JSONTokener(
                            value == null ? "null" : value).nextValue();
                    if (parsed instanceof String) text = (String) parsed;
                  } catch (Throwable ignored) {}
                  if (text == null || text.trim().length() == 0) {
                    Toast.makeText(act, "先选中要翻译的文字",
                            Toast.LENGTH_SHORT).show();
                    return;
                  }
                  showSelectionDialog(act, text.trim(), incognito);
                }
              });
    } catch (Throwable e) {
      Toast.makeText(act, "划词翻译打开失败", Toast.LENGTH_SHORT).show();
    }
  }

  private static void showSelectionDialog(final Activity act,
                                          final String original,
                                          final boolean incognito) {
    final String lang = targetLang(act);
    final LinearLayout root = new LinearLayout(act);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(act, 16);
    root.setPadding(pad, pad, pad, 0);
    final TextView origView = new TextView(act);
    origView.setText(original);
    origView.setTextSize(14);
    origView.setTextIsSelectable(true);
    root.addView(origView);
    final TextView resultView = new TextView(act);
    resultView.setText("翻译中…");
    resultView.setTextSize(16);
    resultView.setTextIsSelectable(true);
    resultView.setPadding(0, dp(act, 12), 0, 0);
    root.addView(resultView);
    final LinearLayout langRow = new LinearLayout(act);
    langRow.setOrientation(LinearLayout.HORIZONTAL);
    langRow.setPadding(0, dp(act, 12), 0, 0);
    root.addView(langRow);
    ScrollView scroll = new ScrollView(act);
    scroll.addView(root);
    final AlertDialog dialog = new AlertDialog.Builder(act)
            .setTitle("翻译 → " + LANG_NAMES[langIndex(lang)])
            .setView(scroll)
            .setPositiveButton("复制译文", null)
            .setNeutralButton("朗读", null)
            .setNegativeButton("关闭", null)
            .create();
    dialog.setOnShowListener(new DialogInterface.OnShowListener() {
      @Override
      public void onShow(DialogInterface d) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(new View.OnClickListener() {
                  @Override
                  public void onClick(View v) {
                    String t = resultView.getText().toString();
                    if (t.length() > 0 && !"翻译中…".equals(t)) {
                      ClipboardManager cm = (ClipboardManager)
                              act.getSystemService(Context.CLIPBOARD_SERVICE);
                      if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("译文", t));
                        Toast.makeText(act, "译文已复制",
                                Toast.LENGTH_SHORT).show();
                      }
                    }
                  }
                });
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
                .setOnClickListener(new View.OnClickListener() {
                  @Override
                  public void onClick(View v) {
                    String t = resultView.getText().toString();
                    if (t.length() > 0 && !"翻译中…".equals(t)) {
                      speak(act, t, targetLang(act));
                    }
                  }
                });
      }
    });
    for (int i = 0; i < LANG_CODES.length; i++) {
      final String code = LANG_CODES[i];
      Button b = new Button(act);
      b.setText(LANG_NAMES[i]);
      b.setOnClickListener(new View.OnClickListener() {
        @Override
        public void onClick(View v) {
          saveTargetLang(act, code);
          dialog.setTitle("翻译 → " + LANG_NAMES[langIndex(code)]);
          runSelectionTranslate(act, original, code, incognito, resultView);
        }
      });
      langRow.addView(b);
    }
    dialog.show();
    SpiderLog.log("browser-translate-fix3 selection len=" + original.length()
            + " lang=" + lang + " incognito=" + incognito);
    runSelectionTranslate(act, original, lang, incognito, resultView);
  }

  private static void runSelectionTranslate(final Activity act,
                                            final String original,
                                            final String lang,
                                            final boolean incognito,
                                            final TextView resultView) {
    resultView.setText("翻译中…");
    new Thread(new Runnable() {
      @Override
      public void run() {
        final TrResult r = translateText(act, original, lang, incognito);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
          @Override
          public void run() {
            if (act.isFinishing()) return;
            resultView.setText(r.error != null ? r.error : r.text);
          }
        });
      }
    }).start();
  }

  private static void speak(final Activity act, final String text,
                            String lang) {
    try {
      if (tts == null) {
        ttsReady = false;
        tts = new TextToSpeech(act.getApplicationContext(),
                new TextToSpeech.OnInitListener() {
                  @Override
                  public void onInit(int status) {
                    ttsReady = status == TextToSpeech.SUCCESS;
                    if (ttsReady) doSpeak(text, targetLang(act));
                    else Toast.makeText(act, "朗读不可用",
                            Toast.LENGTH_SHORT).show();
                  }
                });
      } else if (ttsReady) {
        doSpeak(text, lang);
      } else {
        Toast.makeText(act, "朗读准备中，稍后再点",
                Toast.LENGTH_SHORT).show();
      }
    } catch (Throwable e) {
      Toast.makeText(act, "朗读不可用", Toast.LENGTH_SHORT).show();
    }
  }

  private static void doSpeak(String text, String lang) {
    try {
      Locale locale = Locale.CHINESE;
      if ("en".equals(lang)) locale = Locale.ENGLISH;
      else if ("ja".equals(lang)) locale = Locale.JAPANESE;
      else if ("ko".equals(lang)) locale = Locale.KOREAN;
      tts.setLanguage(locale);
      tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "browser-translate");
    } catch (Throwable ignored) {}
  }

  // ---- 整页翻译 ----

  /**
   * 整页翻译：readerJson 是阅读模式抽取结果（title/blocks）。
   * 段落批量翻译后拼阅读式译文页，原文/译文一键切换；
   * 进度弹窗可取消，失败不白屏（回调 null 由调用方提示）。
   */
  public static void translatePage(final Activity act,
                                   final JSONObject readerJson,
                                   final String origUrl,
                                   final boolean incognito,
                                   final Runnable openSettings,
                                   final PageCallback callback) {
    if (act == null || readerJson == null || callback == null) return;
    final String lang = targetLang(act);
    final JSONArray blocks = readerJson.optJSONArray("blocks");
    if (blocks == null || blocks.length() == 0) {
      Toast.makeText(act, "这页没抽到正文", Toast.LENGTH_SHORT).show();
      return;
    }
    final List<Integer> textIdx = new ArrayList<Integer>();
    for (int i = 0; i < blocks.length(); i++) {
      JSONObject b = blocks.optJSONObject(i);
      if (b == null) continue;
      String t = b.optString("t", "");
      String x = b.optString("x", "");
      if (x.trim().length() > 0 && !"img".equals(t)) textIdx.add(i);
    }
    if (textIdx.isEmpty()) {
      Toast.makeText(act, "这页没抽到正文", Toast.LENGTH_SHORT).show();
      return;
    }
    final boolean[] cancelled = {false};
    final ProgressBar bar = new ProgressBar(act, null,
            android.R.attr.progressBarStyleHorizontal);
    bar.setMax(textIdx.size());
    bar.setProgress(0);
    final TextView progressText = new TextView(act);
    progressText.setText("整页翻译中 0/" + textIdx.size() + " 段…");
    LinearLayout root = new LinearLayout(act);
    root.setOrientation(LinearLayout.VERTICAL);
    int pad = dp(act, 20);
    root.setPadding(pad, pad, pad, 0);
    root.addView(progressText);
    root.addView(bar);
    final AlertDialog dialog = new AlertDialog.Builder(act)
            .setTitle("整页翻译 → " + LANG_NAMES[langIndex(lang)])
            .setView(root)
            .setNegativeButton("取消", new DialogInterface.OnClickListener() {
              @Override
              public void onClick(DialogInterface d, int w) {
                cancelled[0] = true;
              }
            })
            .setCancelable(false)
            .create();
    dialog.show();
    SpiderLog.log("browser-translate-fix3 page blocks=" + textIdx.size()
            + " lang=" + lang + " incognito=" + incognito);
    new Thread(new Runnable() {
      @Override
      public void run() {
        String error = null;
        int done = 0;
        int failed = 0;
        // 相邻短段合并成一批（分隔标记）减少请求数：382 段逐段
        // 请求必撞限流/500。标记对不上时逐段补译；单段失败跳过
        // 保留原文，不整页失败。
        int cursor = 0;
        while (cursor < textIdx.size()) {
          if (cancelled[0]) break;
          List<Integer> batch = new ArrayList<Integer>();
          StringBuilder joined = new StringBuilder();
          while (cursor < textIdx.size()) {
            int idx = textIdx.get(cursor);
            String x = blocks.optJSONObject(idx).optString("x", "");
            if (batch.size() > 0 && joined.length() + x.length() > 700) break;
            if (batch.size() > 0) joined.append("\n@@@\n");
            joined.append(x);
            batch.add(idx);
            cursor++;
            if (x.length() > 700) break;
          }
          TrResult r = translateText(act, joined.toString(), lang, incognito);
          String[] parts = null;
          if (r.error == null && batch.size() > 1) {
            parts = r.text.split("\\s*@@@\\s*");
            if (parts.length != batch.size()) parts = null;
          }
          for (int k = 0; k < batch.size(); k++) {
            int idx = batch.get(k);
            String x = blocks.optJSONObject(idx).optString("x", "");
            String tr = null;
            if (parts != null) tr = parts[k].trim();
            else if (r.error == null && batch.size() == 1) tr = r.text;
            else {
              TrResult one = translateText(act, x, lang, incognito);
              if (one.error == null) tr = one.text;
              else {
                failed++;
                SpiderLog.log("browser-translate-fix3 page segment skip len="
                        + x.length() + " err=" + one.error);
              }
            }
            try {
              blocks.optJSONObject(idx).put("tr", tr != null ? tr : x);
            } catch (Throwable ignored) {}
            done++;
          }
          if (done >= textIdx.size() && failed == textIdx.size()) {
            error = "整页翻译失败，检查网络或代理后重试";
          }
          final int shown = done;
          new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
              bar.setProgress(shown);
              progressText.setText("整页翻译中 " + shown + "/"
                      + textIdx.size() + " 段…");
            }
          });
          try { Thread.sleep(250); } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            break;
          }
        }
        final String finalError = error;
        final boolean wasCancelled = cancelled[0];
        new Handler(Looper.getMainLooper()).post(new Runnable() {
          @Override
          public void run() {
            try { dialog.dismiss(); } catch (Throwable ignored) {}
            if (act.isFinishing()) return;
            if (wasCancelled) {
              Toast.makeText(act, "整页翻译已取消",
                      Toast.LENGTH_SHORT).show();
              return;
            }
            if (finalError != null) {
              Toast.makeText(act, finalError, Toast.LENGTH_LONG).show();
              return;
            }
            callback.onHtml(buildPageHtml(readerJson, origUrl, lang));
          }
        });
      }
    }).start();
  }

  private static String buildPageHtml(JSONObject readerJson, String origUrl,
                                      String lang) {
    String title = readerJson.optString("title", "整页翻译");
    JSONArray blocks = readerJson.optJSONArray("blocks");
    StringBuilder sb = new StringBuilder();
    sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
            .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
            .append("<title>").append(esc(title)).append("</title>")
            .append("<style>body{font-family:sans-serif;margin:0;padding:16px;line-height:1.7;font-size:17px}")
            .append("h1{font-size:24px}img{max-width:100%;height:auto;border-radius:6px}")
            .append(".bar{position:sticky;top:0;background:#fff;padding:8px 0;border-bottom:1px solid #ddd}")
            .append(".bar button{font-size:16px;padding:6px 14px;margin-right:8px;border-radius:16px;border:1px solid #999;background:#f5f5f5}")
            .append(".bar button.on{background:#333;color:#fff}")
            .append(".meta{color:#888;font-size:13px}blockquote{border-left:3px solid #ccc;margin-left:0;padding-left:12px;color:#555}")
            .append("pre{white-space:pre-wrap;background:#f5f5f5;padding:12px;border-radius:6px}</style></head><body>");
    sb.append("<div class=\"bar\"><button id=\"btr\" class=\"on\" onclick=\"showTr(true)\">译文</button>")
            .append("<button id=\"bor\" onclick=\"showTr(false)\">原文</button></div>");
    sb.append("<h1>").append(esc(title)).append("</h1>");
    sb.append("<div class=\"meta\">整页翻译 → ")
            .append(esc(LANG_NAMES[langIndex(lang)]))
            .append(" · <a href=\"").append(esc(origUrl))
            .append("\">原文网址</a></div>");
    if (blocks != null) {
      for (int i = 0; i < blocks.length(); i++) {
        JSONObject b = blocks.optJSONObject(i);
        if (b == null) continue;
        String t = b.optString("t", "p");
        if ("img".equals(t)) {
          sb.append("<p><img src=\"").append(esc(b.optString("src", "")))
                  .append("\" alt=\"").append(esc(b.optString("alt", "")))
                  .append("\"></p>");
          continue;
        }
        String orig = b.optString("x", "");
        String tr = b.optString("tr", "");
        if (tr.length() == 0) tr = orig;
        String tag = "p";
        if ("h".equals(t)) {
          int level = b.optInt("level", 2);
          if (level < 2) level = 2;
          if (level > 4) level = 4;
          tag = "h" + level;
        } else if ("li".equals(t)) tag = "li";
        else if ("q".equals(t)) tag = "blockquote";
        else if ("pre".equals(t)) tag = "pre";
        sb.append('<').append(tag).append(" class=\"seg\" data-tr=\"")
                .append(esc(tr)).append("\" data-or=\"").append(esc(orig))
                .append("\">").append(esc(tr))
                .append("</").append(tag).append('>');
      }
    }
    sb.append("<script>function showTr(tr){var segs=document.querySelectorAll('.seg');")
            .append("for(var i=0;i<segs.length;i++){segs[i].textContent=tr?segs[i].getAttribute('data-tr'):segs[i].getAttribute('data-or');}")
            .append("document.getElementById('btr').className=tr?'on':'';")
            .append("document.getElementById('bor').className=tr?'':'on';}</script>");
    sb.append("</body></html>");
    return sb.toString();
  }

  private static String esc(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;");
  }

  private static int dp(Context ctx, int v) {
    return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
  }
}
