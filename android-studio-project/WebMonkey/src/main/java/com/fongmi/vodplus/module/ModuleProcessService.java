/* Android 私有进程槽的模块实现。系统负责外层 Service 的生命周期和 Binder 身份。 */
package com.fongmi.vodplus.module;

import android.app.Service;
import android.content.Context;

public abstract class ModuleProcessService extends Service {
    private Service owner;

    public final void attachModule(Context context, Service owner) {
        this.owner = owner;
        attachBaseContext(context);
    }

    /** 原生内容进程完成启动后可以只保留绑定关系。 */
    protected final void stopModuleSelf() { owner.stopSelf(); }
}
