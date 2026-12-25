/* 代码实现的首页、设置页和底部面板，路由由模块自行定义。 */
package com.fongmi.vodplus.module;

public interface PageProvider {
    ModulePage create(String route, String instanceId);

    default String settingsRoute() {
        return "settings";
    }

    default String homeRoute(String instanceId) {
        return "";
    }

    /** 拥有独立入口并能按内容实例挂载点播首页。 */
    default boolean supportsVodPlacement() {
        return false;
    }

    default boolean settingsAsSheet() {
        return false;
    }

    /** SDK 10：用户点击详情标签或长按菜单时，按当前偏好决定是否由宿主展示底部面板。 */
    default boolean opensAsSheet(String route) { return false; }

    /** 站源能提供海报详情所需的本地媒体元数据，由用户选择详情样式。 */
    default boolean supportsSourceDetail() {
        return false;
    }
}
