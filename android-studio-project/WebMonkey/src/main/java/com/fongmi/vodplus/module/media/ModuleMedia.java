/* 一部作品的稳定身份、展示资料和可切换线路。地址仅用于当前播放会话。 */
package com.fongmi.vodplus.module.media;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ModuleMedia {
    public final String id, title, poster, description, year, startLine, startEpisode;
    public final List<ModuleLine> lines;

    private ModuleMedia(Builder b) {
        if (b.id == null || b.id.trim().isEmpty() || b.title == null || b.title.trim().isEmpty() || b.lines.isEmpty())
            throw new IllegalArgumentException("影片需要 ID、标题和线路");
        id = b.id;
        title = b.title;
        poster = b.poster;
        description = b.description;
        year = b.year;
        startLine = b.startLine;
        startEpisode = b.startEpisode;
        lines = Collections.unmodifiableList(new ArrayList<>(b.lines));
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String id, title, poster = "", description = "", year = "", startLine = "", startEpisode = "";
        private final List<ModuleLine> lines = new ArrayList<>();
        public Builder id(String v) { id = v; return this; }
        public Builder title(String v) { title = v; return this; }
        public Builder poster(String v) { poster = v; return this; }
        public Builder description(String v) { description = v; return this; }
        public Builder year(String v) { year = v; return this; }
        public Builder start(String line, String episode) { startLine = line; startEpisode = episode; return this; }
        public Builder addLine(ModuleLine line) {
            for (ModuleLine item : lines) if (item.name.equals(line.name)) throw new IllegalArgumentException("重复线路");
            lines.add(line);
            return this;
        }
        public ModuleMedia build() { return new ModuleMedia(this); }
    }
}
