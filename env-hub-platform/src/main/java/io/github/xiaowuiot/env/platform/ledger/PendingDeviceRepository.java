package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PendingDeviceRepository extends JpaRepository<PendingDevice, Long> {

    List<PendingDevice> findTop1000ByKindAndStatusOrderByLastSeenDesc(String kind, String status);
}
