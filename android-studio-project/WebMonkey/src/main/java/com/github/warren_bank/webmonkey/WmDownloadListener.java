package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.R;
import com.github.warren_bank.webmonkey.util.SaveFileHelper;

import at.pardus.android.webview.gm.util.CacheFileHelper;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

/**
 * 浏览器下载监听：网页里点下载链接时 WebView 调这里。
 * http/https 改走系统 DownloadManager（免存储权限、自带进度/完成
 * 通知，存到系统“下载”目录），并记一条到 BrowserDownloads，
 * 菜单“下载管理”里能看进度、打开、删除。以前是自己下到缓存再
 * 弹 SAF 选位置，下载完找不到文件、也没进度。
 * data: 内嵌数据没有网址可下，保留原来的确认 + 选保存位置流程；
 * blob: 是网页内存里的数据，存不了，给个提示。
 * 注意 GM 脚本的 GM_download 不走这里，它在 WmJsApi 里直接调
 * SaveFileHelper，跟这里互不影响。
 */
public class WmDownloadListener implements DownloadListener {

  public Activity activity;
  public WebView  webview;

  public WmDownloadListener(Activity activity, WebView webview) {
    this.activity = activity;
    this.webview  = webview;
  }

  @Override
  public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
    if (TextUtils.isEmpty(url) || (url.length() < 6)) return;

    String protocol = url.substring(0, 6).toLowerCase();
    boolean is_http = protocol.startsWith("http:") || protocol.startsWith("https:");
    boolean is_data = protocol.startsWith("data:");
    boolean is_blob = protocol.startsWith("blob:");

    if (is_blob) {
      Toast.makeText(activity, "这种下载存不了", Toast.LENGTH_SHORT).show();
      return;
    }
    if (!is_http && !is_data) return;

    if (is_http) {
      String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
      downloadViaManager(url, userAgent, mimetype, fileName);
      return;
    }

    // data: 内嵌数据：保留原来的确认弹窗，确认后选保存位置。
    new AlertDialog.Builder(activity)
      .setTitle(R.string.alertdialog_downloadlistener_title)
      .setMessage("data: URI")
      .setPositiveButton(R.string.alertdialog_downloadlistener_label_button_positive, new DialogInterface.OnClickListener() {
        public void onClick(DialogInterface dialog, int id) {
          String _contentDisposition = TextUtils.isEmpty(contentDisposition) ? "attachment;filename=\"data\"" : contentDisposition;
          String fileName = URLUtil.guessFileName(null, _contentDisposition, mimetype);
          downloadDataUri(url, fileName);
        }
      })
      .setNegativeButton(R.string.alertdialog_downloadlistener_label_button_negative, null)
      .show();
  }

  private void downloadViaManager(String url, String userAgent, String mimetype, String fileName) {
    try {
      if (TextUtils.isEmpty(fileName)) fileName = "download";
      // 文件名里不能带路径分隔符（Content-Disposition 里可能有），换成下划线。
      fileName = fileName.replace('\\', '_').replace('/', '_');

      DownloadManager.Request request =
              new DownloadManager.Request(Uri.parse(url));
      // 带上 Referer/UA/Cookie：很多站防盗链或要登录态，
      // 不带会 403，或者下回来的是登录页。
      try {
        String pageUrl = (webview == null) ? null : webview.getUrl();
        if (!TextUtils.isEmpty(pageUrl)) {
          request.addRequestHeader("Referer", pageUrl);
        }
      } catch (Throwable ignored) {}
      String ua = userAgent;
      if (TextUtils.isEmpty(ua)) {
        try {
          ua = webview.getSettings().getUserAgentString();
        } catch (Throwable ignored) {}
      }
      if (!TextUtils.isEmpty(ua)) {
        request.addRequestHeader("User-Agent", ua);
      }
      try {
        String cookie = CookieManager.getInstance().getCookie(url);
        if (!TextUtils.isEmpty(cookie)) {
          request.addRequestHeader("Cookie", cookie);
        }
      } catch (Throwable ignored) {}
      if (!TextUtils.isEmpty(mimetype) && !"*/*".equals(mimetype)) {
        request.setMimeType(mimetype);
      }
      request.setTitle(fileName);
      request.setDescription("正在下载");
      request.setNotificationVisibility(
              DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
      if (Build.VERSION.SDK_INT >= 29) {
        // Android 10+：系统“下载”目录免权限（DownloadManager 是系统服务）。
        request.setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS, fileName);
      } else {
        // 老系统写公共目录要存储权限（不加新权限），退到应用自己的
        // 外部下载目录，免权限，就是位置深一点。
        request.setDestinationInExternalFilesDir(
                activity, Environment.DIRECTORY_DOWNLOADS, fileName);
      }
      DownloadManager dm =
              (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
      if (dm == null) throw new IllegalStateException("no download manager");
      long id = dm.enqueue(request);
      BrowserDownloads.record(activity, id, fileName, url);
      Toast.makeText(activity, "开始下载：" + fileName, Toast.LENGTH_SHORT).show();
    } catch (Throwable e) {
      Toast.makeText(activity, "下载失败", Toast.LENGTH_SHORT).show();
    }
  }

  private void downloadDataUri(String url, String fileName) {
    try {
      String cacheUUID = String.valueOf(System.currentTimeMillis());
      String mimeType  = "*/*";

      int index_start, index_end;

      // MIME-type
      index_start = 5;
      index_end   = url.indexOf(';', index_start);
      if (index_end != -1) {
        mimeType = url.substring(index_start, index_end).trim();
      }

      // encoding
      boolean isBase64Encoding = false;
      index_end = url.indexOf(',', index_start);
      if (index_end != -1) {
        index_start = url.lastIndexOf(';', index_end);
        if (index_start != -1) {
          isBase64Encoding = url.substring(index_start + 1, index_end).trim().toLowerCase().equals("base64");
        }
      }

      // data
      String data = null;
      if (index_end != -1) {
        data = url.substring(index_end + 1);
      }
      if (TextUtils.isEmpty(data)) return;

      if (isBase64Encoding) {
        CacheFileHelper.write(activity, cacheUUID, data);
      }
      else {
        CacheFileHelper.write(activity, cacheUUID, data.getBytes("UTF-8"));
      }

      SaveFileHelper.Download download = new SaveFileHelper.Download(cacheUUID, mimeType);
      SaveFileHelper.showFilePicker(activity, download, fileName);
    }
    catch(Exception e) {
    }
  }

}
