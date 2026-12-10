package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FactorRepository extends JpaRepository<Factor, Long>, JpaSpecificationExecutor<Factor> {

    Optional<Factor> findByStdVersionAndCode(String stdVersion, String code);

    List<Factor> findByStdVersion(String stdVersion);

    List<Factor> findByCodeIn(Collection<String> codes);
}
