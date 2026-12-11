package io.github.xiaowuiot.env.platform.ops;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class OpsSamplerTest {

    /** 可以手动往前拨的时钟 */
    private static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-05T02:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void convertsCountersToRatesAndReadsGauges() {
        var registry = new SimpleMeterRegistry();
        var clock = new TestClock();
        Counter up = Counter.builder("eh.access.messages").tags("protocol", "JT808", "direction", "up").register(registry);
        Counter bytesIn = Counter.builder("eh.access.bytes").tags("server", "jt808", "direction", "in").register(registry);
        AtomicInteger sessions = new AtomicInteger(30);
        Gauge.builder("eh.access.sessions", sessions, AtomicInteger::get).tag("protocol", "JT808").register(registry);
        var sampler = new OpsSampler(registry, clock);

        sampler.sample(); // 第一次只记基准，不出点
        assertThat(sampler.recent(Duration.ofHours(1), 100)).isEmpty();

        up.increment(200);
        bytesIn.increment(10_000);
        clock.now = clock.now.plusSeconds(10);
        sampler.sample();

        var points = sampler.recent(Duration.ofHours(1), 100);
        assertThat(points).hasSize(1);
        var p = points.getFirst();
        assertThat(p.messagesIn()).isEqualTo(20.0);
        assertThat(p.bytesIn()).isEqualTo(1000.0);
        assertThat(p.sessions()).isEqualTo(30);
        assertThat(p.heapUsed()).isPositive();
    }

    @Test
    void counterResetCountsAsZero() {
        assertThat(OpsSampler.rate(500, 100, 10)).isZero();
        assertThat(OpsSampler.rate(100, 150, 10)).isEqualTo(5.0);
    }

    @Test
    void keepsWindowAndDownsamplesKeepingLatestPoint() {
        var clock = new TestClock();
        var sampler = new OpsSampler(new SimpleMeterRegistry(), clock);
        Instant start = clock.now;
        for (int i = 0; i < 1000; i++) {
            clock.now = start.plusSeconds(10L * i);
            sampler.add(new OpsSampler.Sample(clock.now, 0, 0, 0, 0, 0, i, 0, 0, 0, 0, 0, 0, 0));
        }
        var lastHour = sampler.recent(Duration.ofHours(1), 1000);
        assertThat(lastHour).hasSize(361).first().satisfies(s -> assertThat(s.connections()).isEqualTo(639));
        var thin = sampler.recent(Duration.ofHours(3), 100);
        assertThat(thin).hasSize(100);
        assertThat(thin.getLast().connections()).isEqualTo(999);
        assertThat(thin).isSortedAccordingTo(java.util.Comparator.comparing(OpsSampler.Sample::t));
    }

    @Test
    void ringBufferOverwritesOldest() {
        var clock = new TestClock();
        var sampler = new OpsSampler(new SimpleMeterRegistry(), clock);
        Instant start = clock.now;
        for (int i = 0; i < OpsSampler.CAPACITY + 50; i++) {
            clock.now = start.plusSeconds(10L * i);
            sampler.add(new OpsSampler.Sample(clock.now, 0, 0, 0, 0, 0, i, 0, 0, 0, 0, 0, 0, 0));
        }
        var all = sampler.recent(Duration.ofDays(2), Integer.MAX_VALUE);
        assertThat(all).hasSize(OpsSampler.CAPACITY);
        assertThat(all.getFirst().connections()).isEqualTo(50);
    }

    /** 接入层的新密钥、新密码持续写不进库：满 5 分钟告警一次，之后每 30 分钟再提醒，写进去后复位。 */
    @Test
    void warnsWhenAccessWritesStayPending() {
        var registry = new SimpleMeterRegistry();
        AtomicInteger keys = new AtomicInteger();
        AtomicInteger passwords = new AtomicInteger();
        Gauge.builder("eh.access.pending.writes", keys, AtomicInteger::get).tag("kind", "key").register(registry);
        Gauge.builder("eh.access.pending.writes", passwords, AtomicInteger::get).tag("kind", "password")
                .register(registry);
        var sampler = new OpsSampler(registry, new TestClock());
        Instant t = Instant.parse("2026-12-11T00:00:00Z");

        assertThat(sampler.checkPendingWrites(t)).isFalse();
        keys.set(1);
        assertThat(sampler.checkPendingWrites(t)).isFalse();
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(4)))).isFalse();
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(5)))).isTrue();
        passwords.set(2);
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(10)))).isFalse();
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(35)))).isTrue();
        // 写进去了：复位，下次重新计时
        keys.set(0);
        passwords.set(0);
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(36)))).isFalse();
        passwords.set(1);
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(37)))).isFalse();
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(40)))).isFalse();
        assertThat(sampler.checkPendingWrites(t.plus(Duration.ofMinutes(42)))).isTrue();
    }
}
