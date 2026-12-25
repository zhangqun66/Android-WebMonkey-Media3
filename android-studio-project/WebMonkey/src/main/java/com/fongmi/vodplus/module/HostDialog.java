/* SDK 10 的宿主原生弹窗标识。皮肤只请求打开，界面、选择和保存均由宿主负责。 */
package com.fongmi.vodplus.module;

public final class HostDialog {
    private HostDialog() {}

    public static final String VOD_SITES = "vod.sites";
    public static final String VOD_SITE_SETTINGS = "vod.siteSettings";
    public static final String VOD_ROUTES = "vod.routes";
    public static final String VOD_CONFIG = "vod.config";
    public static final String VOD_EDIT = "vod.edit";
    public static final String VOD_HISTORY = "vod.history";
    public static final String LIVE_SOURCES = "live.sources";
    public static final String LIVE_CONFIG = "live.config";
    public static final String LIVE_EDIT = "live.edit";
    public static final String LIVE_HISTORY = "live.history";
    public static final String WALL_CONFIG = "wall.config";
    public static final String WALL_EDIT = "wall.edit";
    public static final String WALL_HISTORY = "wall.history";
    public static final String OPEN_LINK = "play.link";
    public static final String REMOTE = "remote";
    public static final String REMOTE_SETTINGS = "remote.settings";
    public static final String BOTTOM_NAVIGATION = "navigation.bottom";
    public static final String DEFAULT_PLAYER = "settings.player";
    public static final String DEFAULT_SPEED = "settings.speed";
    public static final String THEME = "theme.address";
    public static final String THEME_EDITOR = "theme.editor";
    public static final String THEME_MARKET = "theme.market";
    public static final String THEME_HISTORY = "theme.history";
    public static final String THEME_FAVORITES = "theme.favorites";

    // 随当前详情的播放上下文打开，不通过全局站源设置修改正片线路。
    public static final String PLAYBACK_ROUTES = "detail.routes";
    public static final String EPISODES = "detail.episodes";
    public static final String PLAYER_SETTINGS = "detail.settings";
    public static final String PLAYER_ENGINE = "detail.engine";
    public static final String SUBTITLES = "detail.subtitles";
    public static final String AUDIO_TRACKS = "detail.audioTracks";
    public static final String VIDEO_TRACKS = "detail.videoTracks";
    public static final String DANMAKU = "detail.danmaku";
    public static final String CAST = "detail.cast";
    public static final String DOWNLOAD = "detail.download";
    public static final String MEDIA_INFO = "detail.info";
}
