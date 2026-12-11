package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.user.Role;
import io.github.xiaowuiot.env.platform.user.User;
import io.github.xiaowuiot.env.platform.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.HashSet;
import java.util.Set;

/**
 * 首次启动（用户表为空）时建超级管理员 admin。
 * <p>
 * 没配置初始密码就随机生成，写到 {@code {eh.data-dir}/initial-admin-password.txt}（日志里只打文件位置，不打密码，
 * 避免密码留在日志收集系统里）。管理员第一次修改自己的密码后，这个文件自动删除。
 */
@Slf4j
@Component
@Order(0)
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AdminBootstrap implements ApplicationRunner {

    static final String ADMIN = "admin";
    static final String PASSWORD_FILE = "initial-admin-password.txt";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final PlatformProperties props;
    private final HubProperties hub;
    private final Clock clock;

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        if (users.count() > 0) {
            return;
        }
        String configured = props.getSecurity().getBootstrapAdminPassword();
        boolean generated = configured == null || configured.isBlank();
        if (!generated) {
            // 配置的初始密码同样要过密码规则：太弱的不让用，超过 72 字节的 BCrypt 处理不了
            try {
                PasswordPolicy.check(configured);
            } catch (BizException e) {
                throw new IllegalStateException("eh.platform.security.bootstrap-admin-password 不符合密码规则："
                        + e.getMessage(), e);
            }
        }
        String password = generated ? PasswordPolicy.random(16) : configured;
        User admin = new User();
        admin.setUsername(ADMIN);
        admin.setDisplayName("超级管理员");
        admin.setPasswordHash(passwordEncoder.encode(password));
        admin.setPasswordChangedAt(clock.instant());
        admin.setOrgId(props.getSecurity().getDefaultOrgId());
        admin.setSuperAdmin(true);
        admin.setRoleIds(new HashSet<>(Set.of(Role.ADMIN_ID)));
        users.save(admin);
        if (generated) {
            Path file = passwordFile(hub);
            writePassword(file, password);
            log.warn("""

                    ================================================================
                      已创建超级管理员 {}，初始密码在文件：{}
                      请登录后立即修改密码，修改后这个文件会自动删除。
                    ================================================================""", ADMIN, file.toAbsolutePath());
        } else {
            log.info("已创建超级管理员 {}（密码来自 eh.platform.security.bootstrap-admin-password）", ADMIN);
        }
    }

    /** 初始密码文件的位置。 */
    public static Path passwordFile(HubProperties hub) {
        return hub.getDataDir().resolve(PASSWORD_FILE);
    }

    private static void writePassword(Path file, String password) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, "username: " + ADMIN + System.lineSeparator() + "password: " + password
                + System.lineSeparator(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows 没有 POSIX 权限
        }
    }
}
