package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 测试用应用入口（真实入口在 env-hub-server）。提供可拨动的时钟。
 */
@SpringBootApplication
public class TestApplication {

    @Bean
    MutableClock clock() {
        return new MutableClock(Instant.now());
    }

    /** 测试里可以随时改的链路状态（转发中断报警读所有 LinkStatusProvider）。 */
    @Bean
    FakeLinks fakeLinks() {
        return new FakeLinks();
    }

    /** 假的链路状态提供者：测试往里放链路。 */
    public static final class FakeLinks implements LinkStatusProvider {
        private final List<LinkStatus> links = new CopyOnWriteArrayList<>();

        public void set(List<LinkStatus> next) {
            links.clear();
            links.addAll(next);
        }

        @Override
        public List<LinkStatus> links() {
            return List.copyOf(links);
        }
    }

    /** 测试里可以往前拨的时钟。 */
    public static final class MutableClock extends Clock {
        private volatile Instant now;

        public MutableClock(Instant now) {
            this.now = now;
        }

        public void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
