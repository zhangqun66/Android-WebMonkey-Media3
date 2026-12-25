/* 宿主提供的界面组件，模块只组织内容，不复制宿主配色或资源 ID。 */
package com.fongmi.vodplus.module;

import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import java.util.List;
import java.util.function.IntConsumer;

public interface PageWidgets {
    enum Text {
        TITLE,
        HEADING,
        BODY,
        SECONDARY,
        CAPTION
    }

    enum Icon {
        SEARCH,
        SETTINGS,
        REFRESH,
        BACK,
        FORWARD
    }

    TextView text(String value, Text style);

    TextView chip(String value, Runnable click);

    ImageView icon(Icon icon, String description, Runnable click);

    EditText search(String hint);

    void surface(View view);

    /** 24 × 24 的单色矢量路径，返回已设置显示尺寸的图标。 */
    android.graphics.drawable.Drawable vector(String path, int sizeDp);

    /** SDK 9，复用点播分类横栏、展开入口及分类选择面板。 */
    View categories(List<String> labels, int current, IntConsumer selected);

    /** 复用详情推荐网格。卡片使用 id、title、poster、remarks，点击后按片名搜索可用来源。 */
    default View recommendations(org.json.JSONArray cards) { return null; }

    /** 与点播影片共用灰色底板、主题轮廓和点击反馈。 */
    void mediaSurface(View view);

    /** 让图标或带文字的悬浮按钮使用当前主题的次色和前景色。 */
    void floatingAction(TextView action);

    MediaCard mediaCard(int widthDp, int imageHeightDp);
}
