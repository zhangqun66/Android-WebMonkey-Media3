package com.fongmi.vodplus.module;

import com.github.catvod.crawler.Spider;

import java.util.Map;

public interface CrawlerEngine {
    boolean supports(SourceRequest request);
    Spider create(SourceRequest request);
    String homeRoute(String route);
    boolean isReadingSource(String key);
    String normalizeConfig(String key, String config);
    Object[] proxy(String key, Map<String, String> params);
    boolean supportsVodPlacement();
}
