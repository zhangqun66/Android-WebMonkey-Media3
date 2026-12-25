/* 首页及二级页共用的导航操作。模块入口 ID 来自 entries()，不得自行拼接。 */
package com.fongmi.vodplus.module.navigation;

import java.util.List;

public interface NavigationHost {
    List<NavigationEntry> entries();
    void open(String id);
    void openLive(String group, String channel);
    void showAll();
    boolean isDefaultHome();
    void setDefaultHome(boolean enabled);
}
