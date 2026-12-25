/* 模块任务属于本次启用周期，与页面显示、隐藏和重建无关。 */
package com.fongmi.vodplus.module;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public interface ModuleTasks {
    interface Handle extends AutoCloseable {
        void cancel();
        @Override default void close() { cancel(); }
    }

    boolean isActive();
    default Handle execute(Runnable action) { return schedule(action, 0, TimeUnit.MILLISECONDS); }
    Handle schedule(Runnable action, long delay, TimeUnit unit);
    /** 同一任务不重叠，错过的周期合并，避免唤醒时补跑大量任务。 */
    Handle scheduleAtFixedRate(Runnable action, long delay, long period, TimeUnit unit);
    /** 首次订阅和默认网络变化时，后台通知当前是否有网络，不保证目标站点可达。 */
    Handle onNetworkChanged(Consumer<Boolean> listener);
    void cancelAll();
}
