package io.github.xiaowuiot.env.platform.user;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {

    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    boolean existsByOrgId(Long orgId);

    @Query("select u.id from User u join u.roleIds r where r = :roleId")
    List<Long> findIdsByRoleId(@Param("roleId") long roleId);

    // 登录计数用原子更新：并发输错时不会因为乐观锁冲突漏记
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.failedAttempts = u.failedAttempts + 1 where u.id = :id")
    int incrementFailures(@Param("id") long id);

    @Query("select u.failedAttempts from User u where u.id = :id")
    int failures(@Param("id") long id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.failedAttempts = 0, u.lockedUntil = :until where u.id = :id")
    int lock(@Param("id") long id, @Param("until") Instant until);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.failedAttempts = 0, u.lockedUntil = null, u.lastLoginAt = :now, u.lastLoginIp = :ip "
            + "where u.id = :id")
    int loginSucceeded(@Param("id") long id, @Param("now") Instant now, @Param("ip") String ip);
}
