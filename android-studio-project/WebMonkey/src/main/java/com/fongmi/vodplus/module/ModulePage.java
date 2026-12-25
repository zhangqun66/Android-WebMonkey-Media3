/* 页面生命周期与导航独立于模块存储，销毁后不再派发请求回调。 */
package com.fongmi.vodplus.module;

import android.os.Bundle;
import android.view.View;

public interface ModulePage {
    View createView(PageHost host, Bundle savedState);

    default String title() {
        return "";
    }

    /** SDK 12：独立页面按需显示宿主的返回键、标题及操作区。 */
    default boolean showHostToolbar() { return false; }

    /** SDK 12：允许独立页面延伸到系统栏下方，交互控件自行避开安全区。 */
    default boolean edgeToEdge() { return false; }

    default void onVisible() {}

    default void onHidden() {}

    default boolean onBack() {
        return false;
    }

    default void saveState(Bundle state) {}

    default void destroy() {}
}
