package io.github.xiaowuiot.env.platform.alarm;

import java.util.Set;

/**
 * 编译好的规则（内存里，判断时用）。
 *
 * @param orgs 范围为 ALL 时生效的组织（所属组织及下级）；为空表示不限（归顶级组织的规则，含没挂站点的数采仪）
 */
public record CompiledRule(long id, String name, RuleType type, String scope, Set<Long> scopeIds, Set<Long> orgs,
                           long ownerOrgId, RuleParams params, int level) {

    /** 这台数采仪在不在规则范围内。 */
    public boolean matches(Long dauId, Long siteId, Long orgId) {
        return switch (scope) {
            case "SITE" -> siteId != null && scopeIds.contains(siteId);
            case "DAU" -> dauId != null && scopeIds.contains(dauId);
            default -> orgs == null || orgId != null && orgs.contains(orgId);
        };
    }

    /** 和设备无关的对象（转发链路）：范围为 ALL 的规则才判断。 */
    public boolean global() {
        return "ALL".equals(scope);
    }
}
