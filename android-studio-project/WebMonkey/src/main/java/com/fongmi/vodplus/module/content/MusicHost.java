/* SDK 11 音乐控制接口。播放、焦点、通知和后台续播仍归宿主服务。 */
package com.fongmi.vodplus.module.content;

public interface MusicHost {
    boolean active();
    boolean playing();
    String title();
    String artist();
    String artwork();
    int index();
    long position();
    long duration();
    void toggle();
    void previous();
    void next();
    void seek(long milliseconds);
    void select(int index);
    void stop();
}
