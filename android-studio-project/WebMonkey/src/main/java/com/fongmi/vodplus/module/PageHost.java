package com.fongmi.vodplus.module;

import android.content.Context;
import android.content.Intent;

import java.util.function.Consumer;

public interface PageHost {
    Context context();
    ModuleEnvironment environment();
    void back();
    void message(String message);
    void launch(Intent intent, Consumer<ExternalResult> callback);
    void permissions(String[] permissions, Consumer<boolean[]> callback);
}
