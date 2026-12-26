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
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 收藏管理：列出收藏的网页，点一下在浏览器里打开，长按可编辑/
 * 复制网址/移动到文件夹/删除。入口：浏览器菜单“收藏管理”。
 * 标题栏藏掉（跟浏览器/阅读主页面一样）。
 *
 * 文件夹（P2-4）：顶部一排筛选（全部/未分类/各文件夹），长按
 * 文件夹名可改名/删除（删除时里面书签移回未分类）；顶栏导入/
 * 导出走 SAF，JSON 是我们自己的格式，HTML 是 Netscape 格式
 * （Chrome 能导入）。
 */
public class BrowserBookmarkActivity extends Activity {

    // SAF 导入导出的 requestCode（本页自己的 onActivityResult，
    // 取没人用的段，避开文件选择 3/4/5、备份 1/2、权限 7101）。
    private static final int REQ_EXPORT = 7201;
    private static final int REQ_IMPORT = 7202;

    private List<BrowserBookmarks.Bookmark> allBookmarks;
    private List<BrowserBookmarks.Bookmark> bookmarks;
    // 当前筛选：null=全部，""=未分类，其它=文件夹名。
    private String filterFolder;
    private BookmarkAdapter adapter;
    private ListView listView;
    private TextView tvEmpty;
    private TextView tvCount;
    private LinearLayout chipsRow;
    private SpiderTheme theme;
    // 导出选完格式等 SAF 回来要写的内容。
    private String pendingExportContent;

    private static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 系统状态栏高度（px）。收藏管理页是全屏无标题栏的，顶部要留出这段，
     * 不然“‹ 返回 收藏管理”那行会被状态栏（时间/电量那行）盖住。 */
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

        // 顶栏：返回 + 标题 + 数量 + 导入/导出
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
        tvTitle.setText("★ 收藏书签"); // bookmark-history-split-fix1: 只读收藏存储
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
        head.addView(headButton("导入", new View.OnClickListener() {
            @Override public void onClick(View v) { startImport(); }
        }));
        head.addView(headButton("导出", new View.OnClickListener() {
            @Override public void onClick(View v) { showExportDialog(); }
        }));
        root.addView(head);

        // 文件夹筛选行：全部 / 未分类 / 各文件夹，横向滚动。
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsScroll.addView(chipsRow);
        LinearLayout.LayoutParams chipsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipsLp.setMargins(0, dp(this, 10), 0, 0);
        chipsScroll.setLayoutParams(chipsLp);
        root.addView(chipsScroll);

        // 提示：长按才能看到编辑/删除，不写出来没人知道。
        TextView tvHint = new TextView(this);
        tvHint.setText("长按一条：打开 / 编辑 / 复制网址 / 移动到文件夹 / 删除；长按文件夹名可改名/删除");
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

        bookmarks = new ArrayList<BrowserBookmarks.Bookmark>();
        adapter = new BookmarkAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= bookmarks.size()) return;
                openBookmark(bookmarks.get(position).url);
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= bookmarks.size()) return true;
                final BrowserBookmarks.Bookmark b = bookmarks.get(position);
                new AlertDialog.Builder(BrowserBookmarkActivity.this)
                        .setTitle(b.title)
                        .setItems(new String[]{"打开", "编辑", "复制网址", "移动到文件夹", "删除"},
                                new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) {
                                    openBookmark(b.url);
                                } else if (which == 1) {
                                    showEditDialog(b);
                                } else if (which == 2) {
                                    copyText(b.url);
                                    Toast.makeText(BrowserBookmarkActivity.this, "网址已复制", Toast.LENGTH_SHORT).show();
                                } else if (which == 3) {
                                    showMoveDialog(b);
                                } else {
                                    BrowserBookmarks.remove(BrowserBookmarkActivity.this, b.url);
                                    refresh();
                                    Toast.makeText(BrowserBookmarkActivity.this, "已删除", Toast.LENGTH_SHORT).show();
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

    private TextView headButton(String text, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(theme.accent);
        tv.setPadding(dp(this, 12), dp(this, 8), 0, dp(this, 8));
        tv.setForeground(SpiderTheme.ripple(this, true));
        tv.setOnClickListener(listener);
        return tv;
    }

    private void refresh() {
        allBookmarks = BrowserBookmarks.load(this);
        // 当前筛选的文件夹被删/改名后不存在了，回到全部。
        if (filterFolder != null && filterFolder.length() > 0
                && !BrowserBookmarks.folders(this).contains(filterFolder)) {
            filterFolder = null;
        }
        bookmarks = new ArrayList<BrowserBookmarks.Bookmark>();
        for (BrowserBookmarks.Bookmark b : allBookmarks) {
            if (filterFolder == null || b.folder.equals(filterFolder)) bookmarks.add(b);
        }
        buildChips();
        adapter.notifyDataSetChanged();
        tvCount.setText(bookmarks.size() + " 个书签");
        boolean empty = bookmarks.isEmpty();
        if (empty) {
            tvEmpty.setText(allBookmarks.isEmpty()
                    ? "还没有收藏\n在浏览器里打开网页，点菜单“收藏当前页”就能加进来。"
                    : "这个文件夹里还没有收藏");
        }
        tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    /** 文件夹筛选行：全部/未分类/各文件夹，选中高亮，长按文件夹改名/删除。 */
    private void buildChips() {
        chipsRow.removeAllViews();
        addChip("全部", null);
        addChip("未分类", "");
        for (String folder : BrowserBookmarks.folders(this)) {
            addChip(folder, folder);
        }
    }

    private void addChip(String label, final String value) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(14);
        boolean selected = (value == null && filterFolder == null)
                || (value != null && value.equals(filterFolder));
        chip.setTextColor(selected ? theme.accentText : theme.text);
        chip.setBackground(SpiderTheme.rounded(this,
                selected ? theme.accent : theme.card, 16));
        chip.setForeground(SpiderTheme.ripple(this, true));
        chip.setPadding(dp(this, 14), dp(this, 8), dp(this, 14), dp(this, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(this, 8), 0);
        chip.setLayoutParams(lp);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                filterFolder = value;
                refresh();
            }
        });
        if (value != null && value.length() > 0) {
            chip.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    showFolderDialog(value);
                    return true;
                }
            });
        }
        chipsRow.addView(chip);
    }

    /** 长按文件夹名：改名 / 删除（删除时书签移回未分类）。 */
    private void showFolderDialog(final String folder) {
        new AlertDialog.Builder(this)
                .setTitle("文件夹「" + folder + "」")
                .setItems(new String[]{"改名", "删除文件夹"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            showRenameFolderDialog(folder);
                        } else {
                            new AlertDialog.Builder(BrowserBookmarkActivity.this)
                                    .setTitle("删除文件夹「" + folder + "」？")
                                    .setMessage("里面的书签会移回未分类，不会删除书签。")
                                    .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int w) {
                                            int moved = BrowserBookmarks.deleteFolder(
                                                    BrowserBookmarkActivity.this, folder);
                                            if (folder.equals(filterFolder)) filterFolder = null;
                                            refresh();
                                            Toast.makeText(BrowserBookmarkActivity.this,
                                                    "已删除文件夹，" + moved + " 条移回未分类",
                                                    Toast.LENGTH_SHORT).show();
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                        }
                    }
                })
                .show();
    }

    private void showRenameFolderDialog(final String folder) {
        final EditText et = new EditText(this);
        et.setText(folder);
        et.setSelection(folder.length());
        et.setTextColor(theme.text);
        int p = dp(this, 16);
        LinearLayout form = new LinearLayout(this);
        form.setPadding(p, p, p, p);
        form.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("文件夹改名")
                .setView(form)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) {
                            Toast.makeText(BrowserBookmarkActivity.this,
                                    "文件夹名不能为空", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (BrowserBookmarks.renameFolder(
                                BrowserBookmarkActivity.this, folder, name)) {
                            if (folder.equals(filterFolder)) filterFolder = name;
                            refresh();
                            Toast.makeText(BrowserBookmarkActivity.this,
                                    "已改名", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 移动到文件夹：未分类/现有文件夹/新建文件夹。 */
    private void showMoveDialog(final BrowserBookmarks.Bookmark b) {
        final List<String> folders = BrowserBookmarks.folders(this);
        final List<String> labels = new ArrayList<String>();
        final List<String> values = new ArrayList<String>();
        labels.add("未分类" + (b.folder.length() == 0 ? "（当前）" : ""));
        values.add("");
        for (String f : folders) {
            labels.add(f + (f.equals(b.folder) ? "（当前）" : ""));
            values.add(f);
        }
        labels.add("＋ 新建文件夹…");
        values.add(null);
        new AlertDialog.Builder(this)
                .setTitle("移动到文件夹")
                .setItems(labels.toArray(new String[labels.size()]),
                        new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String target = values.get(which);
                        if (target == null) {
                            showNewFolderDialog(new FolderPicked() {
                                @Override public void onPicked(String folder) {
                                    moveBookmark(b, folder);
                                }
                            });
                        } else {
                            moveBookmark(b, target);
                        }
                    }
                })
                .show();
    }

    private void moveBookmark(BrowserBookmarks.Bookmark b, String folder) {
        if (BrowserBookmarks.moveToFolder(this, b.url, folder)) {
            refresh();
            Toast.makeText(this, folder.length() == 0
                    ? "已移到未分类" : "已移到「" + folder + "」",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private interface FolderPicked {
        void onPicked(String folder);
    }

    private void showNewFolderDialog(final FolderPicked picked) {
        final EditText et = new EditText(this);
        et.setHint("文件夹名");
        et.setTextColor(theme.text);
        et.setHintTextColor(theme.textSub);
        int p = dp(this, 16);
        LinearLayout form = new LinearLayout(this);
        form.setPadding(p, p, p, p);
        form.addView(et);
        new AlertDialog.Builder(this)
                .setTitle("新建文件夹")
                .setView(form)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) {
                            Toast.makeText(BrowserBookmarkActivity.this,
                                    "文件夹名不能为空", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        picked.onPicked(name);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- 导入导出（P2-4）：SAF 选位置/选文件 ----

    private void showExportDialog() {
        if (allBookmarks == null || allBookmarks.isEmpty()) {
            Toast.makeText(this, "还没有收藏可导出", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("导出书签（共 " + allBookmarks.size() + " 条）")
                .setItems(new String[]{"JSON 格式（本应用导入用）", "HTML 格式（Chrome 能导入）"},
                        new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        boolean json = (which == 0);
                        pendingExportContent = json
                                ? BrowserBookmarks.exportJson(BrowserBookmarkActivity.this)
                                : BrowserBookmarks.exportHtml(BrowserBookmarkActivity.this);
                        Intent in = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        in.addCategory(Intent.CATEGORY_OPENABLE);
                        in.setType(json ? "application/json" : "text/html");
                        in.putExtra(Intent.EXTRA_TITLE,
                                json ? "bookmarks.json" : "bookmarks.html");
                        try {
                            startActivityForResult(in, REQ_EXPORT);
                        } catch (Throwable e) {
                            Toast.makeText(BrowserBookmarkActivity.this,
                                    "打不开文件选择", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .show();
    }

    private void startImport() {
        Intent in = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        in.addCategory(Intent.CATEGORY_OPENABLE);
        in.setType("*/*");
        try {
            startActivityForResult(in, REQ_IMPORT);
        } catch (Throwable e) {
            Toast.makeText(this, "打不开文件选择", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQ_EXPORT) {
            boolean ok = false;
            OutputStream out = null;
            try {
                out = getContentResolver().openOutputStream(uri);
                if (out != null && pendingExportContent != null) {
                    out.write(pendingExportContent.getBytes("UTF-8"));
                    out.flush();
                    ok = true;
                }
            } catch (Throwable ignored) {
            } finally {
                try { if (out != null) out.close(); } catch (Throwable ignored) {}
                pendingExportContent = null;
            }
            Toast.makeText(this, ok ? "书签已导出" : "导出失败",
                    Toast.LENGTH_SHORT).show();
        } else if (requestCode == REQ_IMPORT) {
            String content = readText(uri);
            if (content == null) {
                Toast.makeText(this, "读不了这个文件", Toast.LENGTH_SHORT).show();
                return;
            }
            int[] result = BrowserBookmarks.importData(this, content);
            if (result == null) {
                Toast.makeText(this, "这个文件不是书签 JSON/HTML",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            refresh();
            Toast.makeText(this, "导入完成：新增 " + result[0]
                    + " 条，跳过已有的 " + result[1] + " 条",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 读 SAF 选中的文件全文（上限 10MB，书签文件远用不到）。 */
    private String readText(Uri uri) {
        InputStream in = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 10 * 1024 * 1024) return null;
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
    }

    private void openBookmark(String url) {
        try {
            Intent in = new Intent(BrowserBookmarkActivity.this, BrowserActivity.class);
            in.setAction(Intent.ACTION_VIEW);
            in.setData(Uri.parse(url));
            in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(in);
            finish();
        } catch (Throwable e) {
            Toast.makeText(this, "打不开这个网址", Toast.LENGTH_SHORT).show();
        }
    }

    /** 编辑收藏：标题、网址、文件夹都能改，网址不能为空。 */
    private void showEditDialog(final BrowserBookmarks.Bookmark b) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = dp(this, 16);
        form.setPadding(p, p, p, p);
        final EditText etTitle = new EditText(this);
        etTitle.setText(b.title);
        etTitle.setHint("标题");
        etTitle.setTextColor(theme.text);
        etTitle.setHintTextColor(theme.textSub);
        form.addView(etTitle);
        final EditText etUrl = new EditText(this);
        etUrl.setText(b.url);
        etUrl.setHint("网址");
        etUrl.setTextColor(theme.text);
        etUrl.setHintTextColor(theme.textSub);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        urlLp.setMargins(0, dp(this, 12), 0, 0);
        etUrl.setLayoutParams(urlLp);
        form.addView(etUrl);
        final EditText etFolder = new EditText(this);
        etFolder.setText(b.folder);
        etFolder.setHint("文件夹（空 = 未分类）");
        etFolder.setTextColor(theme.text);
        etFolder.setHintTextColor(theme.textSub);
        LinearLayout.LayoutParams folderLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        folderLp.setMargins(0, dp(this, 12), 0, 0);
        etFolder.setLayoutParams(folderLp);
        form.addView(etFolder);
        new AlertDialog.Builder(this)
                .setTitle("编辑收藏")
                .setView(form)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String t = etTitle.getText().toString().trim();
                        String u = etUrl.getText().toString().trim();
                        String f = etFolder.getText().toString().trim();
                        if (u.length() == 0) {
                            Toast.makeText(BrowserBookmarkActivity.this, "网址不能为空", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        BrowserBookmarks.update(BrowserBookmarkActivity.this, b.url, t, u, f);
                        refresh();
                        Toast.makeText(BrowserBookmarkActivity.this, "已保存", Toast.LENGTH_SHORT).show();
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

    private class BookmarkAdapter extends BaseAdapter {
        @Override public int getCount() { return bookmarks.size(); }
        @Override public Object getItem(int position) { return bookmarks.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView tvTitle;
            TextView tvUrl;
            TextView tvFolder;
            if (convertView instanceof LinearLayout
                    && ((LinearLayout) convertView).getChildCount() == 3) {
                row = (LinearLayout) convertView;
                tvTitle = (TextView) row.getChildAt(0);
                tvUrl = (TextView) row.getChildAt(1);
                tvFolder = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(BrowserBookmarkActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setBackground(SpiderTheme.card(
                        BrowserBookmarkActivity.this, theme, 12));
                row.setForeground(SpiderTheme.ripple(
                        BrowserBookmarkActivity.this, true));
                int p = dp(BrowserBookmarkActivity.this, 14);
                row.setPadding(p, p, p, p);
                tvTitle = new TextView(BrowserBookmarkActivity.this);
                tvTitle.setTextSize(16);
                tvTitle.setTextColor(theme.text);
                tvTitle.getPaint().setFakeBoldText(true);
                tvTitle.setSingleLine(true);
                tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(tvTitle);
                tvUrl = new TextView(BrowserBookmarkActivity.this);
                tvUrl.setTextSize(13);
                tvUrl.setTextColor(theme.textSub);
                tvUrl.setSingleLine(true);
                tvUrl.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                urlLp.setMargins(0, dp(BrowserBookmarkActivity.this, 4), 0, 0);
                tvUrl.setLayoutParams(urlLp);
                row.addView(tvUrl);
                tvFolder = new TextView(BrowserBookmarkActivity.this);
                tvFolder.setTextSize(12);
                tvFolder.setTextColor(theme.accent);
                LinearLayout.LayoutParams folderLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                folderLp.setMargins(0, dp(BrowserBookmarkActivity.this, 4), 0, 0);
                tvFolder.setLayoutParams(folderLp);
                row.addView(tvFolder);
            }
            BrowserBookmarks.Bookmark b = bookmarks.get(position);
            tvTitle.setText(b.title);
            tvUrl.setText(b.url);
            if (b.folder.length() > 0) {
                tvFolder.setText(b.folder);
                tvFolder.setVisibility(View.VISIBLE);
            } else {
                tvFolder.setVisibility(View.GONE);
            }
            return row;
        }
    }
}
