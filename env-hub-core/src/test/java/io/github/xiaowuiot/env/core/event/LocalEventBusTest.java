package io.github.xiaowuiot.env.core.event;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalEventBusTest {

    private final LocalEventBus bus = new LocalEventBus();

    @AfterEach
    void tearDown() {
        bus.close();
    }

    @Test
    void deliversOnlySubscribedTypes() throws Exception {
        List<HubEvent> got = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        bus.subscribe(EventBus.Spec.of("loc", EventType.DATA_RTD), e -> {
            got.add(e);
            latch.countDown();
        });

        bus.publish(offline("T1"));
        bus.publish(rtd("T1", 1));

        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(got).singleElement().isInstanceOf(HubEvent.RtdReported.class);
        assertThat(bus.hasSubscribers(EventType.DATA_RTD)).isTrue();
        assertThat(bus.hasSubscribers(EventType.RAW_FRAME)).isFalse();
    }

    @Test
    void keepsPerDeviceOrderAcrossPartitions() throws Exception {
        int terminals = 8;
        int perTerminal = 500;
        Map<String, List<Integer>> seen = new ConcurrentHashMap<>();
        CountDownLatch latch = new CountDownLatch(terminals * perTerminal);
        bus.subscribe(EventBus.Spec.of("order", EventType.DATA_RTD).partitions(4), e -> {
            var l = (HubEvent.RtdReported) e;
            seen.computeIfAbsent(l.device().mn(), k -> new CopyOnWriteArrayList<>())
                    .add(Integer.parseInt(l.values().get("a01001").get("Rtd")));
            latch.countDown();
        });

        for (int i = 0; i < perTerminal; i++) {
            for (int t = 0; t < terminals; t++) {
                bus.publish(rtd("T" + t, i));
            }
        }

        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        seen.values().forEach(seq -> assertThat(seq).isSorted().hasSize(perTerminal));
    }

    @Test
    void dropsWhenQueueIsFullInsteadOfBlockingPublisher() throws Exception {
        CountDownLatch block = new CountDownLatch(1);
        AtomicInteger handled = new AtomicInteger();
        var sub = bus.subscribe(EventBus.Spec.of("slow", EventType.DATA_RTD).capacity(10), e -> {
            block.await();
            handled.incrementAndGet();
        });

        long start = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            bus.publish(rtd("T1", i));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        assertThat(sub.stats().dropped()).isGreaterThan(900);

        block.countDown();
        sub.close(Duration.ofSeconds(2));
        assertThat(handled.get()).isLessThanOrEqualTo(11);
    }

    @Test
    void batchesEvents() throws Exception {
        List<Integer> sizes = new CopyOnWriteArrayList<>();
        AtomicInteger total = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        bus.subscribeBatch(EventBus.Spec.of("batch", EventType.DATA_RTD).maxBatch(100), events -> {
            gate.await();
            sizes.add(events.size());
            total.addAndGet(events.size());
        });

        for (int i = 0; i < 301; i++) {
            bus.publish(rtd("T1", i));
        }
        gate.countDown();

        long deadline = System.currentTimeMillis() + 3000;
        while (total.get() < 301 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertThat(total.get()).isEqualTo(301);
        assertThat(sizes).allMatch(s -> s <= 100);
        assertThat(sizes.size()).isLessThan(301);
    }

    @Test
    void handlerFailureDoesNotStopSubscriber() throws Exception {
        CountDownLatch latch = new CountDownLatch(2);
        var sub = bus.subscribe(EventBus.Spec.of("flaky", EventType.DATA_RTD), e -> {
            latch.countDown();
            throw new IllegalStateException("boom");
        });
        bus.publish(rtd("T1", 1));
        bus.publish(rtd("T1", 2));
        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(50);
        assertThat(sub.stats().failed()).isEqualTo(2);
    }

    @Test
    void rejectsDuplicateSubscriberName() {
        bus.subscribe(EventBus.Spec.of("dup"), e -> {
        });
        assertThatThrownBy(() -> bus.subscribe(EventBus.Spec.of("dup"), e -> {
        })).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void closedSubscriberStopsReceiving() throws Exception {
        AtomicInteger count = new AtomicInteger();
        var sub = bus.subscribe(EventBus.Spec.of("closing", EventType.DATA_RTD), e -> count.incrementAndGet());
        sub.close(Duration.ofSeconds(1));
        bus.publish(rtd("T1", 1));
        Thread.sleep(50);
        assertThat(count.get()).isZero();
        assertThat(bus.hasSubscribers(EventType.DATA_RTD)).isFalse();
    }

    private static HubEvent rtd(String mn, int seq) {
        return new HubEvent.RtdReported(DeviceRef.unregistered(mn), "2017", Instant.now(), false,
                Map.of("a01001", Map.of("Rtd", Integer.toString(seq))), Instant.now());
    }

    private static HubEvent offline(String mn) {
        return new HubEvent.SessionOffline(DeviceRef.unregistered(mn), "c1", "test", Instant.now());
    }
}
