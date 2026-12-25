package com.github.warren_bank.webmonkey.spider;
import com.fongmi.vodplus.module.*;
import com.github.catvod.crawler.Spider;
import java.util.*;
public class VpmEngineRegistry {
    private static final List<CrawlerEngine> engines=new ArrayList<>();
    private static final List<ModuleSource> sources=new ArrayList<>();
    public static synchronized void register(CrawlerEngine e){ if(e!=null&&!engines.contains(e)) engines.add(e); }
    public static synchronized void registerSource(ModuleSource s){ if(s!=null){ for(ModuleSource x:sources) if(x.instanceId.equals(s.instanceId)) return; sources.add(s);} }
    public static synchronized void removeSource(String moduleId,String instanceId){ sources.removeIf(x->x.moduleId.equals(moduleId)&&x.instanceId.equals(instanceId)); }
    public static synchronized List<ModuleSource> sources(){ return new ArrayList<>(sources); }
    public static synchronized Spider create(String key,String api){ SourceRequest r=new SourceRequest(key,api,"","",""); for(CrawlerEngine e:engines){ try{ if(e.supports(r)) return e.create(r);}catch(Throwable ignored){} } return null; }
}
