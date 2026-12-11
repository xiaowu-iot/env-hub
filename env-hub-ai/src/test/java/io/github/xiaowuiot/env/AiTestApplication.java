package io.github.xiaowuiot.env;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.ops.LinkStatusProvider;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * AI 模块的测试入口：平台和 AI 的组件一起装配（真实入口在 env-hub-server）。接入层用假的：
 * 命令网关只记下发、会话表按测试放进去的 MN 判断在线、报文监视返回测试放进去的报文、链路状态由测试设置。
 * 时钟默认跟真实时间走，测试需要时可以定住或拨动。
 */
@SpringBootApplication
public class AiTestApplication {

    @Bean
    MutableClock clock() {
        return new MutableClock();
    }

    @Bean
    FakeGateway fakeGateway() {
        return new FakeGateway();
    }

    @Bean
    FakeSessions fakeSessions() {
        return new FakeSessions();
    }

    @Bean
    FakeFrames fakeFrames() {
        return new FakeFrames();
    }

    @Bean
    FakeLinks fakeLinks() {
        return new FakeLinks();
    }

    /** 记下每次下发，不连设备。 */
    public static final class FakeGateway implements CommandGateway {

        public record Sent(long id, String mn, String cn, Map<String, String> params, Origin origin) {
        }

        public final List<Sent> sent = new CopyOnWriteArrayList<>();

        @Override
        public Submitted submit(String mn, String cn, Map<String, String> params, Duration timeout, Origin origin) {
            Sent s = new Sent(Ids.next(), mn, cn, params, origin);
            sent.add(s);
            return new Submitted(s.id(), new CompletableFuture<>());
        }

        @Override
        public Submitted rotateKey(String mn, Origin origin) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ActivationCandidate> pendingActivations() {
            return List.of();
        }

        @Override
        public Submitted activate(ActivationOrder order, Origin origin) {
            throw new UnsupportedOperationException();
        }
    }

    /** 测试放进 online 的 MN 视为在线。 */
    public static final class FakeSessions implements SessionRegistry {

        public final Set<String> online = ConcurrentHashMap.newKeySet();

        @Override
        public List<DeviceSession> find(String mn) {
            return online.contains(mn) ? List.of(new DeviceSession("c-" + mn, mn, "2017", false, "0", "127.0.0.1:50000",
                    Instant.now(), Instant.now())) : List.of();
        }

        @Override
        public Collection<DeviceSession> all() {
            return online.stream().flatMap(mn -> find(mn).stream()).toList();
        }

        @Override
        public int count() {
            return online.size();
        }

        @Override
        public boolean disconnect(String mn, String reason) {
            return online.remove(mn);
        }
    }

    /** 每台数采仪的最近报文由测试放进去。 */
    public static final class FakeFrames implements FrameMonitor {

        public final Map<String, List<Frame>> frames = new ConcurrentHashMap<>();

        @Override
        public List<Frame> recent(String mn, int limit) {
            return frames.getOrDefault(mn, List.of()).stream().limit(limit).toList();
        }
    }

    /** 测试设置的链路状态。 */
    public static final class FakeLinks implements LinkStatusProvider {

        public final List<LinkStatus> links = new CopyOnWriteArrayList<>();

        public void set(List<LinkStatus> next) {
            links.clear();
            links.addAll(next);
        }

        @Override
        public List<LinkStatus> links() {
            return List.copyOf(links);
        }
    }

    /** 测试里可以定住、拨动的时钟；没定住时跟真实时间走。 */
    public static final class MutableClock extends Clock {
        private volatile Instant now;

        public void set(Instant next) {
            now = next;
        }

        public void advance(Duration d) {
            now = instant().plus(d);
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
            Instant n = now;
            return n == null ? Instant.now() : n;
        }
    }
}
