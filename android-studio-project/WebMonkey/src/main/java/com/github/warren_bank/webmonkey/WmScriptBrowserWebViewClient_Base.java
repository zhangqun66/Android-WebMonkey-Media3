package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.settings.SettingsUtils;

import at.pardus.android.webview.gm.run.WebViewClientGm;
import at.pardus.android.webview.gm.run.WebViewGm;
import at.pardus.android.webview.gm.store.ScriptStore;
import at.pardus.android.webview.gm.store.ui.ScriptBrowser;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.net.http.SslError;
import android.os.Build;
import android.webkit.SslErrorHandler;
import android.webkit.WebView;

public class WmScriptBrowserWebViewClient_Base extends ScriptBrowser.ScriptBrowserWebViewClientGm implements SharedPreferences.OnSharedPreferenceChangeListener {
  protected Context context;

  public WmScriptBrowserWebViewClient_Base(Context context, WebViewGm webView) throws Exception {
    this(
      context,
      (ScriptBrowser.ScriptBrowserWebViewClientGm) webView.getWebViewClient()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptBrowser.ScriptBrowserWebViewClientGm webViewClient) {
    this(
      context,
      webViewClient.getScriptStore(),
      webViewClient.getJsBridgeName(),
      webViewClient.getSecret(),
      webViewClient.getScriptBrowser()
    );
  }

  public WmScriptBrowserWebViewClient_Base(Context context, ScriptStore scriptStore, String jsBridgeName, String secret, ScriptBrowser scriptBrowser) {
    super(scriptStore, jsBridgeName, secret, scriptBrowser);

    this.context = context;

    updateRunAtDocumentEndImplementation();
    SettingsUtils.getPrefs(context).registerOnSharedPreferenceChangeListener(this);
  }

  private void updateRunAtDocumentEndImplementation() {
    SettingsUtils.DocumentEndImplementation runAtDocumentEndImplementation = SettingsUtils.getRunAtDocumentEndImplementation(context);

    emulateOnPageFinished = (runAtDocumentEndImplementation == SettingsUtils.DocumentEndImplementation.document_domcontentloaded);
  }

  @Override
  public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
    if (context.getString(R.string.pref_run_at_document_end_implementation_key).equals(key)) {
      updateRunAtDocumentEndImplementation();
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Media3: hand every page's <video> over to the native player
  // ---------------------------------------------------------------------------------------------

  @Override
  public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
    super.onPageStarted(view, url, favicon);
    // early injection so the page's own scripts cannot grab play() first
    Media3Injector.inject(view);
  }

  @Override
  public void onPageFinished(WebView view, String url) {
    super.onPageFinished(view, url);
    // re-inject after DOM is ready (idempotent), and for single-page-app navigations
    Media3Injector.inject(view, 150);
  }

  @Override
  public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
    Media3Sniffer.note(url);
    return super.shouldInterceptRequest(view, url);
  }

  @Override
  public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
    if (request != null && request.getUrl() != null) {
      Media3Sniffer.note(request.getUrl().toString());
    }
    return super.shouldInterceptRequest(view, request);
  }

  // ---------------------------------------------------------------------------------------------
  // Media3: a link that points straight at a stream/file would leave the WebView on a blank
  // page (video sites do this a lot). Play it natively instead.
  // ---------------------------------------------------------------------------------------------

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, String url) {
    if (handOffNavigation(view, url)) return true;
    return super.shouldOverrideUrlLoading(view, url);
  }

  @Override
  public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
    if (request != null && request.getUrl() != null) {
      if (handOffNavigation(view, request.getUrl().toString())) return true;
    }
    return super.shouldOverrideUrlLoading(view, request);
  }

  private boolean handOffNavigation(WebView view, String url) {
    if (url == null || url.isEmpty()) return false;

    try {
      if (!(context instanceof android.app.Activity)) return false;
      if (!SettingsUtils.isMedia3Enabled(context)) return false;
    } catch (Exception e) {
      return false;
    }

    String lower = url.toLowerCase(java.util.Locale.US);
    int cut = lower.indexOf('?');
    if (cut < 0) cut = lower.indexOf('#');
    String path = (cut < 0) ? lower : lower.substring(0, cut);

    boolean manifest = path.endsWith(".m3u8") || path.endsWith(".mpd");
    boolean file = path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
      || path.endsWith(".flv") || path.endsWith(".m4v") || path.endsWith(".mov");

    // a page URL never ends like this; only media links are taken over
    if (!manifest && !file) return false;

    String ua = null;
    String page = null;
    String cookie = null;
    try { ua = view.getSettings().getUserAgentString(); } catch (Exception ignored) {}
    try { page = view.getUrl(); } catch (Exception ignored) {}
    try { cookie = android.webkit.CookieManager.getInstance().getCookie(url); } catch (Exception ignored) {}

    return Media3Launcher.launch((android.app.Activity) context, url, page, ua, cookie);
  }

  @Override
  public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
    String behavior = SettingsUtils.getBadSslPageloadBehavior(context);

    if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_ask)))
      askBadSslPageloadBehavior(handler, error);
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_proceed)))
      handler.proceed();
    else if (behavior.equals(context.getString(R.string.pref_pageloadbehavior_array_value_cancel)))
      handler.cancel();
    else
      handler.cancel();
  }

  private void askBadSslPageloadBehavior(SslErrorHandler handler, SslError error) {
    AlertDialog.Builder builder = new AlertDialog.Builder(context);

    StringBuilder sb = new StringBuilder();

    int error_code = error.getPrimaryError();
    switch(error_code) {
      case SslError.SSL_DATE_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_date_invalid));
        break;
      case SslError.SSL_EXPIRED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_expired));
        break;
      case SslError.SSL_IDMISMATCH:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_idmismatch));
        break;
      case SslError.SSL_INVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_invalid));
        break;
      case SslError.SSL_NOTYETVALID:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_notyetvalid));
        break;
      case SslError.SSL_UNTRUSTED:
        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_reason_ssl_untrusted));
        break;
    }

    if (Build.VERSION.SDK_INT >= 14) {
      String url = error.getUrl();

      if ((url != null) && !url.isEmpty()) {
        if (sb.length() > 0) {
          sb.append("\n\n");
        }

        sb.append(context.getString(R.string.alertdialog_badssl_pageloadbehavior_label_url));
        sb.append("\n");
        sb.append(url);
      }
    }

    if (sb.length() > 0) {
      builder.setMessage(sb.toString());
    }

    builder
      .setTitle(
        R.string.alertdialog_badssl_pageloadbehavior_title
      )
      .setPositiveButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_positive,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.proceed();
          }
        }
      )
      .setNegativeButton(
        R.string.alertdialog_badssl_pageloadbehavior_label_button_negative,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            handler.cancel();
          }
        }
      )
      .show();
  }
}
