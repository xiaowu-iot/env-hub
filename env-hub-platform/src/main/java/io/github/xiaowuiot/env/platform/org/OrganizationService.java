package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 组织树。非超级管理员只能看到、管理自己组织及下级。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class OrganizationService {

    private final OrganizationRepository repository;
    private final OrgHierarchy hierarchy;
    private final DataScopeResolver scopes;
    private final List<OrgReferenceCheck> referenceChecks;

    public record OrgForm(@NotBlank @Size(max = 64) String name, @Size(max = 64) String code, @NotNull Long parentId,
                          Integer sort, @Size(max = 32) String contact, @Size(max = 32) String phone,
                          @Size(max = 255) String remark) {
    }

    public record OrgNode(long id, String name, String code, Long parentId, int sort, String contact, String phone,
                          String remark, List<OrgNode> children) {
    }

    /** 当前用户可见的组织树（可能是森林：用户所在组织作为根）。 */
    @Transactional(readOnly = true)
    public List<OrgNode> tree() {
        DataScope scope = scopes.current();
        List<Organization> all = repository.findAllByOrderBySortAscIdAsc().stream()
                .filter(o -> scope.allows(o.getId())).toList();
        Map<Long, List<Organization>> byParent = new LinkedHashMap<>();
        for (Organization o : all) {
            byParent.computeIfAbsent(o.getParentId(), k -> new ArrayList<>()).add(o);
        }
        Set<Long> visible = all.stream().map(Organization::getId).collect(Collectors.toSet());
        return all.stream()
                .filter(o -> o.getParentId() == null || !visible.contains(o.getParentId()))
                .map(o -> node(o, byParent))
                .toList();
    }

    private OrgNode node(Organization o, Map<Long, List<Organization>> byParent) {
        List<OrgNode> children = byParent.getOrDefault(o.getId(), List.of()).stream()
                .sorted(Comparator.comparingInt(Organization::getSort).thenComparing(Organization::getId))
                .map(c -> node(c, byParent)).toList();
        return new OrgNode(o.getId(), DefaultOrg.displayName(o.getId(), o.getName()), o.getCode(), o.getParentId(), o.getSort(), o.getContact(),
                o.getPhone(), o.getRemark(), children);
    }

    @Transactional(readOnly = true)
    public Organization get(long id) {
        Organization o = repository.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.org")));
        scopes.checkOrg(o.getId());
        return o;
    }

    @Transactional
    public Organization create(OrgForm form) {
        Organization parent = get(form.parentId());
        Organization o = new Organization();
        apply(o, form);
        o.setParentId(parent.getId());
        // 路径里要有自己的 ID：先分配 ID 再算路径
        o.setId(Ids.next());
        o.setPath(Organization.childPath(parent.getPath(), o.getId()));
        Organization saved = repository.save(o);
        invalidateAfterCommit();
        return saved;
    }

    @Transactional
    public Organization update(long id, OrgForm form) {
        Organization o = get(id);
        String stored = o.getName();
        apply(o, form);
        // 英文界面里内置组织显示的是翻译后的名称，原样保存时不能把翻译写进库
        o.setName(DefaultOrg.storedName(id, stored, o.getName()));
        if (o.getParentId() != null && !Objects.equals(o.getParentId(), form.parentId())) {
            move(o, get(form.parentId()));
        }
        invalidateAfterCommit();
        return o;
    }

    private void move(Organization o, Organization parent) {
        if (parent.getPath().startsWith(o.getPath())) {
            throw new BizException(PlatformError.ORG_MOVE_INTO_SELF);
        }
        String oldPath = o.getPath();
        String newPath = Organization.childPath(parent.getPath(), o.getId());
        o.setParentId(parent.getId());
        repository.saveAndFlush(o);
        repository.rewritePaths(oldPath, oldPath.length(), newPath);
    }

    @Transactional
    public void delete(long id) {
        Organization o = get(id);
        if (o.getParentId() == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.org.rootNoDelete");
        }
        if (repository.existsByParentId(id)) {
            throw new BizException(PlatformError.ORG_HAS_CHILDREN);
        }
        for (OrgReferenceCheck check : referenceChecks) {
            if (check.referenced(id)) {
                throw BizException.i18n(PlatformError.ORG_IN_USE, "platform.org.stillHas", check.label());
            }
        }
        repository.delete(o);
        invalidateAfterCommit();
    }

    private static void apply(Organization o, OrgForm form) {
        o.setName(form.name().trim());
        o.setCode(form.code());
        o.setSort(form.sort() == null ? 0 : form.sort());
        o.setContact(form.contact());
        o.setPhone(form.phone());
        o.setRemark(form.remark());
    }

    private void invalidateAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    hierarchy.invalidate();
                }
            });
        } else {
            hierarchy.invalidate();
        }
    }
}
