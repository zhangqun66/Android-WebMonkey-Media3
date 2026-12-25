/* 原生适配器的统一加载入口；手机版从模块读取，大屏保持系统库加载。 */
package com.fongmi.vodplus.module;

import java.io.File;

public final class NativeLibraries {
    public interface Provider {
        boolean load(String name) throws Exception;

        File asset(String name) throws Exception;
    }

    private static volatile Provider provider;

    private NativeLibraries() {}

    public static void install(Provider value) {
        provider = value;
    }

    public static void loadLibrary(String name) {
        try {
            Provider current = provider;
            if (current == null || !current.load(name)) System.loadLibrary(name);
        } catch (Exception error) {
            UnsatisfiedLinkError failure = new UnsatisfiedLinkError(error.getMessage());
            failure.initCause(error);
            throw failure;
        }
    }

    public static File asset(String name) throws Exception {
        Provider current = provider;
        return current == null ? null : current.asset(name);
    }
}
