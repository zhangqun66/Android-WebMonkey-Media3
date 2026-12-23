package com.fongmi.vodplus.module;

import android.content.Context;

import java.io.File;

// vpm-host-fix1: .vpm plugin host API, compatible with FongMi vodplus modules.
public interface ModuleEnvironment {
    Context context();
    File assetsDirectory();
    File dataDirectory();
    String moduleId();
    HostServices host();
    File nativeDirectory();
    File archive();
}
