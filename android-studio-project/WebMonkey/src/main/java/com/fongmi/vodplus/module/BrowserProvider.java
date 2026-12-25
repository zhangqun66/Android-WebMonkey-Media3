/* 模块浏览器能力：按调用方建立独立页面，窗口策略由模块设置决定。 */
package com.fongmi.vodplus.module;

public interface BrowserProvider {
    BrowserSession create(String owner) throws Exception;
    boolean showVerificationWindow();
    int tabLimit();
}
