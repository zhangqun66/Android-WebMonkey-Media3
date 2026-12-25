/* 独立浏览器标签；页面读取在工作线程调用，关闭可从任意线程取消待办。 */
package com.fongmi.vodplus.module;

import org.json.JSONObject;
import java.util.Map;

public interface BrowserSession extends AutoCloseable {
    JSONObject open(String url, Map<String, String> headers, boolean visible, long timeout) throws Exception;
    Object evaluate(String script, long timeout) throws Exception;
    /** 无法从公开导航 API 读取实际响应时返回 available=false，不能伪造 HTTP 200。 */
    JSONObject responseHeaders() throws Exception;
    /** null 表示会话不能导出 Cookie，空字符串才表示可读取但当前没有 Cookie。 */
    String cookie(String url) throws Exception;
    void visible(boolean visible) throws Exception;
    boolean isVisible();
    void close();
}
