/* 模块唯一入口，宿主按清单加载，能力可以按需组合。 */
package com.fongmi.vodplus.module;

public interface ModuleEntry {
    int API_VERSION = 12;
    // 加载器接受的最低接口版本。
    int MIN_SUPPORTED_VERSION = 3;

    /** 只保存环境并执行轻量本地初始化，禁止联网、启动服务或调度后台业务。 */
    void attach(ModuleEnvironment environment) throws Exception;

    default CrawlerEngine engine() {
        return null;
    }

    default PageProvider pages() {
        return null;
    }

    /** SDK 6：浏览器的页面会话和管理界面归已安装的引擎模块。 */
    default BrowserProvider browser() { return null; }

    /** 每次连接创建一个会话，连接结束由宿主调用 close。 */
    default VpnSession createVpn() {
        return null;
    }

    /** 仅声明入口能力，是否显示由宿主的模块公共设置决定。 */
    default java.util.List<ModuleTab> tabs() {
        return java.util.Collections.emptyList();
    }

    /** SDK 8：仅恢复用户已选择的内部代理，禁止在后台申请 VPN 授权。 */
    default void onProxySettingsChanged() {}

    /** 停用后实例可能被再次启用，先停止当前代理。 */
    default void stopProxy() {}

    /** 重新启用已加载的代理模块，恢复页面操作。 */
    default void onProxyEnabled() {}

    /** SDK 10：详情页只按需创建已注册的内容。 */
    default com.fongmi.vodplus.module.detail.DetailProvider detail() { return null; }

    /** 整剧中的动态地址和跨进程恢复均由本模块处理。 */
    default com.fongmi.vodplus.module.media.MediaResolver media() { return null; }

    /** SDK 11：清单声明 lifecycle 后由宿主在工作线程按启停顺序通知。 */
    default void onInstall() throws Exception {}
    default void onUpdate(int previousVersionCode) throws Exception {}
    default void onEnable() throws Exception {}
    /** 主功能就绪后调度后台业务，回调串行派发，不在此等待网络或内核完成。 */
    default void onHostReady() throws Exception {}
    /** SDK 12：只向已就绪的模块派发进程可见性和系统内存事件。 */
    default void onHostForeground() {}
    default void onHostBackground() {}
    default void onTrimMemory(int level) {}
    default void onDisable() throws Exception {}
    default void onUninstall() throws Exception {}

    /** 在主线程创建内容页。使用现有 PageProvider 时默认按清单 route 查找。 */
    default ModulePage onContentOpen(com.fongmi.vodplus.module.content.ContentHost content) {
        PageProvider provider = pages();
        return provider == null ? null : provider.create(content.route(), content.id());
    }
    default void onContentClose(com.fongmi.vodplus.module.content.ContentHost content) {}

    default void close() throws Exception {}
}
