/* 导航项的稳定标识、展示名称和所属模块。 */
package com.fongmi.vodplus.module.navigation;

public final class NavigationEntry {
    public final String id, title, moduleId, iconPath;
    public final boolean selected;

    public NavigationEntry(String id, String title, String moduleId, String iconPath, boolean selected) {
        this.id = id;
        this.title = title;
        this.moduleId = moduleId;
        this.iconPath = iconPath;
        this.selected = selected;
    }
}
