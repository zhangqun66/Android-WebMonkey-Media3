package com.fongmi.vodplus.module;

public class ModuleSource {
    public final String key;
    public final String name;
    public final String api;
    public final String type;
    public final String ext;

    public ModuleSource(String key, String name, String api, String type, String ext) {
        this.key = key;
        this.name = name;
        this.api = api;
        this.type = type;
        this.ext = ext;
    }
}
