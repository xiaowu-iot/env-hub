package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SiteFactorRepository extends JpaRepository<SiteFactor, Long> {

    List<SiteFactor> findBySiteIdOrderByFactorCode(Long siteId);

    void deleteBySiteId(Long siteId);
}
