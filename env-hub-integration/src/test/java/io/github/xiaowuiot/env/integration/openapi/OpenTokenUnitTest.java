package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.security.IpWhitelist;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenTokenUnitTest {

    @Test
    void openTokenIdentityDoesNotShareUserIds() {
        OpenClient c = new OpenClient(1234L, "第三方", 5L, OpenScope.COMMAND, null, IpWhitelist.ANY, 60, true);
        var p = c.principal();
        assertThat(p.userId()).isEqualTo(-1234L);
        assertThat(p.username()).isEqualTo("openapi:第三方");
        assertThat(OpenClient.isOpenApi(p)).isTrue();
        assertThat(p.superAdmin()).isFalse();
        assertThat(new OpenClient(9L, "全部", null, OpenScope.READ_ONLY, null, IpWhitelist.ANY, 60, true).principal()
                .superAdmin()).isTrue();
    }

    @Test
    void ipWhitelistWithCidrAndIpv6() {
        IpWhitelist w = IpWhitelist.parse("10.1.0.0/16, 192.168.1.5\n2001:db8::/32");
        assertThat(w.allows("10.1.200.3")).isTrue();
        assertThat(w.allows("10.2.0.1")).isFalse();
        assertThat(w.allows("192.168.1.5")).isTrue();
        assertThat(w.allows("192.168.1.6")).isFalse();
        assertThat(w.allows("2001:db8:1::9")).isTrue();
        assertThat(w.allows("2001:db9::1")).isFalse();
        assertThat(w.allows("::ffff:10.1.0.9")).isTrue();
        assertThat(w.allows("example.com")).isFalse();
        assertThat(IpWhitelist.ANY.allows("1.2.3.4")).isTrue();
        assertThatThrownBy(() -> IpWhitelist.parse("10.0.0.0/33")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> IpWhitelist.parse("intranet.local")).isInstanceOf(BizException.class);
    }

    @Test
    void tokenBucketAllowsBurstThenRefills() {
        RateLimiter limiter = new RateLimiter(60, 0);
        int allowed = 0;
        for (int i = 0; i < 100; i++) {
            if (limiter.tryAcquire(0)) {
                allowed++;
            }
        }
        assertThat(allowed).isEqualTo(60);
        assertThat(limiter.tryAcquire(500)).isFalse();
        // 每秒补一个
        assertThat(limiter.tryAcquire(1000)).isTrue();
        assertThat(limiter.tryAcquire(1001)).isFalse();
    }
}
