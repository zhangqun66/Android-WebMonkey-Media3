/* SDK 8：模块代理只连接宿主回环端口，生效范围由宿主按请求判断。 */
package com.fongmi.vodplus.module;

import java.util.Map;
import java.util.Set;

public interface ProxyHost {
    // 模块私有配置。只增加编译期常量，保留 SDK 8/9 已发布的连接接口。
    String PREFERENCES = "proxy";
    String PORT = "port";
    String BYPASS = "bypass";
    int DEFAULT_PORT = 7890;

    /** 兼容仍从宿主读取端口和开关的旧版扩展。 */
    @Deprecated int port();
    @Deprecated boolean enabled();
    Map<String, String> scopes();
    Set<String> excluded();
    void exclude(Set<String> keys);

    /** 记录内部模式的恢复意愿，暂停时由模块取消。 */
    void resumeInternal(boolean enabled);

    /** 内核确认可用后接入。设备 VPN 模式下，宿主自身通过该端口补齐转发。 */
    void connected(int port, boolean vpn);
    void disconnected();
}
