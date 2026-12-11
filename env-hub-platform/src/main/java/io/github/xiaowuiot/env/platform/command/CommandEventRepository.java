package io.github.xiaowuiot.env.platform.command;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CommandEventRepository extends JpaRepository<CommandEvent, Long> {

    List<CommandEvent> findTop500ByCommandIdOrderByAtAscIdAsc(Long commandId);
}
