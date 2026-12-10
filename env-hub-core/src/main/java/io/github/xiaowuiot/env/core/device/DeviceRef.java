package io.github.xiaowuiot.env.core.device;

import java.util.Objects;

/**
 * 一台数采仪在平台里的身份：接入层只认 MN，平台把它对到档案（数采仪、站点、组织）上。
 * 事件里都带这个对象，下游不用再查库就能按站点、按组织过滤。
 *
 * @param mn       数采仪编码 MN；2025 版待激活的数采仪 MN 为空，这里用空字符串
 * @param dauId    数采仪档案 ID，未登记为空
 * @param siteId   所属站点（排口 / 监测点）ID，未登记为空
 * @param siteName 站点名称
 * @param orgId    所属组织 ID，用于数据权限
 */
public record DeviceRef(String mn, Long dauId, Long siteId, String siteName, Long orgId) {

    public DeviceRef {
        Objects.requireNonNull(mn, "mn");
    }

    /** 还没有登记的数采仪。 */
    public static DeviceRef unregistered(String mn) {
        return new DeviceRef(mn, null, null, null, null);
    }

    public boolean registered() {
        return dauId != null;
    }

    /** 展示用名称：有站点名用站点名，否则用 MN。 */
    public String displayName() {
        return siteName != null && !siteName.isBlank() ? siteName : mn;
    }
}
