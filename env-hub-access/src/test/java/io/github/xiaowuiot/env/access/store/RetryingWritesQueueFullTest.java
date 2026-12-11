package io.github.xiaowuiot.env.access.store;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * 写库队列满时，新密钥、新密码这类「一定要写」的活不能被丢掉：普通写入占满时用留给它的余量，
 * 连余量都满了就过一会再排，直到写进去
 */
class RetryingWritesQueueFullTest {

    @Test
    void criticalWriteGetsInWhenOrdinaryQueueIsFull() throws Exception {
        AsyncWriter w = new AsyncWriter("test-db", 100);
        CountDownLatch block = new CountDownLatch(1);
        w.submit("卡住", () -> hold(block));
        for (int i = 0; i < 200; i++) {
            w.submit("普通", () -> {
            });
        }
        // 普通写入排不进了：返回失败的 future，调用方知道没排上
        Future<?> rejected = w.submit("普通", () -> {
        });
        assertThatThrownBy(rejected::get).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(RejectedExecutionException.class);
        assertThat(w.dropped()).isGreaterThan(0);

        RetryingWrites rw = new RetryingWrites(w, Duration.ofMillis(10), Duration.ofMillis(50));
        AtomicInteger wrote = new AtomicInteger();
        AtomicInteger done = new AtomicInteger();
        rw.submit("保存新密钥", "MN1", () -> true, wrote::incrementAndGet, done::incrementAndGet);
        block.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> rw.pending() == 0);
        assertThat(wrote.get()).isEqualTo(1);
        assertThat(done.get()).isEqualTo(1);
        rw.close();
        w.close();
    }

    @Test
    void criticalWriteIsRetriedWhenEvenTheReserveIsFull() {
        AsyncWriter w = new AsyncWriter("test-db", 10);
        CountDownLatch block = new CountDownLatch(1);
        w.submit("卡住", () -> hold(block));
        // 普通写入和留给关键写入的余量全部占满
        int filled = 0;
        while (w.offerCritical("占位", () -> {
        })) {
            filled++;
        }
        assertThat(filled).isGreaterThanOrEqualTo(AsyncWriter.CRITICAL_RESERVE);

        RetryingWrites rw = new RetryingWrites(w, Duration.ofMillis(20), Duration.ofMillis(100));
        AtomicInteger wrote = new AtomicInteger();
        rw.submit("保存新访问密码", "MN1", () -> true, wrote::incrementAndGet, () -> {
        });
        assertThat(rw.pending()).isEqualTo(1);
        block.countDown();
        // 队列腾出来之后自己排上、写进去
        await().atMost(Duration.ofSeconds(10)).until(() -> rw.pending() == 0);
        assertThat(wrote.get()).isEqualTo(1);
        rw.close();
        w.close();
    }

    private static void hold(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
