package io.github.xiaowuiot.env.core.common;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdGeneratorTest {

    @Test
    void idsAreUniqueAndIncreasing() {
        IdGenerator gen = new IdGenerator(3);
        long prev = 0;
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            long id = gen.nextId();
            assertThat(id).isGreaterThan(prev);
            assertThat(seen.add(id)).isTrue();
            prev = id;
        }
    }

    @Test
    void uniqueUnderConcurrency() throws Exception {
        IdGenerator gen = new IdGenerator(1);
        Set<Long> seen = ConcurrentHashMap.newKeySet();
        try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
            IntStream.range(0, 50).forEach(t -> exec.submit(() -> {
                for (int i = 0; i < 2000; i++) {
                    seen.add(gen.nextId());
                }
            }));
        }
        assertThat(seen).hasSize(100_000);
    }

    @Test
    void survivesClockGoingBackwards() {
        AtomicLong now = new AtomicLong(Instant.parse("2026-06-01T00:00:00Z").toEpochMilli());
        Clock clock = new Clock() {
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
                return Instant.ofEpochMilli(now.get());
            }

            @Override
            public long millis() {
                return now.get();
            }
        };
        IdGenerator gen = new IdGenerator(0, clock);
        long a = gen.nextId();
        now.addAndGet(-5000);
        long b = gen.nextId();
        assertThat(b).isGreaterThan(a);
        assertThat(IdGenerator.timeOf(a)).isEqualTo(Instant.parse("2026-06-01T00:00:00Z"));
    }

    @Test
    void rejectsInvalidNode() {
        assertThatThrownBy(() -> new IdGenerator(1024)).isInstanceOf(IllegalArgumentException.class);
    }
}
