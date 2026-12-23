package com.fongmi.vodplus.module;

import android.content.Intent;

public class ExternalResult {
    public final int resultCode;
    public final Intent data;

    public ExternalResult(int resultCode, Intent data) {
        this.resultCode = resultCode;
        this.data = data;
    }
}
