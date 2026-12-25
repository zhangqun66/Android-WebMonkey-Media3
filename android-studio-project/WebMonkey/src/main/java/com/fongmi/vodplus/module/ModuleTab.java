/* 独立导航页声明；id 在模块内稳定，图标采用 Android Path 的 24×24 坐标。 */
package com.fongmi.vodplus.module;

public final class ModuleTab {
    public final String id;
    public final String title;
    public final String route;
    public final String iconPath;

    public ModuleTab(String id, String title, String route, String iconPath) {
        this.id = id;
        this.title = title;
        this.route = route;
        this.iconPath = iconPath;
    }
}
