/* 单集传入直连地址或动态资源标识，额外播放参数沿用爬虫结果的公开字段。 */
package com.fongmi.vodplus.module.media;

import org.json.JSONObject;

public final class ModuleEpisode {
    public final String id, label, resource, options;
    public final boolean dynamic;

    private ModuleEpisode(String id, String label, String resource, boolean dynamic, String options) {
        if (id == null || id.isEmpty() || label == null || label.isEmpty() || resource == null || resource.isEmpty())
            throw new IllegalArgumentException("剧集信息不完整");
        this.id = id;
        this.label = label;
        this.resource = resource;
        this.dynamic = dynamic;
        this.options = options;
    }

    public static ModuleEpisode direct(String id, String label, String url) {
        return new ModuleEpisode(id, label, url, false, "{}");
    }

    public static ModuleEpisode dynamic(String id, String label, String reference) {
        return new ModuleEpisode(id, label, reference, true, "{}");
    }

    public ModuleEpisode options(JSONObject value) {
        return new ModuleEpisode(id, label, resource, dynamic, value.toString());
    }
}
