package com.github.warren_bank.webmonkey;

import com.github.warren_bank.webmonkey.spider.SpiderTheme;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 历史记录：列出浏览过的网页（最新在最前），点一下在浏览器里打开，
 * 长按可复制网址或删除，顶部可搜索、清空全部。
 * 入口：浏览器菜单“历史记录”。标题栏藏掉（跟收藏管理页一样）。
 */
public class BrowserHistoryActivity extends Activity {

    private List<BrowserHistory.Entry> entries;
    private HistoryAdapter adapter;
    private ListView listView;
    private TextView tvEmpty;
    private TextView tvCount;
    private TextView tvClear;
    private EditText etSearch;
    private SpiderTheme theme;
    private final SimpleDateFormat timeFmt =
            new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 系统状态栏高度（px）。历史记录页是全屏无标题栏的，顶部要留出这段，
     * 不然“‹ 返回 历史记录”那行会被状态栏（时间/电量那行）盖住。 */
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
        tvTitle.setText("◷ 浏览历史"); // bookmark-history-split-fix1: 只读浏览器历史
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

        // 搜索框：按标题/网址过滤，边输边筛。
        etSearch = new EditText(this);
        etSearch.setHint("搜索历史（标题或网址）");
        etSearch.setSingleLine(true);
        etSearch.setTextSize(15);
        etSearch.setTextColor(theme.text);
        etSearch.setHintTextColor(theme.textSub);
        etSearch.setBackground(SpiderTheme.roundedStroke(
                this, theme.inputBg, theme.border, 20));
        etSearch.setPadding(dp(this, 16), dp(this, 12), dp(this, 16), dp(this, 12));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        searchLp.setMargins(0, dp(this, 12), 0, 0);
        etSearch.setLayoutParams(searchLp);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh(); }
        });
        root.addView(etSearch);

        // 提示：长按才能看到复制/删除，不写出来没人知道。
        TextView tvHint = new TextView(this);
        tvHint.setText("长按一条：打开 / 复制网址 / 删除");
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

        entries = BrowserHistory.load(this);
        adapter = new HistoryAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= entries.size()) return;
                openEntry(entries.get(position).url);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= entries.size()) return true;
                final BrowserHistory.Entry e = entries.get(position);
                new AlertDialog.Builder(BrowserHistoryActivity.this)
                        .setTitle(e.title)
                        .setItems(new String[]{"打开", "复制网址", "删除"}, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    openEntry(e.url);
                                } else if (which == 1) {
                                    copyText(e.url);
                                    Toast.makeText(BrowserHistoryActivity.this, "网址已复制", Toast.LENGTH_SHORT).show();
                                } else {
                                    BrowserHistory.remove(BrowserHistoryActivity.this, e.url);
                                    refresh();
                                    Toast.makeText(BrowserHistoryActivity.this, "已删除", Toast.LENGTH_SHORT).show();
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

    private void refresh() {
        String keyword = etSearch == null ? "" : etSearch.getText().toString();
        entries = BrowserHistory.search(this, keyword);
        adapter.notifyDataSetChanged();
        int total = BrowserHistory.load(this).size();
        tvCount.setText(total + " 条历史");
        tvClear.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
        boolean empty = entries.isEmpty();
        if (empty) {
            tvEmpty.setText(keyword.trim().length() > 0
                    ? "没找到匹配的历史"
                    : "还没有历史记录\n在浏览器里打开网页，这里会自动记下来。");
        }
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("全部历史记录都会删掉，删了找不回来。确定清空？")
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        BrowserHistory.clear(BrowserHistoryActivity.this);
                        refresh();
                        Toast.makeText(BrowserHistoryActivity.this, "已清空", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openEntry(String url) {
        try {
            Intent in = new Intent(BrowserHistoryActivity.this, BrowserActivity.class);
            in.setAction(Intent.ACTION_VIEW);
            in.setData(Uri.parse(url));
            in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(in);
            finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开这个网址", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyText(String s) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", s));
        } catch (Throwable ignored) {}
    }

    private class HistoryAdapter extends BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Object getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView tvTitle;
            TextView tvUrl;
            TextView tvTime;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                tvTitle = (TextView) row.getChildAt(0);
                tvUrl = (TextView) row.getChildAt(1);
                tvTime = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(BrowserHistoryActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(SpiderTheme.card(
                        BrowserHistoryActivity.this, theme, 12));
                row.setForeground(SpiderTheme.ripple(
                        BrowserHistoryActivity.this, true));
                int p = dp(BrowserHistoryActivity.this, 14);
                row.setPadding(p, p, p, p);
                tvTitle = new TextView(BrowserHistoryActivity.this);
                tvTitle.setTextSize(16);
                tvTitle.setTextColor(theme.text);
                tvTitle.getPaint().setFakeBoldText(true);
                tvTitle.setSingleLine(true);
                tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(tvTitle);
                tvUrl = new TextView(BrowserHistoryActivity.this);
                tvUrl.setTextSize(13);
                tvUrl.setTextColor(theme.textSub);
                tvUrl.setSingleLine(true);
                tvUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                urlLp.setMargins(0, dp(BrowserHistoryActivity.this, 4), 0, 0);
                tvUrl.setLayoutParams(urlLp);
                row.addView(tvUrl);
                tvTime = new TextView(BrowserHistoryActivity.this);
                tvTime.setTextSize(12);
                tvTime.setTextColor(theme.textSub);
                LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                timeLp.setMargins(0, dp(BrowserHistoryActivity.this, 2), 0, 0);
                tvTime.setLayoutParams(timeLp);
                row.addView(tvTime);
            }
            BrowserHistory.Entry e = entries.get(position);
            tvTitle.setText(e.title);
            tvUrl.setText(e.url);
            tvTime.setText(e.time > 0 ? timeFmt.format(new Date(e.time)) : "");
            return row;
        }
    }
}
