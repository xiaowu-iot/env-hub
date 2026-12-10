package io.github.xiaowuiot.env.platform.user;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RoleRepository extends JpaRepository<Role, Long> {

    boolean existsByCode(String code);

    List<Role> findAllByOrderByIdAsc();
}
