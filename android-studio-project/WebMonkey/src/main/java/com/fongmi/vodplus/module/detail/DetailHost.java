/* 当前详情的安全快照和受控选集、播放操作。 */
package com.fongmi.vodplus.module.detail;

import org.json.JSONObject;

public interface DetailHost {
    /** site、id、title、year、type、director、actors、poster、doubanId、lines，未提供的字段可为空。 */
    JSONObject media();
    /** 读取当前播放状态，时间单位为毫秒。 */
    JSONObject playback();
    /** 完整换肤页可把这个占位容器放在简介正文之前，宿主负责迁移和恢复评论入口。 */
    default android.view.View descriptionHeader() { return null; }

    /** SDK 12：完整详情使用当前影片及真实播放会话，其他容器可返回 null。 */
    default com.fongmi.vodplus.module.slot.SlotHost slots() { return null; }

    /** 普通详情可调整播放区域，未提供的页面返回 NONE。 */
    default com.fongmi.vodplus.module.player.PlayerSurface playerSurface() {
        return com.fongmi.vodplus.module.player.PlayerSurface.NONE;
    }

    void selectEpisode(int line, int episode);
    void control(String action, long value);
}
