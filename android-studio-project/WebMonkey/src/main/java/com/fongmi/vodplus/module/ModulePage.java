package com.fongmi.vodplus.module;

import android.os.Bundle;
import android.view.View;

public interface ModulePage {
    View createView(PageHost host, Bundle savedInstanceState);
    String title();
    void onVisible();
    void onHidden();
    boolean onBack();
    void destroy();
}
