/* 页面中的 VPN 操作入口，启动前由宿主发起 Android 系统授权。 */
package com.fongmi.vodplus.module;

import android.os.Bundle;
import java.util.function.Consumer;

public interface VpnControl {
    /** 回调表示启动请求是否被接受；隧道状态由模块自行展示。 */
    void start(Bundle options, Consumer<Boolean> accepted);

    /** SDK 12：仅由可见页面响应用户操作，允许或禁止当前模块自动恢复。 */
    default boolean allowRestore(boolean allow) { return false; }

    void stop();

    boolean isRunning();
}
