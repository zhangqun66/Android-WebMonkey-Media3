/* PageHost.listen 使用的事件名称。事件只提醒页面重新查询，不附带账号或媒体凭据。 */
package com.fongmi.vodplus.module;

public final class HostEvent {
    private HostEvent() {}
    public static final String CONFIG_CHANGED = "config";
    public static final String SITE_CHANGED = "site";
    public static final String LIVE_CHANGED = "live";
    public static final String THEME_CHANGED = "theme";
    public static final String FONT_CHANGED = "font";
    public static final String SETTING_CHANGED = "settings";
    public static final String HISTORY_CHANGED = "history";
    public static final String FAVORITE_CHANGED = "favorites";
    public static final String PLAYBACK_CHANGED = "playback";
    public static final String EPISODE_CHANGED = "episode";
    public static final String MODULE_CHANGED = "modules";
    public static final String NAVIGATION_CHANGED = "navigation";
    public static final String HOME_CHANGED = "home";
}
