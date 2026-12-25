/* 进程内恢复已建立过的 VPN。首次连接和系统授权仍由页面负责。 */
package com.fongmi.vodplus.module;

import android.os.Bundle;

public interface VpnRestore {
    enum Result { ACCEPTED, DISABLED, NOT_AUTHORIZED, NOT_FOREGROUND, BUSY, UNAVAILABLE }
    boolean isAuthorized();
    boolean isRunning();
    boolean isAllowed();
    /** 返回请求受理结果，实际建立和错误经 VpnSession 处理。 */
    Result restore(Bundle options);
    void stop();
}
