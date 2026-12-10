package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DauKeyRepository extends JpaRepository<DauKey, Long> {

    List<DauKey> findByDauId(Long dauId);

    Optional<DauKey> findByDauIdAndKind(Long dauId, String kind);

    List<DauKey> findByDauIdInAndKind(Collection<Long> dauIds, String kind);

    void deleteByDauId(Long dauId);
}
