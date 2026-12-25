/* 轻量公共服务，不向模块暴露 Activity 或内部配置实现。 */
package com.fongmi.vodplus.module;

import java.util.Map;

public interface HostServices {
    void log(String moduleId, String message);

    String request(String method, String url, Map<String, String> headers, String body)
            throws Exception;

    void registerSource(ModuleSource source);

    void removeSource(String moduleId, String instanceId);

    /** SDK 6：将模块当前标签交给宿主的模块页面容器展示。 */
    default void showModulePage(String moduleId, String route, String instanceId) {
        throw new UnsupportedOperationException("宿主不支持模块浏览器窗口");
    }
}
