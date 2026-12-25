/* 阅读图片桥接只持有延迟读取接口，宿主无需依赖阅读规则实现。 */
package com.fongmi.legado;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

public final class LegadoImageRequest {
    private static final String PREFIX = "legado-image://";
    private static final Map<String, Entry> REQUESTS = new ConcurrentHashMap<>();
    private final String id;

    private LegadoImageRequest(String id) {
        this.id = id;
    }

    public static String register(Object owner, Callable<byte[]> reader) {
        String id = UUID.randomUUID().toString();
        REQUESTS.put(id, new Entry(owner, reader));
        return PREFIX + id;
    }

    public static void remove(Object owner) {
        REQUESTS.entrySet().removeIf(entry -> entry.getValue().owner == owner);
    }

    public static boolean supports(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    public static LegadoImageRequest from(String value) {
        if (!supports(value)) throw new IllegalArgumentException("不是阅读图片请求");
        return new LegadoImageRequest(value.substring(PREFIX.length()));
    }

    public InputStream open() throws Exception {
        Entry entry = REQUESTS.get(id);
        if (entry == null) throw new IllegalStateException("阅读图片请求已失效");
        return new ByteArrayInputStream(entry.reader.call());
    }

    @Override
    public boolean equals(Object value) {
        return value instanceof LegadoImageRequest && id.equals(((LegadoImageRequest) value).id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    private static final class Entry {
        final Object owner;
        final Callable<byte[]> reader;

        Entry(Object owner, Callable<byte[]> reader) {
            this.owner = owner;
            this.reader = reader;
        }
    }
}
