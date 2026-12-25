/* 页面内的插槽会话。主线程使用，换片主动关闭，页面销毁时宿主兜底。 */
package com.fongmi.vodplus.module.slot;

import android.view.ViewGroup;
import java.util.List;

public interface SlotHost extends AutoCloseable {
    interface Binding extends AutoCloseable {
        @Override void close();
    }

    /** 空字符串列出当前可用的全部入口，查询不会加载提供方。 */
    List<SlotInfo> list(String position);
    /** 仅接受同一个会话查询到的声明，返回是否已提交打开请求。 */
    boolean open(SlotInfo item, String presentation);
    default boolean open(SlotInfo item) {
        return open(item, item.supports(SlotInfo.SHEET) ? SlotInfo.SHEET : SlotInfo.PAGE);
    }
    /** 指定单个提供方，或按位置挂载全部内嵌内容。 */
    Binding mount(SlotInfo item, ViewGroup container);
    Binding mount(String position, ViewGroup container);
    Binding onChanged(Runnable listener);
    @Override void close();
}
