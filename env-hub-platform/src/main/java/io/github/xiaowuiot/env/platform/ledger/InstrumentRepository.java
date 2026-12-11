package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface InstrumentRepository extends JpaRepository<Instrument, Long>, JpaSpecificationExecutor<Instrument> {

    boolean existsBySn(String sn);

    boolean existsByDauId(Long dauId);

    java.util.List<Instrument> findByDauId(Long dauId);
}
