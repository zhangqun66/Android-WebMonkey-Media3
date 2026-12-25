/* 影视卡片的稳定契约，尺寸由模块选择，图像、标题和进度样式由宿主维护。 */
package com.fongmi.vodplus.module;

import android.view.View;

public interface MediaCard {
    View view();

    void bind(String title, String imageUrl, String badge, int progressPercent, Runnable click);

    void recycle();
}
