package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.platform.common.DataScope;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 导入导出时组织 ID 和名称互查（一次性加载，组织数量少）。导入时只认当前用户范围内的组织。
 */
public final class OrgNames {

    private final Map<Long, String> names = new HashMap<>();
    private final Map<String, Long> ids = new HashMap<>();

    private OrgNames(List<Organization> orgs, DataScope scope) {
        for (Organization o : orgs) {
            String display = DefaultOrg.displayName(o.getId(), o.getName());
            names.put(o.getId(), display);
            if (scope.allows(o.getId())) {
                // 重名时保留第一个（按排序），导入时提示用户改用唯一的名称。内置组织库里的名称和显示的名称都认
                ids.putIfAbsent(o.getName(), o.getId());
                ids.putIfAbsent(display, o.getId());
            }
        }
    }

    public static OrgNames load(OrganizationRepository repository, DataScope scope) {
        return new OrgNames(repository.findAllByOrderBySortAscIdAsc(), scope);
    }

    public String name(Long orgId) {
        return orgId == null ? null : names.get(orgId);
    }

    /** 按名称找组织，名称为空时用默认组织。 */
    public long resolve(String name, long defaultOrgId) {
        if (name == null || name.isBlank()) {
            return defaultOrgId;
        }
        return Optional.ofNullable(ids.get(name.trim()))
                .orElseThrow(() -> BizException.i18n(CommonError.BAD_REQUEST, "platform.org.notFoundOrDenied", name));
    }
}
