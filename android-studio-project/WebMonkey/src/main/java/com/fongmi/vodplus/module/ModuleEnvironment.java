/* 模块运行上下文；UI 使用宿主主题 Context，资源与数据目录属于模块。 */
package com.fongmi.vodplus.module;

import android.content.Context;
import java.io.File;

public interface ModuleEnvironment {
    String moduleId();

    String abi();

    Context context();

    File assetsDirectory();

    File nativeDirectory();

    File dataDirectory();

    /** 当前进程固定使用的模块包，包含浏览器运行时读取的原始资产。 */
    default File archive() { return new File(assetsDirectory().getParentFile(), "module.vpm"); }

    HostServices host();

    /** SDK 10：能力名称只表示接口存在，实际业务由宿主逐次校验。 */
    default boolean supports(String capability) { return false; }

    default com.fongmi.vodplus.module.catalog.CatalogHost catalog() {
        throw new UnsupportedOperationException("当前宿主不支持内容服务");
    }

    default com.fongmi.vodplus.module.settings.SettingsHost settings() {
        throw new UnsupportedOperationException("当前宿主不支持设置服务");
    }

    default com.fongmi.vodplus.module.settings.ConfigHost config() {
        throw new UnsupportedOperationException("当前宿主不支持配置服务");
    }

    default com.fongmi.vodplus.module.font.FontHost fonts() {
        throw new UnsupportedOperationException("当前宿主不支持字体服务");
    }

    /** SDK 12：由宿主按模块管理的任务，停用后旧句柄失效。 */
    default ModuleTasks tasks() { throw new UnsupportedOperationException("宿主未提供后台任务"); }

    /** SDK 12：只允许恢复已有授权和用户明确允许的设备 VPN。 */
    default VpnRestore vpn() { throw new UnsupportedOperationException("宿主未提供 VPN 恢复"); }

    /** SDK 8：仅向声明 proxy 能力的模块提供宿主代理设置。 */
    default ProxyHost proxy() { throw new UnsupportedOperationException("宿主未提供代理能力"); }
}
