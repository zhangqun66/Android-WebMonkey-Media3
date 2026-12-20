package com.github.warren_bank.webmonkey.spider;

import android.content.Context;

import com.github.catvod.crawler.Spider;

import java.util.HashMap;
import java.util.List;

/**
 * yt-java-fix1: 内置油管源（YoutubeEngine，Go 引擎纯 Java 移植），
 * 不用 JSON/线路、不用 yt64.so。分类读 lz/youtube.txt 的
 * class/filters，没有就用原版默认三类。
 */
public class SpiderYoutube extends Spider {

    @Override
    public void init(Context context, String extend) throws Exception {
        YoutubeEngine.init(extend == null ? "" : extend);
        SpiderLog.log("yt-java-fix1 spider init");
    }

    @Override
    public String homeContent(boolean filter) throws Exception {
        return YoutubeEngine.home(filter);
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter,
            HashMap<String, String> extend) throws Exception {
        return YoutubeEngine.cate(tid, pg, extend);
    }

    @Override
    public String detailContent(List<String> ids) throws Exception {
        if (ids == null || ids.isEmpty()) return "";
        return YoutubeEngine.detail(ids.get(0));
    }

    @Override
    public String searchContent(String key, boolean quick)
            throws Exception {
        return YoutubeEngine.search(key, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg)
            throws Exception {
        return YoutubeEngine.search(key, pg);
    }

    @Override
    public String playerContent(String flag, String id,
            List<String> vipFlags) throws Exception {
        return YoutubeEngine.player(flag, id);
    }
}
