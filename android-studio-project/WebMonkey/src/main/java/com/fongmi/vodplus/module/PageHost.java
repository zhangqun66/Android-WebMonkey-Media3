package com.fongmi.vodplus.module;

import android.content.Context;
import android.content.Intent;
import android.widget.ImageView;

import java.util.function.Consumer;

public interface PageHost {
    Context context();
    ModuleEnvironment environment();
    void back();
    void message(String message);
    void image(String url, ImageView view);
    void launch(Intent intent, Consumer<ExternalResult> callback);
    void permissions(String[] permissions, Consumer<boolean[]> callback);
}
