/* SDK 11 内容会话。扩展自行解释数据，也可以复用宿主的详情、播放解析和音乐服务。 */
package com.fongmi.vodplus.module.content;

import org.json.JSONObject;

public interface ContentHost {
    String handler();
    String route();
    String type();
    String site();
    String id();
    String title();
    String poster();
    /** 点击项的原始字段及透传的 vod_extra，列表没有详情也可直接打开。 */
    JSONObject item();
    /** 以下三个方法在工作线程调用，队列按页读取，避免复制整批海报。 */
    JSONObject queue(int offset, int limit) throws Exception;
    JSONObject detail() throws Exception;
    JSONObject resolve(String flag, String episode) throws Exception;
    /** 进度单位由处理器定义，按配置、站源、条目和处理器隔离。 */
    long progress();
    void saveProgress(long position);
    MusicHost music();
    /** 返回原生处理流程，本次不再匹配扩展。 */
    void openOriginal();
}
