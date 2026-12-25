/* 详情扩展按宿主已确认的影片和插槽创建页面，不持有宿主播放器。 */
package com.fongmi.vodplus.module.detail;

import com.fongmi.vodplus.module.ModulePage;

public interface DetailProvider {
    /** 返回 null 表示本片不提供该区域。route 来自签名清单 detailSlots。 */
    ModulePage create(String route, DetailHost detail);
}
