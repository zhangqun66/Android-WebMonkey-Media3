/* 外部系统界面返回值，不向模块暴露宿主 Activity 的回调实现。 */
package com.fongmi.vodplus.module;

import android.content.Intent;

public final class ExternalResult {
    public final int resultCode;
    public final Intent data;

    public ExternalResult(int resultCode, Intent data) {
        this.resultCode = resultCode;
        this.data = data;
    }
}
