/* 公开设置的类型、当前值与批量更新结果，键名与手机版设置中心一致。 */
package com.fongmi.vodplus.module.settings;

import org.json.JSONArray;
import org.json.JSONObject;

public interface SettingsHost {
    JSONArray list() throws Exception;
    JSONObject update(JSONObject values) throws Exception;
    JSONObject theme() throws Exception;
    void applyTheme(JSONObject theme) throws Exception;
    void resetTheme();
}
