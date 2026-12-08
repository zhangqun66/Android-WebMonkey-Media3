package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.MimeTypeMap;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 下载管理：列出在网页里点下载链接下过的文件（最新在最前），
 * 状态/进度/大小实时查系统 DownloadManager（记录本身存在
 * BrowserDownloads 里，只有编号/文件名/网址/时间）。
 * 点一条：下完的打开文件，没下完的提示状态。
 * 长按：打开 / 复制下载链接 / 删除（删时可选只删记录或连文件一起删）。
 * 入口：浏览器菜单“下载管理”。标题栏藏掉（跟历史记录页一样）。
 */
public class BrowserDownloadsActivity extends Activity {

    private List<BrowserDownloads.Entry> entries;
    private Map<Long, StatusInfo> statuses;
    private DownloadsAdapter adapter;
    private ListView listView;
    private TextView tvEmpty;
    private TextView tvCount;
    private TextView tvClear;
    private SpiderTheme theme;
    private final SimpleDateFormat timeFmt =
            new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            refresh();
            handler.postDelayed(this, 1500);
        }
    };

    /** 一条下载在 DownloadManager 那边的实时状态。 */
    private static final class StatusInfo {
        int status = -1;
        long downloaded = 0;
        long total = -1;
        String mediaType = null;
    }

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 系统状态栏高度（px）。下载管理页是全屏无标题栏的，顶部要留出这段，
     * 不然“‹ 返回 下载管理”那行会被状态栏（时间/电量那行）盖住。 */
    private static int statusBarHeight(Activity a) {
        try {
            int id = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return a.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {}
        return dp(a, 24);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        theme = SpiderTheme.load(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.bg);
        int pad = dp(this, 16);
        // 顶部多留一个状态栏高度，不然顶栏会被系统状态栏盖住。
        root.setPadding(pad, pad + statusBarHeight(this), pad, pad);

        // 顶栏：返回 + 标题 + 数量 + 清空
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvBack = new TextView(this);
        tvBack.setText("‹ 返回");
        tvBack.setTextSize(16);
        tvBack.setTextColor(theme.accent);
        tvBack.setPadding(0, dp(this, 8), dp(this, 12), dp(this, 8));
        tvBack.setForeground(SpiderTheme.ripple(this, true));
        tvBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        head.addView(tvBack);
        TextView tvTitle = new TextView(this);
        tvTitle.setText("下载管理");
        tvTitle.setTextSize(20);
        tvTitle.setTextColor(theme.text);
        tvTitle.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tvTitle.setLayoutParams(titleLp);
        head.addView(tvTitle);
        tvCount = new TextView(this);
        tvCount.setTextSize(13);
        tvCount.setTextColor(theme.textSub);
        head.addView(tvCount);
        tvClear = new TextView(this);
        tvClear.setText("清空");
        tvClear.setTextSize(14);
        tvClear.setTextColor(theme.accent);
        tvClear.setPadding(dp(this, 16), dp(this, 8), 0, dp(this, 8));
        tvClear.setForeground(SpiderTheme.ripple(this, true));
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClear(); }
        });
        head.addView(tvClear);
        root.addView(head);

        // 提示：长按才能看到复制/删除，不写出来没人知道。
        TextView tvHint = new TextView(this);
        tvHint.setText("点一条打开文件；长按一条：打开 / 复制下载链接 / 删除");
        tvHint.setTextSize(12);
        tvHint.setTextColor(theme.textSub);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.setMargins(0, dp(this, 8), 0, 0);
        tvHint.setLayoutParams(hintLp);
        root.addView(tvHint);

        tvEmpty = new TextView(this);
        tvEmpty.setTextSize(14);
        tvEmpty.setTextColor(theme.textSub);
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setPadding(0, dp(this, 48), 0, 0);
        tvEmpty.setVisibility(View.GONE);
        root.addView(tvEmpty);

        listView = new ListView(this);
        listView.setDivider(new ColorDrawable(0));
        listView.setDividerHeight(dp(this, 8));
        listView.setSelector(android.R.color.transparent);
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT);
        lvLp.setMargins(0, dp(this, 12), 0, 0);
        listView.setLayoutParams(lvLp);
        root.addView(listView);

        entries = BrowserDownloads.load(this);
        statuses = new HashMap<Long, StatusInfo>();
        adapter = new DownloadsAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= entries.size()) return;
                openEntry(entries.get(position));
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= entries.size()) return true;
                final BrowserDownloads.Entry e = entries.get(position);
                new AlertDialog.Builder(BrowserDownloadsActivity.this)
                        .setTitle(e.fileName)
                        .setItems(new String[]{"打开", "复制下载链接", "删除"}, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    openEntry(e);
                                } else if (which == 1) {
                                    copyText(e.url);
                                    Toast.makeText(BrowserDownloadsActivity.this, "下载链接已复制", Toast.LENGTH_SHORT).show();
                                } else {
                                    confirmDelete(e);
                                }
                            }
                        })
                        .show();
                return true;
            }
        });

        refresh();
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 页面开着时每 1.5 秒刷一次状态，下载进度不用手动刷新。
        handler.removeCallbacks(pollTask);
        handler.post(pollTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(pollTask);
    }

    private void refresh() {
        entries = BrowserDownloads.load(this);
        statuses = queryStatuses(entries);
        adapter.notifyDataSetChanged();
        int total = entries.size();
        tvCount.setText("共 " + total + " 条");
        tvClear.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
        boolean empty = entries.isEmpty();
        if (empty) {
            tvEmpty.setText("还没有下载记录\n在网页里点下载链接，文件会下到系统下载目录，这里能看到进度。");
        }
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** 一次查全部记录的状态（按 DownloadManager 编号），查不到的就不在表里。 */
    private Map<Long, StatusInfo> queryStatuses(List<BrowserDownloads.Entry> list) {
        Map<Long, StatusInfo> out = new HashMap<Long, StatusInfo>();
        if (list.isEmpty()) return out;
        Cursor cursor = null;
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return out;
            long[] ids = new long[list.size()];
            for (int i = 0; i < list.size(); i++) ids[i] = list.get(i).id;
            cursor = dm.query(new DownloadManager.Query().setFilterById(ids));
            if (cursor == null) return out;
            int iId = cursor.getColumnIndex(DownloadManager.COLUMN_ID);
            int iStatus = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            int iDownloaded = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
            int iTotal = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
            int iMediaType = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE);
            while (cursor.moveToNext()) {
                StatusInfo info = new StatusInfo();
                if (iStatus >= 0) info.status = cursor.getInt(iStatus);
                if (iDownloaded >= 0) info.downloaded = cursor.getLong(iDownloaded);
                if (iTotal >= 0) info.total = cursor.getLong(iTotal);
                if (iMediaType >= 0) info.mediaType = cursor.getString(iMediaType);
                if (iId >= 0) out.put(cursor.getLong(iId), info);
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    private String statusText(StatusInfo info) {
        // DownloadManager 那边查不到这条（比如在系统下载里删掉了），
        // 记录还在，但文件多半不在了，照实说，别装作下完了。
        if (info == null) return "文件已不在";
        switch (info.status) {
            case DownloadManager.STATUS_PENDING:
                return "等待下载";
            case DownloadManager.STATUS_RUNNING:
                if (info.total > 0) {
                    long percent = info.downloaded * 100 / info.total;
                    return "下载中 " + percent + "% · "
                            + formatSize(info.downloaded) + " / " + formatSize(info.total);
                }
                return "下载中 · 已下 " + formatSize(info.downloaded);
            case DownloadManager.STATUS_PAUSED:
                return "已暂停 · 已下 " + formatSize(info.downloaded);
            case DownloadManager.STATUS_SUCCESSFUL:
                return "已完成 · " + formatSize(info.total > 0 ? info.total : info.downloaded);
            case DownloadManager.STATUS_FAILED:
                return "下载失败";
            default:
                return "状态未知";
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 0) return "大小未知";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.1f GB", mb / 1024.0);
    }

    private void openEntry(BrowserDownloads.Entry e) {
        StatusInfo info = statuses.get(e.id);
        if (info == null) {
            Toast.makeText(this, "文件已不在，去系统下载目录看看", Toast.LENGTH_SHORT).show();
            return;
        }
        if (info.status == DownloadManager.STATUS_RUNNING
                || info.status == DownloadManager.STATUS_PENDING) {
            Toast.makeText(this, "还在下载中，下完再打开", Toast.LENGTH_SHORT).show();
            return;
        }
        if (info.status == DownloadManager.STATUS_PAUSED) {
            Toast.makeText(this, "下载已暂停", Toast.LENGTH_SHORT).show();
            return;
        }
        if (info.status == DownloadManager.STATUS_FAILED) {
            Toast.makeText(this, "这个文件下载失败了", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            Uri uri = (dm == null) ? null : dm.getUriForDownloadedFile(e.id);
            if (uri == null) {
                Toast.makeText(this, "文件打不开，去系统下载目录找找", Toast.LENGTH_SHORT).show();
                return;
            }
            String type = info.mediaType;
            if (type == null || type.length() == 0) type = guessMimeType(e.fileName);
            Intent in = new Intent(Intent.ACTION_VIEW);
            in.setDataAndType(uri, type);
            in.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(in);
        } catch (ActivityNotFoundException ex) {
            Toast.makeText(this, "没有能打开这个文件的应用", Toast.LENGTH_SHORT).show();
        } catch (Throwable ex) {
            Toast.makeText(this, "文件打不开，去系统下载目录找找", Toast.LENGTH_SHORT).show();
        }
    }

    private static String guessMimeType(String fileName) {
        try {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                String ext = fileName.substring(dot + 1).toLowerCase(Locale.US);
                String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (type != null && type.length() > 0) return type;
            }
        } catch (Throwable ignored) {}
        return "*/*";
    }

    private void confirmDelete(final BrowserDownloads.Entry e) {
        new AlertDialog.Builder(this)
                .setTitle("删除下载")
                .setMessage("“" + e.fileName + "”\n只删记录：列表里没了，文件还留在下载目录。\n"
                        + "连文件一起删：文件也删掉；正在下载的会停掉。")
                .setPositiveButton("连文件一起删", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                            if (dm != null) dm.remove(e.id);
                        } catch (Throwable ignored) {}
                        BrowserDownloads.remove(BrowserDownloadsActivity.this, e.id);
                        refresh();
                        Toast.makeText(BrowserDownloadsActivity.this, "已删除", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("只删记录", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        BrowserDownloads.remove(BrowserDownloadsActivity.this, e.id);
                        refresh();
                        Toast.makeText(BrowserDownloadsActivity.this, "记录已删除，文件保留", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空下载记录")
                .setMessage("只清列表记录，下载好的文件还留在系统下载目录里，正在下载的也不会停。确定清空？")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        BrowserDownloads.clear(BrowserDownloadsActivity.this);
                        refresh();
                        Toast.makeText(BrowserDownloadsActivity.this, "已清空记录，文件保留", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", s));
        } catch (Throwable ignored) {}
    }

    private class DownloadsAdapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Object getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView tvName;
            TextView tvStatus;
            TextView tvTime;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                tvName = (TextView) row.getChildAt(0);
                tvStatus = (TextView) row.getChildAt(1);
                tvTime = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(BrowserDownloadsActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(SpiderTheme.card(
                        BrowserDownloadsActivity.this, theme, 12));
                row.setForeground(SpiderTheme.ripple(
                        BrowserDownloadsActivity.this, true));
                int p = dp(BrowserDownloadsActivity.this, 14);
                row.setPadding(p, p, p, p);
                tvName = new TextView(BrowserDownloadsActivity.this);
                tvName.setTextSize(16);
                tvName.setTextColor(theme.text);
                tvName.getPaint().setFakeBoldText(true);
                tvName.setSingleLine(true);
                tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(tvName);
                tvStatus = new TextView(BrowserDownloadsActivity.this);
                tvStatus.setTextSize(13);
                tvStatus.setTextColor(theme.textSub);
                tvStatus.setSingleLine(true);
                tvStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                statusLp.setMargins(0, dp(BrowserDownloadsActivity.this, 4), 0, 0);
                tvStatus.setLayoutParams(statusLp);
                row.addView(tvStatus);
                tvTime = new TextView(BrowserDownloadsActivity.this);
                tvTime.setTextSize(12);
                tvTime.setTextColor(theme.textSub);
                LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                timeLp.setMargins(0, dp(BrowserDownloadsActivity.this, 2), 0, 0);
                tvTime.setLayoutParams(timeLp);
                row.addView(tvTime);
            }
            BrowserDownloads.Entry e = entries.get(position);
            tvName.setText(e.fileName);
            tvStatus.setText(statusText(statuses.get(e.id)));
            tvTime.setText(e.time > 0 ? timeFmt.format(new Date(e.time)) : "");
            return row;
        }
    }
}
