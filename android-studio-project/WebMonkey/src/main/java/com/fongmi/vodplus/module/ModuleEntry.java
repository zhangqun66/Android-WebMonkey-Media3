package com.fongmi.vodplus.module;

public interface ModuleEntry {
    void attach(ModuleEnvironment environment);
    PageProvider pages();
    String settingsRoute();
    default CrawlerEngine engine() { return null; }
    void close();
}
