package io.github.xiaowuiot.env.platform.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DeviceStateRepository extends JpaRepository<DeviceState, Long> {
}
