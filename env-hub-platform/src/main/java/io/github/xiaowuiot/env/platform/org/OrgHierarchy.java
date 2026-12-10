package io.github.xiaowuiot.env.platform.org;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

/**
 * 组织层级缓存：组织 → 自己及全部下级的 ID 集合。数据权限每个请求都要用，组织又很少变，缓存命中率接近 100%。
 * 组织有任何变动就整体失效（组织数量少，重建代价可以忽略）；集群下其他节点靠 1 分钟过期兜底。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class OrgHierarchy {

    private final LoadingCache<Long, Set<Long>> subtrees;

    public OrgHierarchy(OrganizationRepository repository) {
        this.subtrees = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(Duration.ofMinutes(1))
                .build(orgId -> repository.findById(orgId)
                        .map(o -> Set.copyOf(new HashSet<>(repository.findSubtreeIds(o.getPath()))))
                        .orElse(Set.of()));
    }

    /** 组织自己和全部下级；组织不存在返回空集合。 */
    public Set<Long> subtree(long orgId) {
        return subtrees.get(orgId);
    }

    public boolean contains(long ancestorId, long orgId) {
        return subtree(ancestorId).contains(orgId);
    }

    public void invalidate() {
        subtrees.invalidateAll();
    }
}
