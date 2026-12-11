package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.HubProperties;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.lang.reflect.Proxy;
import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 密码规则：BCrypt 只能处理 72 字节，多字节字符的密码按字节数检查并给出明确提示；配置的初始管理员密码也要过规则。
 */
class PasswordPolicyTest {

    @Test
    void multiByteLongPasswordGetsAClearMessage() {
        // 24 个汉字 + a1：26 个字符，74 字节
        String chinese = "密".repeat(24) + "a1";
        assertThatThrownBy(() -> PasswordPolicy.check(chinese)).isInstanceOf(BizException.class)
                .hasMessageContaining("72");
        assertThatCode(() -> PasswordPolicy.check("密".repeat(23) + "a1")).doesNotThrowAnyException();
        // 能过规则的密码 BCrypt 都能处理
        new BCryptPasswordEncoder(4).encode("密".repeat(23) + "a1");
        assertThatCode(() -> PasswordPolicy.check("a1".repeat(32))).doesNotThrowAnyException();
    }

    @Test
    void configuredBootstrapPasswordMustFollowThePolicy() {
        UserRepository empty = (UserRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{UserRepository.class}, (p, m, a) -> {
                    if (m.getName().equals("count")) {
                        return 0L;
                    }
                    throw new UnsupportedOperationException(m.getName());
                });
        for (String weak : new String[]{"123", "abcdefgh", "密".repeat(30) + "a1"}) {
            PlatformProperties props = new PlatformProperties();
            props.getSecurity().setBootstrapAdminPassword(weak);
            AdminBootstrap bootstrap = new AdminBootstrap(empty, new BCryptPasswordEncoder(4), props,
                    new HubProperties(), Clock.systemUTC());
            assertThatThrownBy(() -> bootstrap.run(null)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("bootstrap-admin-password");
        }
    }
}
