package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * play-history-fix1: 播放历史页。最新在前，海报+片名+第N集+进度%+时间；
 * 点击进详情自动续播该集该位置，长按删一条，顶部清空全部。
 */
public class PlayHistoryActivity extends Activity {

    private LinearLayout listBox;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141414"));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView title = new TextView(this);
        title.setText("播放历史");
        title.setTextColor(Color.WHITE);
        title.setTextSize(18);
        bar.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView clear = new TextView(this);
        clear.setText("清空");
        clear.setTextColor(Color.parseColor("#9E9E9E"));
        clear.setTextSize(14);
        clear.setPadding(dp(12), dp(6), dp(4), dp(6));
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                PlayHistory.clear(PlayHistoryActivity.this);
                render();
                Toast.makeText(PlayHistoryActivity.this,
                        "已清空播放历史", Toast.LENGTH_SHORT).show();
            }
        });
        bar.addView(clear);
        root.addView(bar);

        ScrollView scroll = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(12), 0, dp(12), dp(16));
        scroll.addView(listBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        if (listBox == null) return;
        listBox.removeAllViews();
        final List<PlayHistory.Item> items = PlayHistory.list(this);
        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无播放历史");
            empty.setTextColor(Color.parseColor("#9E9E9E"));
            empty.setTextSize(15);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(48), 0, 0);
            listBox.addView(empty);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        for (final PlayHistory.Item it : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(8), dp(8), dp(8));

            ImageView poster = new ImageView(this);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            poster.setBackgroundColor(Color.parseColor("#2A2A2A"));
            row.addView(poster, new LinearLayout.LayoutParams(dp(54), dp(76)));
            if (it.poster != null && it.poster.length() > 0) {
                PosterLoader.loadInto(poster, it.poster);
            }

            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(12), 0, 0, 0);
            TextView name = new TextView(this);
            name.setText(it.title == null || it.title.length() == 0
                    ? "(无标题)" : it.title);
            name.setTextColor(Color.WHITE);
            name.setTextSize(16);
            name.setMaxLines(2);
            texts.addView(name);

            String ep = it.epName != null && it.epName.length() > 0
                    ? it.epName : "第" + (it.epIndex + 1) + "集";
            String pct = "";
            if (it.durMs > 0 && it.posMs > 0) {
                long p = Math.min(100, it.posMs * 100 / it.durMs);
                pct = " · 已看 " + p + "%";
            }
            // source-name-fix1: 源名 · 线路 · 集名
            String src = it.displayName();
            String line = it.flag == null ? "" : it.flag.trim();
            StringBuilder subText = new StringBuilder();
            if (src.length() > 0) subText.append(src);
            if (line.length() > 0 && !line.equals(src)) {
                if (subText.length() > 0) subText.append(" · ");
                subText.append(line);
            }
            if (subText.length() > 0) subText.append(" · ");
            subText.append(ep).append(pct).append(" · ").append(fmt.format(new Date(it.ts)));
            TextView sub = new TextView(this);
            sub.setText(subText.toString());
            sub.setTextColor(Color.parseColor("#9E9E9E"));
            sub.setTextSize(13);
            sub.setPadding(0, dp(4), 0, 0);
            texts.addView(sub);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    openHistory(it);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    PlayHistory.remove(PlayHistoryActivity.this, it);
                    render();
                    Toast.makeText(PlayHistoryActivity.this,
                            "已删除一条历史", Toast.LENGTH_SHORT).show();
                    return true;
                }
            });
            listBox.addView(row);
        }
    }

    private void openHistory(PlayHistory.Item it) {
        SpiderLog.log("play-history-fix2 open title=" + it.title
                + " ep=" + it.epIndex + " epName=" + it.epName
                + " epUrl=" + it.epUrl + " posMs=" + it.posMs);
        Intent in = new Intent(this, SpiderDetailActivity.class);
        in.putExtra("siteKey", it.siteKey);
        in.putExtra("siteName", it.displayName()); // source-name-fix1
        in.putExtra("vodId", it.vodId);
        in.putExtra("vodName", it.title);
        in.putExtra("vodPic", it.poster);
        in.putExtra("resumeEpIndex", it.epIndex);
        in.putExtra("resumePosMs", it.posMs);
        in.putExtra("resumeFlag", it.flag);
        in.putExtra("resumeEpName", it.epName); // play-history-fix2
        in.putExtra("resumeEpUrl", it.epUrl);
        startActivity(in);
    }
}
