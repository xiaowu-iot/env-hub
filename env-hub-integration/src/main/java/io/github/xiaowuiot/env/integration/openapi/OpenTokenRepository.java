package io.github.xiaowuiot.env.integration.openapi;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface OpenTokenRepository extends JpaRepository<OpenToken, Long>, JpaSpecificationExecutor<OpenToken> {

    Optional<OpenToken> findByTokenHash(String tokenHash);

    boolean existsByOrgId(Long orgId);

    @Modifying
    @Query("update OpenToken t set t.lastUsedAt = :at, t.lastUsedIp = :ip where t.id = :id")
    int touch(@Param("id") long id, @Param("at") Instant at, @Param("ip") String ip);
}
