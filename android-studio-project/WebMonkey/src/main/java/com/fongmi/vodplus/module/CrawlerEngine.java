/* 引擎自行识别与执行配置；不支持时返回 null，宿主保留原错误流程。 */
package com.fongmi.vodplus.module;

import com.github.catvod.crawler.Spider;
import java.util.Map;

public interface CrawlerEngine {
    default String normalizeConfig(String content, String sourceUrl) throws Exception {
        return null;
    }

    boolean supports(SourceRequest request);

    /** 可读取脚本确认协议；候选后缀相同但内容不匹配时返回 null，让宿主继续分发。 */
    Spider create(SourceRequest request) throws Exception;

    /** SDK 7：仅在播放器选用该结果时绑定会话，预解析和下载不会触发观看上报。 */
    default PlaybackSession playback(String instanceId, String itemId, String reference) {
        return null;
    }

    default void release(String key) {}

    default void clear() {}

    default void recent(String key) {}

    default Object[] proxy(String protocol, Map<String, String> parameters) throws Exception {
        return null;
    }

    default boolean isReadingSource(String api) {
        return false;
    }
}
