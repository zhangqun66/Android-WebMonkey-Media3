/* 模块实现协议和数据转发；宿主在同一后台线程调用 start 与 close。 */
package com.fongmi.vodplus.module;

import android.os.Bundle;

public interface VpnSession extends AutoCloseable {
    /** 初始化后返回，持续转发使用模块自己的任务；初始化必须响应线程中断。 */
    void start(VpnHost host, Bundle options) throws Exception;

    /** SDK 12：通知栏主动断开或系统撤销时，在 close 前撤销模块的重连意愿。 */
    default void onDisconnected() {}

    /** 停止转发并关闭模块持有的套接字、任务及原生资源。 */
    @Override
    void close() throws Exception;
}
