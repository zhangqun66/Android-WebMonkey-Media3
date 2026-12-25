/* 插槽公开信息只描述提供方及其声明，不包含代码对象和可执行 Intent。 */
package com.fongmi.vodplus.module.slot;

import java.util.Set;

public final class SlotInfo {
    public static final String SHEET = "sheet", INLINE = "inline", PAGE = "page";
    public final String moduleId, moduleName, position, route, title;
    public final int order;
    public final Set<String> presentations;

    public SlotInfo(String moduleId, String moduleName, String position, String route, String title,
                    int order, Set<String> presentations) {
        this.moduleId = moduleId;
        this.moduleName = moduleName;
        this.position = position;
        this.route = route;
        this.title = title;
        this.order = order;
        this.presentations = java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(presentations));
    }

    public boolean supports(String mode) { return presentations.contains(mode); }
}
