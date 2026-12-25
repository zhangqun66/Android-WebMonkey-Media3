/* 内容实例描述；账号凭据保存在模块数据目录，不写入展示信息。 */
package com.fongmi.vodplus.module;

public final class ModuleSource {
    public final String moduleId;
    public final String instanceId;
    public final String name;
    public final String api;
    public final String extension;

    public ModuleSource(
            String moduleId, String instanceId, String name, String api, String extension) {
        this.moduleId = moduleId;
        this.instanceId = instanceId;
        this.name = name;
        this.api = api;
        this.extension = extension;
    }
}
