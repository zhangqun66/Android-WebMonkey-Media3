/* 配置分发快照，language 保留文档代码块给出的语言。 */
package com.fongmi.vodplus.module;

public final class SourceRequest {
    public final String key;
    public final String api;
    public final String extension;
    public final String jar;
    public final String language;

    public SourceRequest(String key, String api, String extension, String jar, String language) {
        this.key = value(key);
        this.api = value(api);
        this.extension = value(extension);
        this.jar = value(jar);
        this.language = value(language);
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }
}
