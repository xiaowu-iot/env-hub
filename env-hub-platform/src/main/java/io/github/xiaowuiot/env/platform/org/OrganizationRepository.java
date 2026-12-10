package io.github.xiaowuiot.env.platform.org;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface OrganizationRepository extends JpaRepository<Organization, Long> {

    @Query("select o.id from Organization o where o.path like concat(:path, '%')")
    List<Long> findSubtreeIds(@Param("path") String path);

    List<Organization> findByPathStartingWithOrderBySortAscIdAsc(String path);

    List<Organization> findAllByOrderBySortAscIdAsc();

    boolean existsByParentId(Long parentId);

    /** 移动组织时整体改写子树路径前缀。 */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Organization o set o.path = concat(:newPrefix, substring(o.path, :oldLength + 1)) "
            + "where o.path like concat(:oldPrefix, '%')")
    int rewritePaths(@Param("oldPrefix") String oldPrefix, @Param("oldLength") int oldLength,
                     @Param("newPrefix") String newPrefix);
}
