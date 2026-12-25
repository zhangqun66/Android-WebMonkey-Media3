/* 在后台读取配置和执行切换，沿用宿主配置中心的校验及刷新逻辑。 */
package com.fongmi.vodplus.module.settings;

import org.json.JSONObject;

public interface ConfigHost {
    JSONObject snapshot() throws Exception;
    JSONObject execute(String action, JSONObject arguments) throws Exception;
    /** 激活模块自带或生成的点播配置。停用时，仅在用户仍使用此配置时恢复。 */
    default void activateAsset(String path, String name) throws Exception { throw new UnsupportedOperationException(); }
    default void activateJson(JSONObject config, String name) throws Exception { throw new UnsupportedOperationException(); }
    default void restorePrevious() throws Exception { throw new UnsupportedOperationException(); }
}
