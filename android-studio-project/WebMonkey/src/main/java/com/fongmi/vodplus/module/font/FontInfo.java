/* 字体目录条目，宿主保存 ID，扩展无需持有私有字体路径。 */
package com.fongmi.vodplus.module.font;

public final class FontInfo {
    public final String id, name, source;
    public final boolean removable;

    public FontInfo(String id, String name, String source, boolean removable) {
        this.id = id;
        this.name = name;
        this.source = source;
        this.removable = removable;
    }
}
