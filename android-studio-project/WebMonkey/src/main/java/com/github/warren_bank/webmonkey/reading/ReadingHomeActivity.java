package com.github.warren_bank.webmonkey.reading;

import android.app.Activity;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.github.warren_bank.webmonkey.MainTabs;
import com.github.warren_bank.webmonkey.spider.SpiderLog;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * ReadingHomeActivity：轻量阅读模块的书架首页，菜单「阅读」进这里。
 * 布局全部代码建，不加 layout xml，和 Spider 的做法一致。
 * 功能：书架列表（点一本继续读）、搜索框（多书源并行搜，结果进搜索页）、
 * 书源管理、导入本地 TXT/EPUB（TXT 按“第X章”分章，EPUB 按 spine 顺序
 * 解析、图片解包内嵌显示，存到书架）。
 * 本地书不走 SAF，用 ACTION_GET_CONTENT 选文件，读完就存在
 * getFilesDir()/reading/ 下，书架里记文件名。
 *
 * 外观走 ReadTheme 浅色暖纸主题：暖纸底、卡片书行、主次按钮、空状态。
 */
public class ReadingHomeActivity extends Activity {
    private static final int REQ_TXT = 1001;
    private ListView listView;
    private ReadBookAdapter adapter;
    private List<ReadBook> shelf = new ArrayList<ReadBook>();
    private EditText etSearch;
    private LinearLayout emptyView;

    private static int dp(Activity a, int v) {
        return ReadUi.dp(a, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // 不要标题栏：上面那行 "阅读" 是 Activity 的 label，
        // 藏掉它，顶部标签栏（浏览/影视/阅读）才是第一行，跟影视一样。
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        // 主题统一：跟着影视侧 SpiderTheme 走，再搭界面。
        ReadTheme.refresh(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ReadTheme.pageBackground(this));
        // 注意：root 不留边距，标签栏要沾满屏幕宽度（跟浏览器/影视一样）。
        // 以前 root 留了 16dp 边距，标签栏被包在里面，左右各缩 16dp，
        // 看起来像个背景框，不沾满屏幕。内容另外包一层 content 再留边距。
        int pad = dp(this, 12); // shelf-ui-fix1 首页边距收紧

        // 顶部标签栏（浏览/影视/阅读），当前页是“阅读”。
        // fix41：背景用页面底 BG（#080808）不是卡片 CARD（#141416）。
        // 以前传 CARD，标签栏是一条比页面浅的色带，放在近黑页面上像个方框；
        // 影视/浏览器都传 topBg（跟下面一个色），阅读这边跟页面底同色才融进去，
        // 下面那条 1dp 分割线还在，照样分得清。
        // notop-home-fix1: 顶部三段已去掉，root 自己留状态栏高度。
        int sbId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        root.setPadding(0, sbId > 0 ? getResources().getDimensionPixelSize(sbId) : 0, 0, 0);

        // 内容区：留 16dp 边距，沾满标签栏下面剩下的空间
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        content.setLayoutParams(contentLp);
        root.addView(content);

        // 搜索框：深色圆角 + 清除按钮
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackgroundDrawable(ReadUi.inputBackground(this));
        ReadUi.cardShadow(searchBox, this);
        searchBox.setPadding(dp(this, 12), 0, dp(this, 4), 0);
        searchBox.setMinimumHeight(dp(this, 44));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.setMargins(0, dp(this, 8), 0, dp(this, 8));
        searchBox.setLayoutParams(sbLp);
        etSearch = new EditText(this);
        etSearch.setHint("搜书名、作者…");
        etSearch.setTextColor(ReadTheme.TEXT);
        etSearch.setHintTextColor(ReadTheme.TEXT_SUB);
        etSearch.setTextSize(14);
        etSearch.setBackground(null);
        etSearch.setFocusable(true);
        etSearch.setFocusableInTouchMode(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        etSearch.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    doSearch();
                    return true;
                }
                return false;
            }
        });
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        etSearch.setLayoutParams(etLp);
        searchBox.addView(etSearch);
        final TextView tvClear = new TextView(this);
        tvClear.setText("×");
        tvClear.setTextSize(20);
        tvClear.setTextColor(ReadTheme.TEXT_SUB);
        tvClear.setPadding(dp(this, 8), dp(this, 4), dp(this, 8), dp(this, 4));
        tvClear.setVisibility(View.GONE);
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                etSearch.setText("");
            }
        });
        searchBox.addView(tvClear);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                tvClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
            }
        });
        content.addView(searchBox);

        // 功能入口：搜索是主按钮，其余是次按钮
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button btnHome = ReadUi.secondaryButton(this, "\u2302 主页");
        btnHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MainTabs.switchTab(ReadingHomeActivity.this, MainTabs.TAB_BROWSE);
            }
        });
        Button btnSearch = ReadUi.primaryButton(this, "搜索");
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSearch();
            }
        });
        Button btnSource = ReadUi.secondaryButton(this, "书源");
        btnSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingSourceActivity.class));
            }
        });
        Button btnExplore = ReadUi.secondaryButton(this, "发现");
        btnExplore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(ReadingHomeActivity.this, ReadingExploreActivity.class));
            }
        });
        Button btnTxt = ReadUi.secondaryButton(this, "导入 TXT·EPUB");
        btnTxt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent in = new Intent(Intent.ACTION_GET_CONTENT);
                // epub 的 MIME 各文件管理器标得不一致（epub+zip/octet-stream/空），
                // 只放 text/* 时 epub 根本选不到；放开 */*，导入时按扩展名和
                // 文件头魔数判类型，选错文件会明确报导入失败。
                in.setType("*/*");
                in.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"text/plain", "application/epub+zip", "application/octet-stream"});
                in.addCategory(Intent.CATEGORY_OPENABLE);
                in.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(Intent.createChooser(in, "选择 TXT/EPUB 小说（可多选）"), REQ_TXT);
                } catch (Throwable t) {
                    Toast.makeText(ReadingHomeActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        // shelf-ui-fix1：四按钮等高 44dp、单行不换行；导入钮文字长，
        // 字号降到 12sp 并多分一点宽度，TXT·EPUB 一行放得下。
        Button[] homeBtns = new Button[]{btnHome, btnSearch, btnSource, btnExplore, btnTxt};
        for (int i = 0; i < homeBtns.length; i++) {
            homeBtns[i].setSingleLine(true);
            homeBtns[i].setEllipsize(android.text.TextUtils.TruncateAt.END);
            homeBtns[i].setPadding(dp(this, 2), 0, dp(this, 2), 0);
            homeBtns[i].setMinHeight(dp(this, 44));
            homeBtns[i].setTextSize(i == 4 ? 12 : 13);
        }
        LinearLayout.LayoutParams bpHome = new LinearLayout.LayoutParams(0, dp(this, 44), 0.9f);
        bpHome.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        btnHome.setLayoutParams(bpHome);
        LinearLayout.LayoutParams bpSearch = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
        bpSearch.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        btnSearch.setLayoutParams(bpSearch);
        LinearLayout.LayoutParams bpSource = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
        bpSource.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        btnSource.setLayoutParams(bpSource);
        LinearLayout.LayoutParams bpExplore = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
        bpExplore.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        btnExplore.setLayoutParams(bpExplore);
        LinearLayout.LayoutParams bpTxt = new LinearLayout.LayoutParams(0, dp(this, 44), 1.45f);
        bpTxt.setMargins(dp(this, 3), 0, dp(this, 3), 0);
        btnTxt.setLayoutParams(bpTxt);
        row.addView(btnHome);
        row.addView(btnSearch);
        row.addView(btnSource);
        row.addView(btnExplore);
        row.addView(btnTxt);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, 0, 0, dp(this, 8));
        row.setLayoutParams(rowLp);
        content.addView(row);

        // 空状态：书架空时显示，代替原来常驻的那行提示
        emptyView = ReadUi.emptyView(this, "书架还是空的",
                "先点“书源”导入书源（Legado 格式 JSON），\n或点“导入 TXT·EPUB”加本地小说");
        emptyView.setVisibility(View.GONE);
        content.addView(emptyView);

        listView = new ListView(this);
        adapter = new ReadBookAdapter(this, shelf);
        adapter.setShowProgress(true);
        adapter.setCompact(true); // shelf-ui-fix1 书架卡片紧凑
        listView.setAdapter(adapter);
        ReadUi.styleCardList(listView, this);
        listView.setDividerHeight(dp(this, 6));
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shelf.size()) return;
                ReadBook book = shelf.get(position);
                ReadNovelSource.openReader(ReadingHomeActivity.this, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
            }
        });
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, final int position, long id) {
                if (position < 0 || position >= shelf.size()) return true;
                final ReadBook book = shelf.get(position);
                // EPUB 章节是 spine 顺序定的，重新分章只对 TXT 有意义。
                final boolean canResplit = book.local && !ReadLocalEpub.isEpubBook(book);
                final String[] items = canResplit
                        ? new String[]{"继续阅读", "查看目录", "重新分章", "从书架移除"}
                        : new String[]{"继续阅读", "查看目录", "从书架移除"};
                ReadUi.showItemDialog(ReadingHomeActivity.this, book.name, items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            ReadNovelSource.openReader(ReadingHomeActivity.this, book, ReadStore.loadProgressChapter(ReadingHomeActivity.this, book.bookUrl));
                        } else if (which == 1) {
                            Intent in = new Intent(ReadingHomeActivity.this, ReadingDetailActivity.class);
                            ReadBookHolder.putIntent(in, book, 0);
                            startActivity(in);
                        } else if (canResplit && which == 2) {
                            resplitBook(book);
                        } else {
                            ReadStore.removeFromShelf(ReadingHomeActivity.this, book.bookUrl);
                            refreshShelf();
                        }
                    }
                });
                return true;
            }
        });
        content.addView(listView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        ReadUi.avoidStatusBar(this, root);
        setContentView(root);
    }

    /** 本地书重新分章：已在书架的旧书不用删了重导，直接按新规则重切目录。 */
    private void resplitBook(final ReadBook book) {
        Toast.makeText(this, "正在重新分章…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final java.util.List<ReadBook.ReadChapter> chapters = ReadLocalTxt.resplit(ReadingHomeActivity.this, book);
                    if (chapters == null || chapters.isEmpty()) throw new Exception("分章失败");
                    book.chapters = chapters;
                    ReadStore.addToShelf(ReadingHomeActivity.this, book);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            refreshShelf();
                            Toast.makeText(ReadingHomeActivity.this, "已重新分章：" + chapters.size() + " 章", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Throwable t) {
                    com.github.warren_bank.webmonkey.spider.SpiderLog.log("native reading resplit fail book=" + book.name + " err=" + t);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(ReadingHomeActivity.this, "重新分章失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void doSearch() {
        String key = etSearch.getText().toString().trim();
        SpiderLog.log("native reading search start key=" + key);
        if (key.length() == 0) {
            Toast.makeText(this, "先在上面输入框里输入书名", Toast.LENGTH_SHORT).show();
            etSearch.requestFocus();
            return;
        }
        Intent in = new Intent(this, ReadingSearchActivity.class);
        in.putExtra("keyword", key);
        startActivity(in);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从影视侧换完主题回来能即时生效：先刷颜色，再重刷书架。
        ReadTheme.refresh(this);
        refreshShelf();
    }

    private void refreshShelf() {
        // 不能 shelf = loadShelf()：适配器拿的是原来那个 list 对象，重赋值就不同步了，
        // 只能清掉重填同一个 list。
        java.util.List<ReadBook> fresh = ReadStore.loadShelf(this);
        shelf.clear();
        shelf.addAll(fresh);
        adapter.notifyDataSetChanged();
        boolean empty = shelf.isEmpty();
        if (emptyView != null) emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (listView != null) listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_TXT || resultCode != RESULT_OK || data == null) return;
        // 多选：ClipData 里是多个文件；单选：getData() 只有一个。都收进一个 list 逐个导。
        final java.util.List<android.net.Uri> uris = new ArrayList<android.net.Uri>();
        if (data.getClipData() != null) {
            android.content.ClipData clip = data.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++) {
                android.net.Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        SpiderLog.log("epub-fix1 import start count=" + uris.size());
        Toast.makeText(this, "正在导入 " + uris.size() + " 本本地书，请稍等…", Toast.LENGTH_SHORT).show();
        // 大文件不能在主线程读 + 解析，会 ANR 闪退重启；放后台线程做。多个文件放一个线程里顺序导。
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < uris.size(); i++) {
                    android.net.Uri uri = uris.get(i);
                    try {
                        String displayName = queryDisplayName(uri);
                        String lower = displayName.toLowerCase();
                        InputStream raw = getContentResolver().openInputStream(uri);
                        if (raw == null) throw new Exception("打不开文件");
                        // 按扩展名 + 文件头魔数判类型：epub 是 zip（PK\\x03\\x04），
                        // 改了扩展名也能认；txt 走原链不变。
                        java.io.PushbackInputStream in = new java.io.PushbackInputStream(raw, 4);
                        byte[] magic = new byte[4];
                        int magicLen = 0;
                        while (magicLen < 4) {
                            int n = in.read(magic, magicLen, 4 - magicLen);
                            if (n < 0) break;
                            magicLen += n;
                        }
                        if (magicLen > 0) in.unread(magic, 0, magicLen);
                        boolean isZip = magicLen == 4 && magic[0] == 'P' && magic[1] == 'K'
                                && magic[2] == 3 && magic[3] == 4;
                        ReadBook book;
                        if (lower.endsWith(".epub") || isZip) {
                            String name = stripExt(displayName);
                            book = ReadLocalEpub.importEpub(ReadingHomeActivity.this, name, in);
                            in.close();
                        } else {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            byte[] buf = new byte[8192];
                            int n;
                            long total = 0;
                            while ((n = in.read(buf)) != -1) {
                                out.write(buf, 0, n);
                                total += n;
                                if (total > 100L * 1024 * 1024) throw new Exception("TXT 文件过大");
                            }
                            in.close();
                            SpiderLog.log("native reading import txt read bytes=" + total);
                            String text = new String(out.toByteArray(), "UTF-8");
                            book = ReadLocalTxt.importText(ReadingHomeActivity.this, stripExt(displayName), text);
                        }
                        if (book == null) {
                            SpiderLog.log("epub-fix1 import fail empty uri=" + uri + " name=" + displayName);
                            fail++;
                            continue;
                        }
                        ReadStore.addToShelf(ReadingHomeActivity.this, book);
                        SpiderLog.log("epub-fix1 import ok name=" + book.name + " chapters=" + book.chapters.size()
                                + " local=" + book.local + " cover=" + (book.coverUrl != null && book.coverUrl.length() > 0));
                        ok++;
                        if (names.length() > 0) names.append("、");
                        names.append(book.name);
                    } catch (Throwable t) {
                        SpiderLog.log("epub-fix1 import fail uri=" + uri + " err=" + t);
                        fail++;
                    }
                }
                final int okCount = ok;
                final int failCount = fail;
                final String okNames = names.toString();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        refreshShelf();
                        if (okCount > 0 && failCount == 0) {
                            Toast.makeText(ReadingHomeActivity.this, "已导入 " + okCount + " 本：" + okNames, Toast.LENGTH_SHORT).show();
                        } else if (okCount > 0) {
                            Toast.makeText(ReadingHomeActivity.this, "已导入 " + okCount + " 本，" + failCount + " 本失败", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(ReadingHomeActivity.this, "导入失败", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
                }).start();
    }

    /** 文件显示名：优先 OpenableColumns，拿不到退回 uri 末段。 */
    private String queryDisplayName(android.net.Uri uri) {
        String name = null;
        android.database.Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        if (name == null || name.length() == 0) {
            String path = uri.getLastPathSegment();
            if (path != null && path.length() > 0) {
                int slash = path.lastIndexOf('/');
                name = slash >= 0 ? path.substring(slash + 1) : path;
                try { name = java.net.URLDecoder.decode(name, "UTF-8"); } catch (Throwable ignored) {}
            }
        }
        return name == null || name.length() == 0 ? "本地小说" : name;
    }

    private static String stripExt(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".epub")) return name.substring(0, name.length() - 5);
        if (lower.endsWith(".txt")) return name.substring(0, name.length() - 4);
        return name;
    }
}
