package io.github.xiaowuiot.env.platform.ledger;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DauRepository extends JpaRepository<Dau, Long>, JpaSpecificationExecutor<Dau> {

    Optional<Dau> findByMn(String mn);

    boolean existsByMn(String mn);

    boolean existsBySiteId(Long siteId);

    List<Dau> findBySiteId(Long siteId);

    /** 每个站点的数采仪数、在线数：[siteId, 总数, 在线数] */
    @Query("select d.siteId, count(d), sum(case when s.online = true then 1 else 0 end) from Dau d "
            + "left join DeviceState s on s.dauId = d.id where d.siteId in :siteIds group by d.siteId")
    List<Object[]> countBySites(@Param("siteIds") Collection<Long> siteIds);

    /** 锁住一行（事务内 select ... for update），按数采仪串行化的操作用 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Dau d where d.id = :id")
    Optional<Dau> lockById(@Param("id") long id);
}
