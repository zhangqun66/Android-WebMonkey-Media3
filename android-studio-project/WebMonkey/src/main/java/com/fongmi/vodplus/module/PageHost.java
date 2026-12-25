/* 宿主提供统一主题、页面栈、异步任务与媒体入口，模块只创建内容 View。 */
package com.fongmi.vodplus.module;

import android.content.Context;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public interface PageHost {
    Context context();

    /** SDK 11：独立运行库使用自己的资源与类加载器，宿主控件仍用 context()。 */
    default Context moduleViewContext() { return context(); }

    /** SDK 11：当前容器允许继承的主题色，值为 ARGB。独立配色或宿主未设置主题时返回空表。 */
    default java.util.Map<String, Integer> themeColors() { return java.util.Collections.emptyMap(); }

    ModuleEnvironment environment();

    String instanceId();

    /** 当前页面是否嵌入宿主点播，而非独立页面。 */
    default boolean isVodHome() {
        return false;
    }

    /** SDK 12：内容还需避让的四侧像素，包含系统栏、挖孔和键盘。每次返回独立副本。 */
    default android.graphics.Rect safeInsets() { return new android.graphics.Rect(); }

    /** SDK 12：主线程立即报告当前值，随后在安全区变化时通知，页面销毁后自动释放。 */
    default AutoCloseable onSafeInsetsChanged(Consumer<android.graphics.Rect> listener) {
        listener.accept(safeInsets());
        return () -> {};
    }

    /** 独立页在标题栏右侧挂载操作区，未显示宿主工具栏时返回 false。 */
    default boolean setToolbarActions(android.view.View actions) { return false; }

    /** 被其他页面内嵌时返回 true，适合使用包裹内容的高度。 */
    default boolean isInlineSlot() { return false; }

    /** SDK 12：传影片快照使用详情插槽，传 null 使用命名空间自定义插槽。 */
    default com.fongmi.vodplus.module.slot.SlotHost slots(org.json.JSONObject media) {
        throw new UnsupportedOperationException("宿主未提供插槽会话");
    }

    void openPage(String route, String instanceId);

    void openSheet(String route, String instanceId);

    void back();

    /** 仅由内容路由打开的页面拥有本次会话。 */
    default com.fongmi.vodplus.module.content.ContentHost content() { return null; }

    void openDetail(String sourceKey, String mediaId, String title, String poster);

    /** SDK 11：皮肤直接传入 catalog 返回的卡片，保留仅在列表声明的 vod_player 和 vod_extra。 */
    default void openContent(org.json.JSONObject item) {
        openDetail(item.optString("site"), item.optString("id"), item.optString("title"), item.optString("poster"));
    }

    void play(String url, String title);

    /** 让当前详情的宿主播放器直接播放网络预告片。独立页面或旧版宿主返回 false。 */
    default boolean playTrailer(String url, String title) { return false; }

    /** 长按菜单携带的媒体标识和展示名称，其他入口返回空对象。 */
    default org.json.JSONObject selection() { return new org.json.JSONObject(); }

    /** SDK 10：仅在当前页面存活时分发操作，页面销毁后自动注销监听。 */
    default com.fongmi.vodplus.module.navigation.NavigationHost navigation() {
        throw new UnsupportedOperationException("当前宿主不支持导航服务");
    }

    default void openMedia(com.fongmi.vodplus.module.media.ModuleMedia media) {
        throw new UnsupportedOperationException("当前宿主不支持整剧推送");
    }

    /** 首页配置尚在载入时，空站源不代表用户未配置。完成后会收到 config 事件。 */
    default boolean isCatalogLoading() { return false; }

    default AutoCloseable listen(String event, Runnable callback) {
        throw new UnsupportedOperationException("当前宿主不支持事件订阅");
    }

    /** 当前页面可见时设置系统栏颜色，退出后由宿主恢复。 */
    default boolean systemBars(int status, int navigation, boolean darkIcons) { return false; }

    /** 操作当前窗口内已由宿主启动的音乐胶囊，不会自行启动或结束音频。 */
    default com.fongmi.vodplus.module.player.PlayerSurface musicPlayer() {
        return com.fongmi.vodplus.module.player.PlayerSurface.NONE;
    }

    void message(String message);

    void image(String url, android.widget.ImageView target);

    /** 仅用于需要抽取主色的大海报。普通缩略图仍使用 image。 */
    default void artwork(String url, android.widget.ImageView target) { image(url, target); }

    void style(android.view.View view);

    PageWidgets widgets();

    VpnControl vpn();

    void launch(android.content.Intent intent, Consumer<ExternalResult> result);

    void permissions(String[] permissions, Consumer<java.util.Map<String, Boolean>> result);

    /** 主线程在可见页面打开 HostDialog 指定的宿主面板。返回 false 表示当前入口不可用。 */
    default boolean showDialog(String name) { return false; }

    /** 使用宿主分类面板，传入 catalog.home 返回的 types，回调下标对应原数组。 */
    default boolean showCategories(org.json.JSONArray types, int current,
                                   java.util.function.IntConsumer selected) { return false; }

    /** 使用宿主筛选面板；key 对应筛选项，value 为空字符串时表示取消该筛选。 */
    default boolean showFilters(org.json.JSONArray filters, java.util.Map<String, String> active,
                                java.util.function.BiConsumer<String, String> selected) { return false; }

    /** confirm 为空时只显示单个关闭按钮。 */
    void dialog(String title, android.view.View content, String action, Runnable confirm);

    /** 带图标的操作菜单，行顺序与回调索引一致。 */
    default void actions(String title, String[] items, android.graphics.drawable.Drawable[] icons,
                         java.util.function.IntConsumer selected) {
        choose(title, items, selected);
    }

    void choose(String title, String[] items, java.util.function.IntConsumer selected);

    /** 将清单声明的桌面入口交给系统固定，由用户在启动器中确认。 */
    default void requestDesktopShortcut() { throw new UnsupportedOperationException("宿主不支持模块桌面入口"); }

    <T> void request(Callable<T> action, Consumer<T> success, Consumer<Throwable> failure);
}
