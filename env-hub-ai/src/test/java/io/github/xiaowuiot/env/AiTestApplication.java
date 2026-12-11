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
 * AI 模块的测试入口：平台和 AI 的组件一起装配（真实入口在 env-hub-server）。提供可拨动的时钟和假的链路状态。
 */
@SpringBootApplication
public class AiTestApplication {

    @Bean
    MutableClock clock() {
        return new MutableClock(Instant.now());
    }

    @Bean
    FakeLinks fakeLinks() {
        return new FakeLinks();
    }

    /** 测试往里放链路（转发链路状态由互联模块提供，AI 模块的测试里没有互联模块）。 */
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

    /** 测试里可以拨动的时钟。 */
    public static final class MutableClock extends Clock {
        private volatile Instant now;

        public MutableClock(Instant now) {
            this.now = now;
        }

        public void set(Instant next) {
            now = next;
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
