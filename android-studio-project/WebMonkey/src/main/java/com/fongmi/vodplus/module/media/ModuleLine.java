/* 每条线路按加入顺序选集，剧集 ID 在同一线路中唯一。 */
package com.fongmi.vodplus.module.media;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

public final class ModuleLine {
    public final String name;
    public final List<ModuleEpisode> episodes;

    private ModuleLine(Builder b) {
        if (b.name == null || b.name.trim().isEmpty() || b.name.contains("$") || b.items.isEmpty())
            throw new IllegalArgumentException("线路名称不能含 $ 且至少需要一集");
        name = b.name.trim();
        episodes = Collections.unmodifiableList(new ArrayList<>(b.items));
    }

    public static Builder builder(String name) { return new Builder(name); }

    public static final class Builder {
        private final String name;
        private final HashSet<String> ids = new HashSet<>();
        private final List<ModuleEpisode> items = new ArrayList<>();
        private Builder(String name) { this.name = name; }
        public Builder addEpisode(String id, String label, String url) {
            return addEpisode(ModuleEpisode.direct(id, label, url));
        }
        public Builder addEpisode(ModuleEpisode item) {
            if (!ids.add(item.id)) throw new IllegalArgumentException("重复剧集 ID");
            items.add(item);
            return this;
        }
        public ModuleLine build() { return new ModuleLine(this); }
    }
}
