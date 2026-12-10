package io.github.xiaowuiot.env.platform.security;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AuthSessionRepository extends JpaRepository<AuthSession, Long> {

    Optional<AuthSession> findByRefreshHash(String refreshHash);

    Optional<AuthSession> findByPreviousHash(String previousHash);

    @Query("select s.id from AuthSession s where s.userId = :userId and s.revokedAt is null")
    List<Long> findActiveIds(@Param("userId") long userId);

    @Modifying
    @Query("update AuthSession s set s.revokedAt = :now, s.revokeReason = :reason "
            + "where s.userId = :userId and s.revokedAt is null and s.id <> :keepId")
    int revokeAllExcept(@Param("userId") long userId, @Param("keepId") long keepId, @Param("reason") String reason,
                        @Param("now") Instant now);

    @Modifying
    @Query("delete from AuthSession s where s.expiresAt < :before")
    int deleteExpired(@Param("before") Instant before);
}
