package com.fongmi.vodplus.module;

import android.content.Context;
import android.content.Intent;
import android.widget.ImageView;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

public interface PageHost {
    Context context();
    ModuleEnvironment environment();
    void back();
    void message(String message);
    void image(String url, ImageView view);
    void openDetail(String siteKey, String vodId, String name, String pic);
    default void openPage(String route, String title) {}
    <T> void request(Callable<T> task, Consumer<T> onSuccess, Consumer<Throwable> onError);
    void launch(Intent intent, Consumer<ExternalResult> callback);
    void permissions(String[] permissions, Consumer<Map<String, Boolean>> callback);
}
