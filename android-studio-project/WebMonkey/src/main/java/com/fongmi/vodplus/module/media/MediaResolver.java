/* 宿主进入受保护的详情或播放流程后，在后台恢复剧集或获取最新播放信息。 */
package com.fongmi.vodplus.module.media;

import org.json.JSONObject;

public interface MediaResolver {
    default ModuleMedia restore(String instanceId, String mediaId) throws Exception { return null; }
    JSONObject resolve(String instanceId, String mediaId, String line, ModuleEpisode episode) throws Exception;
}
