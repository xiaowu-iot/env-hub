package io.github.xiaowuiot.env.access.registry;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.store.AsyncWriter;
import io.github.xiaowuiot.env.core.crypto.MasterKeyCipher;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.FastThreadLocalThread;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Netty IO 线程上不查库：档案没命中时 IO 线程立即返回、后台加载（同一 MN 只查一次），慢库不卡 IO 线程；
 * 挂起报文的处理器在加载完之后按原顺序放行。
 */
class IoThreadLookupTest {

    static final String MN = "888888800000000000000001";

    @TempDir
    Path dir;

    /** 慢库：每次查询睡 300 毫秒，记下在哪个线程上查的。 */
    private static final class SlowDb extends JdbcTemplate {
        final List<String> threads = new CopyOnWriteArrayList<>();
        final AtomicInteger profileQueries = new AtomicInteger();

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            threads.add(Thread.currentThread().getName());
            profileQueries.incrementAndGet();
            sleep(300);
            return (List<T>) List.of(new DeviceProfile(1L, MN, null, EncryptMode.NONE, null, null, 1L, null, false,
                    DauStatus.ACTIVE, null, Instant.now()));
        }

        @Override
        public <T> List<T> queryForList(String sql, Class<T> elementType) {
            threads.add(Thread.currentThread().getName());
            return List.of();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void ioThreadNeverWaitsForTheDatabase() throws Exception {
        SlowDb db = new SlowDb();
        try (AsyncWriter writer = new AsyncWriter("test-db");
             JdbcDeviceStore store = new JdbcDeviceStore(db, new SecretFields(new MasterKeyCipher(dir.resolve("m.key"))),
                     Clock.systemUTC(), writer)) {
            // 8 个"IO 线程"同时查同一台没进缓存的：都立即返回空、不等库，只查一次库
            int n = 8;
            CountDownLatch done = new CountDownLatch(n);
            List<Long> elapsed = new CopyOnWriteArrayList<>();
            List<Boolean> found = new CopyOnWriteArrayList<>();
            for (int i = 0; i < n; i++) {
                new FastThreadLocalThread(() -> {
                    long t = System.nanoTime();
                    found.add(store.find(MN).isPresent());
                    found.add(store.known(MN));
                    elapsed.add((System.nanoTime() - t) / 1_000_000);
                    done.countDown();
                }, "fake-io-" + i).start();
            }
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(found).containsOnly(false);
            assertThat(elapsed).allSatisfy(ms -> assertThat(ms).isLessThan(200));
            await().atMost(Duration.ofSeconds(5)).until(() -> store.known(MN));
            assertThat(db.profileQueries).hasValue(1);

            // 加载完以后 IO 线程上直接读内存
            AtomicReference<Optional<DeviceProfile>> onIo = new AtomicReference<>();
            Thread io = new FastThreadLocalThread(() -> onIo.set(store.find(MN)), "fake-io-x");
            io.start();
            io.join();
            assertThat(onIo.get()).isPresent();
            // 查库都在加载线程上，没有一次在 IO 线程上
            assertThat(db.threads).isNotEmpty().noneMatch(t -> t.startsWith("fake-io"));
        }
    }

    @Test
    void gateHoldsFramesUntilLoadedAndKeepsOrder() {
        CompletableFuture<Void> load = new CompletableFuture<>();
        AtomicInteger loads = new AtomicInteger();
        boolean[] ready = {false};
        ProfileGate gate = new ProfileGate(mn -> ready[0], mn -> {
            loads.incrementAndGet();
            return load;
        });
        List<String> passed = new ArrayList<>();
        EmbeddedChannel ch = new EmbeddedChannel();
        ch.pipeline().addLast(ProfileGate.FRAME_DECODER, new ChannelInboundHandlerAdapter());
        ch.pipeline().addLast("sink", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                ByteBuf b = (ByteBuf) msg;
                passed.add(b.toString(StandardCharsets.US_ASCII));
                b.release();
            }
        });
        gate.install(ch);

        ch.writeInbound(frame("1"), frame("2"), frame("3"));
        // 没进缓存：都挂着，只触发一次加载
        assertThat(passed).isEmpty();
        assertThat(loads).hasValue(1);

        ready[0] = true;
        load.complete(null);
        ch.runPendingTasks();
        assertThat(passed).hasSize(3);
        assertThat(passed.get(0)).contains("QN=1");
        assertThat(passed.get(1)).contains("QN=2");
        assertThat(passed.get(2)).contains("QN=3");
        // 已经在缓存里的直接放行
        ch.writeInbound(frame("4"));
        assertThat(passed).hasSize(4);
        assertThat(ProfileGate.mnOf(frame("5"))).isEqualTo(MN);
        ch.finishAndReleaseAll();
    }

    /** 随机 MN 刷进来：所有连接合计每秒只触发有限次查库，超过的直接放过去；不合法的 MN 不查库 */
    @Test
    void gateHasGlobalLoadLimitAndSkipsInvalidMns() {
        AtomicInteger loads = new AtomicInteger();
        ProfileGate gate = new ProfileGate(mn -> false, mn -> {
            loads.incrementAndGet();
            return new CompletableFuture<>();
        }, 5);
        List<EmbeddedChannel> channels = new ArrayList<>();
        AtomicInteger passed = new AtomicInteger();
        for (int i = 0; i < 50; i++) {
            EmbeddedChannel ch = new EmbeddedChannel();
            ch.pipeline().addLast(ProfileGate.FRAME_DECODER, new ChannelInboundHandlerAdapter());
            ch.pipeline().addLast("sink", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    passed.incrementAndGet();
                    ((ByteBuf) msg).release();
                }
            });
            gate.install(ch);
            ch.writeInbound(Unpooled.copiedBuffer("##0100QN=1;ST=32;CN=2011;PW=1;MN=R" + i + ";Flag=5;CP=&&&&0000",
                    StandardCharsets.US_ASCII));
            channels.add(ch);
        }
        // 一秒的窗口可能刚好跨过去一次
        assertThat(loads.get()).isBetween(5, 10);
        assertThat(passed.get()).isEqualTo(50 - loads.get());
        assertThat(gate.throttled()).isEqualTo(50 - loads.get());
        int before = loads.get();
        EmbeddedChannel bad = new EmbeddedChannel();
        bad.pipeline().addLast(ProfileGate.FRAME_DECODER, new ChannelInboundHandlerAdapter());
        gate.install(bad);
        bad.writeInbound(Unpooled.copiedBuffer("##0100QN=1;ST=32;CN=2011;PW=1;MN=AAAAAAAAAAAAAAAAAAAAAAAAAAAAA;Flag=5;CP=&&&&0000",
                StandardCharsets.US_ASCII));
        assertThat(loads.get()).isEqualTo(before);
        channels.forEach(EmbeddedChannel::finishAndReleaseAll);
        bad.finishAndReleaseAll();
    }

    private static ByteBuf frame(String qn) {
        return Unpooled.copiedBuffer("##0100QN=" + qn + ";ST=32;CN=2011;PW=123456;MN=" + MN + ";Flag=5;CP=&&&&0000",
                StandardCharsets.US_ASCII);
    }
}
