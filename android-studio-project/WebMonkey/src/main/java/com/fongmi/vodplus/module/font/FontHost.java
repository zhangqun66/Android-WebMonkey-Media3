/* 宿主字体服务。文件解析和导入放入 PageHost.request，在主线程应用与还原。 */
package com.fongmi.vodplus.module.font;

import android.net.Uri;
import android.graphics.Typeface;
import java.util.List;

public interface FontHost {
    List<FontInfo> list();
    String current();
    FontInfo importFont(Uri uri, String name) throws Exception;
    Typeface preview(String id) throws Exception;
    void apply(String id);
    void reset();
    void remove(String id);
}
