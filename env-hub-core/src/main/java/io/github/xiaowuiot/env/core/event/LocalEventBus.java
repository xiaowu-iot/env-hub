package io.github.xiaowuiot.env.core.event;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 进程内事件总线。
 * <p>
 * 发布路径只做一次数组查找（按事件类型预先建好的订阅者索引）和若干次 {@code offer}，不加锁、不分配大对象；
 * 每个分区一个虚拟线程消费。订阅变化（很少发生）时整体替换索引，读路径无锁。
 */
@Slf4j
public final class LocalEventBus implements EventBus, AutoCloseable {

    private static final Subscriber[] NONE = new Subscriber[0];

    private final MeterRegistry meters;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile List<Subscriber> subscribers = List.of();
    private volatile Map<EventType, Subscriber[]> index = buildIndex(List.of());

    public LocalEventBus() {
        this(null);
    }

    public LocalEventBus(MeterRegistry meters) {
        this.meters = meters;
    }

    @Override
    public void publish(HubEvent event) {
        Subscriber[] targets = index.get(event.type());
        for (Subscriber s : targets) {
            s.offer(event);
        }
    }

    @Override
    public Subscription subscribe(Spec spec, Handler handler) {
        return register(new Subscriber(spec, batch -> {
            for (HubEvent e : batch) {
                handler.onEvent(e);
            }
        }, spec.maxBatch() > 1 ? spec.maxBatch() : 1));
    }

    @Override
    public Subscription subscribeBatch(Spec spec, BatchHandler handler) {
        return register(new Subscriber(spec, handler, spec.maxBatch()));
    }

    @Override
    public boolean hasSubscribers(EventType type) {
        return index.get(type).length > 0;
    }

    @Override
    public List<Stats> stats() {
        return subscribers.stream().map(Subscriber::stats).toList();
    }

    @Override
    public void close() {
        for (Subscriber s : subscribers) {
            s.close(Duration.ofSeconds(5));
        }
    }

    private Subscription register(Subscriber s) {
        lock.lock();
        try {
            if (subscribers.stream().anyMatch(x -> x.spec.name().equals(s.spec.name()))) {
                throw new IllegalStateException("订阅者重名：" + s.spec.name());
            }
            List<Subscriber> next = new ArrayList<>(subscribers);
            next.add(s);
            subscribers = List.copyOf(next);
            index = buildIndex(subscribers);
        } finally {
            lock.unlock();
        }
        s.start();
        log.info("事件订阅：{}，类型 {}，分区 {}，容量 {}", s.spec.name(),
                s.spec.types().isEmpty() ? "全部" : s.spec.types(), s.spec.partitions(), s.spec.capacity());
        return s;
    }

    private void unregister(Subscriber s) {
        lock.lock();
        try {
            List<Subscriber> next = new ArrayList<>(subscribers);
            next.remove(s);
            subscribers = List.copyOf(next);
            index = buildIndex(subscribers);
        } finally {
            lock.unlock();
        }
    }

    private static Map<EventType, Subscriber[]> buildIndex(List<Subscriber> subs) {
        Map<EventType, Subscriber[]> map = new EnumMap<>(EventType.class);
        for (EventType t : EventType.values()) {
            Subscriber[] arr = subs.stream().filter(s -> s.spec.accepts(t)).toArray(Subscriber[]::new);
            map.put(t, arr.length == 0 ? NONE : arr);
        }
        return map;
    }

    /** 一个订阅者：N 个分区，每个分区一个有界队列和一个虚拟线程。 */
    private final class Subscriber implements Subscription {

        private final Spec spec;
        private final BatchHandler handler;
        private final int batchSize;
        private final Partition[] partitions;
        private final AtomicLong delivered = new AtomicLong();
        private final AtomicLong dropped = new AtomicLong();
        private final AtomicLong failed = new AtomicLong();
        private final Counter droppedCounter;
        private volatile boolean running = true;

        Subscriber(Spec spec, BatchHandler handler, int batchSize) {
            this.spec = spec;
            this.handler = handler;
            this.batchSize = batchSize;
            this.partitions = new Partition[spec.partitions()];
            for (int i = 0; i < partitions.length; i++) {
                partitions[i] = new Partition(i);
            }
            if (meters != null) {
                this.droppedCounter = Counter.builder("eh.bus.dropped").tag("subscriber", spec.name()).register(meters);
                Gauge.builder("eh.bus.queued", this, x -> x.queued()).tag("subscriber", spec.name()).register(meters);
                Gauge.builder("eh.bus.delivered", delivered, AtomicLong::get).tag("subscriber", spec.name()).register(meters);
            } else {
                this.droppedCounter = null;
            }
        }

        void start() {
            for (Partition p : partitions) {
                p.thread = Thread.ofVirtual().name("eh-bus-" + spec.name() + "-" + p.no).start(p::run);
            }
        }

        void offer(HubEvent event) {
            if (!running) {
                return;
            }
            Partition p = partitions.length == 1 ? partitions[0]
                    : partitions[Math.floorMod(event.device().mn().hashCode(), partitions.length)];
            if (p.queue.offer(event)) {
                return;
            }
            if (spec.overflow() == Overflow.DROP_OLDEST) {
                p.queue.poll();
                p.queue.offer(event);
            }
            if (dropped.incrementAndGet() % 1000 == 1) {
                log.warn("订阅者 {} 处理不过来，已丢弃 {} 条事件", spec.name(), dropped.get());
            }
            if (droppedCounter != null) {
                droppedCounter.increment();
            }
        }

        int queued() {
            return Arrays.stream(partitions).mapToInt(p -> p.queue.size()).sum();
        }

        @Override
        public String name() {
            return spec.name();
        }

        @Override
        public Stats stats() {
            return new Stats(spec.name(), delivered.get(), dropped.get(), failed.get(), queued());
        }

        @Override
        public void close(Duration drainTimeout) {
            if (!running) {
                return;
            }
            running = false;
            unregister(this);
            long deadline = System.nanoTime() + drainTimeout.toNanos();
            for (Partition p : partitions) {
                long left = deadline - System.nanoTime();
                try {
                    if (left <= 0 || !p.thread.join(Duration.ofNanos(left))) {
                        p.thread.interrupt();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    p.thread.interrupt();
                }
            }
        }

        private final class Partition {
            final int no;
            final ArrayBlockingQueue<HubEvent> queue = new ArrayBlockingQueue<>(spec.capacity());
            Thread thread;

            Partition(int no) {
                this.no = no;
            }

            void run() {
                List<HubEvent> batch = new ArrayList<>(batchSize);
                while (running || !queue.isEmpty()) {
                    try {
                        HubEvent first = queue.poll(200, TimeUnit.MILLISECONDS);
                        if (first == null) {
                            continue;
                        }
                        batch.add(first);
                        if (batchSize > 1) {
                            queue.drainTo(batch, batchSize - 1);
                        }
                        dispatch(batch);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    } finally {
                        batch.clear();
                    }
                }
            }

            private void dispatch(List<HubEvent> batch) {
                try {
                    handler.onEvents(batch.size() == 1 ? List.of(batch.getFirst()) : List.copyOf(batch));
                    delivered.addAndGet(batch.size());
                } catch (Exception e) {
                    if (failed.incrementAndGet() % 100 == 1) {
                        log.error("订阅者 {} 处理事件失败（累计 {} 次）", spec.name(), failed.get(), e);
                    }
                }
            }
        }
    }
}
