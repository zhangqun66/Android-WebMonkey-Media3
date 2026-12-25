/* 播放器在主线程按顺序通知模块，位置为毫秒。网络请求由模块在后台处理。 */
package com.fongmi.vodplus.module;

public interface PlaybackSession {
    enum Event { START, PROGRESS, STOP }

    void report(Event event, long positionMs, boolean paused);
}
