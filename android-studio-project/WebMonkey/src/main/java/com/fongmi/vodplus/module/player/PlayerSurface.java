/* 只控制当前页面的播放器外观，不提供内核、媒体地址和 Android 窗口引用。 */
package com.fongmi.vodplus.module.player;

import java.util.function.Consumer;

public interface PlayerSurface {
    PlayerSurface NONE = new PlayerSurface() {};
    default boolean available() { return false; }
    default boolean apply(PlayerLayout layout) { return false; }
    default void reset() {}

    /** 仅在有效页面投递安全区宽高、滚动距离和宿主独占状态。 */
    default AutoCloseable observe(Consumer<Viewport> listener) { return () -> {}; }

    final class Viewport {
        public final int width, height, scrollY;
        public final boolean fullscreen;

        public Viewport(int width, int height, int scrollY, boolean fullscreen) {
            this.width = width;
            this.height = height;
            this.scrollY = scrollY;
            this.fullscreen = fullscreen;
        }
    }
}
