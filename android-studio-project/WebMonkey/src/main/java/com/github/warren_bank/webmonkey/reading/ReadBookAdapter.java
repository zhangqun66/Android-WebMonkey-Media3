package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * ReadBookAdapter：带封面的书列表行，卡片式（白底圆角 + 封面 + 书名 + 副文 + 右箭头）。
 * 搜索结果、发现列表、书架共用；搜索页的分组列表复用 buildCardRow。
 * 没封面地址时只显示文字，不占图位。
 */
public class ReadBookAdapter extends BaseAdapter {
    private final Context ctx;
    private final List<ReadBook> books;
    private boolean showProgress = false;
    private boolean compact = false; // shelf-ui-fix1 仅书架首页紧凑，搜索/发现保持原样

    /** 老构造：theme 参数已不用（改走 ReadTheme 暖纸主题），留着只为兼容未改的调用方。 */
    public ReadBookAdapter(Context ctx, com.github.warren_bank.webmonkey.spider.SpiderTheme theme, List<ReadBook> books) {
        this(ctx, books);
    }

    public ReadBookAdapter(Context ctx, List<ReadBook> books) {
        this.ctx = ctx;
        this.books = books;
    }

    /** 书架用：副文里追加“已读到第 N 章”。 */
    public void setShowProgress(boolean show) {
        showProgress = show;
    }

    /** 书架首页用：小封面、小字号、元信息单行，卡片不留大空白。 */
    public void setCompact(boolean compact) {
        this.compact = compact;
    }

    @Override public int getCount() { return books == null ? 0 : books.size(); }
    @Override public Object getItem(int position) { return books.get(position); }
    @Override public long getItemId(int position) { return position; }

    private static class Holder {
        ImageView cover;
        TextView title;
        TextView sub;
        LinearLayout col;
        TextView chevron;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        return buildCardRow(ctx, books.get(position), convertView, parent, showProgress, compact);
    }

    /** 卡片式书行（白底圆角 + 封面 + 书名 + 副文 + 右箭头），供本适配器和
     *  搜索页的分组列表共用；convertView 复用和 Holder 都在这里处理。 */
    public static View buildCardRow(Context ctx, ReadBook b, View convertView, ViewGroup parent, boolean showProgress) {
        return buildCardRow(ctx, b, convertView, parent, showProgress, false);
    }

    public static View buildCardRow(Context ctx, ReadBook b, View convertView, ViewGroup parent, boolean showProgress, boolean compact) {
        Holder h;
        if (convertView == null || !(convertView.getTag() instanceof Holder)) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setBackgroundDrawable(ReadUi.cardBackground(ctx));
            ReadUi.cardShadow(row, ctx);
            int pad = ReadUi.dp(ctx, ReadTheme.PAD_CARD);
            row.setPadding(pad, pad, pad, pad);
            ImageView cover = new ImageView(ctx);
            cover.setLayoutParams(new LinearLayout.LayoutParams(ReadUi.dp(ctx, 56), ReadUi.dp(ctx, 76)));
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundDrawable(ReadUi.rounded(ctx, ReadTheme.COVER_PH, ReadTheme.RADIUS_COVER));
            cover.setClipToOutline(true);
            row.addView(cover);
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cp.setMargins(ReadUi.dp(ctx, 12), 0, 0, 0);
            col.setLayoutParams(cp);
            TextView title = new TextView(ctx);
            title.setTextSize(ReadTheme.SIZE_BOOK);
            title.setTextColor(ReadTheme.TEXT);
            title.setMaxLines(1);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(title);
            TextView sub = new TextView(ctx);
            sub.setTextSize(ReadTheme.SIZE_SUB);
            sub.setTextColor(ReadTheme.TEXT_SUB);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sp.setMargins(0, ReadUi.dp(ctx, 4), 0, 0);
            sub.setLayoutParams(sp);
            col.addView(sub);
            row.addView(col);
            TextView chevron = new TextView(ctx);
            chevron.setText("›");
            chevron.setTextSize(20);
            chevron.setTextColor(ReadTheme.TEXT_SUB);
            LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            chevLp.setMargins(ReadUi.dp(ctx, 8), 0, 0, 0);
            chevron.setLayoutParams(chevLp);
            row.addView(chevron);
            h = new Holder();
            h.cover = cover;
            h.title = title;
            h.sub = sub;
            h.col = col;
            h.chevron = chevron;
            row.setTag(h);
            convertView = row;
        } else {
            h = (Holder) convertView.getTag();
        }
        // shelf-ui-fix1：尺寸每次绑定都设，convertView 复用也不会串档。
        // 紧凑档：封面 44x60、内边距 10、书名 15sp、元信息 12sp 单行省略；
        // 无封面时封面 GONE，卡高只由文字定，不留大空白。
        int rowPad = ReadUi.dp(ctx, compact ? 10 : ReadTheme.PAD_CARD);
        convertView.setPadding(rowPad, rowPad, rowPad, rowPad);
        h.cover.setLayoutParams(new LinearLayout.LayoutParams(
                ReadUi.dp(ctx, compact ? 44 : 56), ReadUi.dp(ctx, compact ? 60 : 76)));
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        boolean hasCover = b.coverUrl != null && b.coverUrl.length() > 0;
        colLp.setMargins(hasCover ? ReadUi.dp(ctx, compact ? 10 : 12) : 0, 0, 0, 0);
        h.col.setLayoutParams(colLp);
        h.title.setTextSize(compact ? 15 : ReadTheme.SIZE_BOOK);
        h.sub.setTextSize(compact ? 12 : ReadTheme.SIZE_SUB);
        h.sub.setMaxLines(compact ? 1 : 2);
        h.chevron.setTextSize(compact ? 16 : 20);
        h.title.setText(b.name == null ? "" : b.name);
        StringBuilder sb = new StringBuilder();
        if (b.author != null && b.author.length() > 0) sb.append(b.author);
        if (b.sourceName != null && b.sourceName.length() > 0) {
            if (sb.length() > 0) sb.append(compact ? " · " : "  ·  ");
            sb.append(b.sourceName);
        }
        if (b.local) {
            if (sb.length() > 0) sb.append(compact ? " · " : "  ·  ");
            sb.append("本地");
        }
        if (showProgress) {
            try {
                int p = ReadStore.loadProgressChapter(ctx, b.bookUrl);
                if (p > 0) sb.append(compact ? " · 已读到第" : "  ·  已读到第").append(p + 1).append("章");
            } catch (Throwable ignored) {
            }
        }
        h.sub.setText(sb.toString());
        if (b.coverUrl != null && b.coverUrl.length() > 0) {
            h.cover.setVisibility(View.VISIBLE);
            ReadCover.loadInto(h.cover, b.coverUrl);
        } else {
            h.cover.setVisibility(View.GONE);
            h.cover.setTag(null);
        }
        return convertView;
    }
}
