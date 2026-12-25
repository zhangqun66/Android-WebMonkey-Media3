/* 宿主播放器的展示请求。尺寸、偏移和圆角使用 dp，传入 0 毫秒可直接跟随拖动。 */
package com.fongmi.vodplus.module.player;

public final class PlayerLayout {
    public enum Mode { INLINE, FLOATING, LEFT, RIGHT }
    public enum Anchor { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, CENTER }

    public final Mode mode;
    public final Anchor anchor;
    public final boolean visible;
    public final Integer backdrop;
    public final int x, y, width, height, radius, duration;

    private PlayerLayout(Builder b) {
        if (b.mode == null || b.anchor == null || b.width < 0 || b.height < 0 || b.radius < 0
                || b.duration < 0 || b.duration > 2000 || b.width > 8192 || b.height > 8192
                || Math.abs((long) b.x) > 8192 || Math.abs((long) b.y) > 8192 || b.radius > 4096)
            throw new IllegalArgumentException("播放器布局参数超出范围");
        mode = b.mode;
        anchor = b.anchor;
        visible = b.visible;
        backdrop = b.backdrop;
        x = b.x;
        y = b.y;
        width = b.width;
        height = b.height;
        radius = b.radius;
        duration = b.duration;
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private Mode mode = Mode.INLINE;
        private Anchor anchor = Anchor.TOP_LEFT;
        private boolean visible = true;
        private Integer backdrop;
        private int x, y, width, height, radius, duration;

        public Builder mode(Mode value) { mode = value; return this; }
        public Builder anchor(Anchor value) { anchor = value; return this; }
        /** 从所选边缘向内偏移，居中模式使用水平、垂直有符号偏移。 */
        public Builder position(int x, int y) { this.x = x; this.y = y; return this; }
        /** 省略高度时按 16:9 计算，音乐胶囊保留原比例。 */
        public Builder size(int width, int height) { this.width = width; this.height = height; return this; }
        public Builder radius(int radius) { this.radius = radius; return this; }
        /** 纯色背景可同步遮住独立视频层的四个角。 */
        public Builder backdrop(int argb) { backdrop = argb; return this; }
        public Builder visible(boolean visible) { this.visible = visible; return this; }
        public Builder animate(int milliseconds) { duration = milliseconds; return this; }
        public PlayerLayout build() { return new PlayerLayout(this); }
    }
}
