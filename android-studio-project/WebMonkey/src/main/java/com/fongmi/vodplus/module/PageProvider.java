package com.fongmi.vodplus.module;

import java.util.List;

public interface PageProvider {
    List<ModuleTab> tabs();
    ModulePage create(String route, String params);
}
